"""Zing Zing Pharmacy - parallel MPI batch runner for the digital_pharmacy database.

Run with an MPI launcher, for example:

    mpiexec -n 4 python pharmacy_mpi.py --job all

Design
------
* Rank 0 is the coordinator. It checks the connection budget, splits each table
  into non-overlapping, balanced id ranges (one per rank), broadcasts the plan,
  gathers the partial results and prints ONE JSON document on stdout.
* Every rank (rank 0 included) opens its own PostgreSQL connection. Nothing is
  shared between ranks: no connection, cursor or transaction.
* Every rank reads inside a READ ONLY, REPEATABLE READ transaction that imports
  the snapshot exported by rank 0, so all ranks see exactly the same committed
  data even while the shop keeps taking orders. The job never writes, so ranks
  can never contend on or overwrite the same rows.
* The number of ranks is capped (MPI_MAX_RANKS, hard ceiling 32) and checked
  against the free PostgreSQL connection slots before any work starts.

Credentials come only from the environment: DB_HOST, DB_PORT, DB_NAME,
DB_USERNAME, DB_PASSWORD (or DB_URL in JDBC form for host, port and name).
Logs go to stderr; stdout carries only the final JSON document from rank 0.
"""

from __future__ import annotations

import argparse
import json
import math
import os
import pickle
import socket
import sys
import time
import traceback
from collections import defaultdict
from datetime import datetime, timezone
from decimal import Decimal
from urllib.parse import urlparse

from mpi4py import MPI

import psycopg
from psycopg import sql

HARD_MAX_RANKS = 32
DEFAULT_MAX_RANKS = 8
RESERVED_CONNECTIONS = 10          # left free for the web application and admins
LEAD_TIME_DAYS = 7                 # supplier lead time used by the reorder model
COVER_DAYS = 21                    # stock to hold after a reorder arrives
DEMAND_WINDOW_DAYS = 30
TOP_SELLERS = 10
JOBS = ("inventory", "analytics", "reconcile")

COMM = MPI.COMM_WORLD
RANK = COMM.Get_rank()
SIZE = COMM.Get_size()


# --------------------------------------------------------------------------- helpers

def log(message: str) -> None:
    stamp = datetime.now().strftime("%H:%M:%S.%f")[:-3]
    print(f"[{stamp}] [rank {RANK}/{SIZE}] {message}", file=sys.stderr, flush=True)


def money(value) -> float:
    return float(Decimal(value or 0).quantize(Decimal("0.01")))


def connection_settings() -> dict:
    """Reads connection settings from the environment. Never logs the password."""
    host, port, name = "localhost", 5432, "digital_pharmacy"
    url = os.environ.get("DB_URL", "")
    if url.startswith("jdbc:"):
        url = url[len("jdbc:"):]
    if url.startswith("postgresql://"):
        parsed = urlparse(url)
        host = parsed.hostname or host
        port = parsed.port or port
        name = (parsed.path or "/").lstrip("/") or name
    host = os.environ.get("DB_HOST") or host
    port = int(os.environ.get("DB_PORT") or port)
    name = os.environ.get("DB_NAME") or name
    user = os.environ.get("DB_USERNAME") or "digital_pharmacy"
    password = os.environ.get("DB_PASSWORD")
    if not password:
        raise RuntimeError("DB_PASSWORD is not set in the environment.")
    return {"host": host, "port": port, "dbname": name, "user": user, "password": password}


def connect(settings: dict) -> psycopg.Connection:
    conn = psycopg.connect(**settings, application_name=f"zzp-mpi-rank-{RANK}", connect_timeout=10)
    conn.isolation_level = psycopg.IsolationLevel.REPEATABLE_READ
    conn.read_only = True
    return conn


def begin(conn: psycopg.Connection, snapshot: str | None) -> None:
    """Starts this rank's read-only transaction, importing rank 0's snapshot."""
    # Autocommit is off, so this first statement opens a READ ONLY, REPEATABLE READ transaction.
    # SET TRANSACTION SNAPSHOT must run before the first query of that transaction.
    if snapshot:
        conn.execute(sql.SQL("SET TRANSACTION SNAPSHOT {}").format(sql.Literal(snapshot)))
    conn.execute("SET LOCAL statement_timeout = '120s'")


def partition(cur, table: str, parts: int) -> list[dict]:
    """Splits a table's ids into `parts` contiguous, non-overlapping, balanced ranges."""
    cur.execute(sql.SQL(
        "SELECT bucket, min(id), max(id), count(*) FROM ("
        "  SELECT id, ntile(%s) OVER (ORDER BY id) AS bucket FROM {}"
        ") t GROUP BY bucket ORDER BY bucket").format(sql.Identifier(table)), (parts,))
    ranges = [{"from": lo, "to": hi, "rows": n} for _, lo, hi, n in cur.fetchall()]
    # Fewer rows than ranks: the remaining ranks get an empty range.
    while len(ranges) < parts:
        ranges.append({"from": None, "to": None, "rows": 0})
    return ranges


def in_range(r: dict) -> tuple:
    return (r["from"], r["to"]) if r["from"] is not None else (1, 0)  # (1, 0) matches nothing


# --------------------------------------------------------------------------- rank work

def inventory_part(cur, rng: dict) -> dict:
    """Stock valuation, stock health and demand for one partition of medicines."""
    lo, hi = in_range(rng)
    cur.execute(f"""
        SELECT m.id, m.name, m.strength, m.category, m.price, m.stock_quantity, m.reorder_level,
               m.prescription_required, m.active,
               coalesce(d.units_window, 0), coalesce(d.units_total, 0), d.first_sale
          FROM medicines m
          LEFT JOIN (
                SELECT oi.medicine_id,
                       sum(oi.quantity) FILTER (WHERE o.placed_at >= now() - interval '{DEMAND_WINDOW_DAYS} days')
                           AS units_window,
                       sum(oi.quantity) AS units_total,
                       min(o.placed_at) AS first_sale
                  FROM order_items oi JOIN orders o ON o.id = oi.order_id
                 WHERE oi.medicine_id BETWEEN %s AND %s
                 GROUP BY oi.medicine_id) d ON d.medicine_id = m.id
         WHERE m.id BETWEEN %s AND %s
         ORDER BY m.id""", (lo, hi, lo, hi))

    now = datetime.now(timezone.utc)
    part = {"skus": 0, "activeSkus": 0, "units": 0, "valuation": Decimal(0),
            "inStock": 0, "lowStock": 0, "outOfStock": 0, "rxSkus": 0,
            "byCategory": defaultdict(lambda: {"skus": 0, "units": 0, "valuation": Decimal(0)}),
            "reorder": []}
    for (mid, name, strength, category, price, stock, reorder_level, rx, active,
         units_window, units_total, first_sale) in cur.fetchall():
        part["skus"] += 1
        if not active:
            continue
        part["activeSkus"] += 1
        value = Decimal(price) * stock
        part["units"] += stock
        part["valuation"] += value
        part["rxSkus"] += 1 if rx else 0
        cat = part["byCategory"][category]
        cat["skus"] += 1
        cat["units"] += stock
        cat["valuation"] += value

        status = "OUT_OF_STOCK" if stock <= 0 else "LOW_STOCK" if stock <= reorder_level else "IN_STOCK"
        part[{"OUT_OF_STOCK": "outOfStock", "LOW_STOCK": "lowStock", "IN_STOCK": "inStock"}[status]] += 1

        # Daily demand: recent window when there are recent sales, else the lifetime average.
        if units_window:
            daily = units_window / DEMAND_WINDOW_DAYS
        elif units_total and first_sale:
            days = max(1.0, (now - first_sale).total_seconds() / 86400)
            daily = units_total / days
        else:
            daily = 0.0
        days_of_cover = (stock / daily) if daily > 0 else None
        target = math.ceil(daily * (LEAD_TIME_DAYS + COVER_DAYS)) + reorder_level
        needs = status != "IN_STOCK" or (days_of_cover is not None and days_of_cover < LEAD_TIME_DAYS)
        if needs:
            part["reorder"].append({
                "medicineId": mid,
                "name": name + (f" {strength}" if strength else ""),
                "category": category,
                "stock": stock,
                "reorderLevel": reorder_level,
                "status": status,
                "dailyDemand": round(daily, 2),
                "daysOfCover": round(days_of_cover, 1) if days_of_cover is not None else None,
                "recommendedQty": max(target - stock, reorder_level * 2 - stock, 1),
            })
    # Plain dicts only: partial results are pickled for MPI gather.
    part["byCategory"] = {name: dict(values) for name, values in part["byCategory"].items()}
    return part


def analytics_part(cur, rng: dict) -> dict:
    """Order volume, revenue, sellers and fulfilment times for one partition of orders."""
    lo, hi = in_range(rng)
    part = {"orders": 0, "revenue": Decimal(0), "byStatus": {}, "byPaymentStatus": {}, "byPaymentMethod": {},
            "sellers": {}, "turnaround": {}}

    cur.execute("""
        SELECT status, payment_status, payment_method, count(*), coalesce(sum(total_amount), 0)
          FROM orders WHERE id BETWEEN %s AND %s
         GROUP BY status, payment_status, payment_method""", (lo, hi))
    for status, pay_status, method, n, amount in cur.fetchall():
        part["orders"] += n
        part["revenue"] += amount
        for key, label in (("byStatus", status), ("byPaymentStatus", pay_status), ("byPaymentMethod", method)):
            bucket = part[key].setdefault(label, {"orders": 0, "amount": Decimal(0)})
            bucket["orders"] += n
            bucket["amount"] += amount

    cur.execute("""
        SELECT oi.medicine_id, max(oi.medicine_name), sum(oi.quantity), sum(oi.line_total), count(DISTINCT oi.order_id)
          FROM order_items oi WHERE oi.order_id BETWEEN %s AND %s
         GROUP BY oi.medicine_id""", (lo, hi))
    for mid, name, units, revenue, orders in cur.fetchall():
        part["sellers"][mid] = {"name": name, "units": int(units), "revenue": revenue, "orders": orders}

    # Hours from order placement to the first time each milestone was reached.
    cur.execute("""
        SELECT h.status, count(*), sum(extract(epoch FROM (h.first_at - o.placed_at)) / 3600.0),
               min(extract(epoch FROM (h.first_at - o.placed_at)) / 3600.0),
               max(extract(epoch FROM (h.first_at - o.placed_at)) / 3600.0)
          FROM orders o
          JOIN (SELECT order_id, status, min(changed_at) AS first_at
                  FROM order_status_history WHERE order_id BETWEEN %s AND %s
                 GROUP BY order_id, status) h ON h.order_id = o.id
         WHERE o.id BETWEEN %s AND %s AND h.status <> 'PLACED'
         GROUP BY h.status""", (lo, hi, lo, hi))
    for status, n, total_h, min_h, max_h in cur.fetchall():
        part["turnaround"][status] = {"orders": n, "sumHours": float(total_h or 0),
                                      "minHours": float(min_h or 0), "maxHours": float(max_h or 0)}
    return part


MILESTONES = ["PLACED", "VERIFIED", "PACKED", "OUT_FOR_DELIVERY", "DELIVERED"]


def reconcile_part(cur, order_rng: dict, medicine_rng: dict) -> dict:
    """Consistency checks for one partition of orders and one of medicines."""
    lo, hi = in_range(order_rng)
    issues: list[dict] = []
    checked = {"orders": 0, "orderItems": 0, "historyEntries": 0, "medicines": 0}

    def issue(kind: str, ref: str, detail: str) -> None:
        issues.append({"check": kind, "ref": ref, "detail": detail})

    cur.execute("""
        SELECT oi.id, o.tracking_number, oi.quantity, oi.unit_price, oi.line_total, m.id IS NULL
          FROM order_items oi JOIN orders o ON o.id = oi.order_id
          LEFT JOIN medicines m ON m.id = oi.medicine_id
         WHERE oi.order_id BETWEEN %s AND %s""", (lo, hi))
    for item_id, tracking, qty, unit_price, line_total, missing in cur.fetchall():
        checked["orderItems"] += 1
        if qty <= 0 or qty > 50:
            issue("ITEM_QUANTITY", tracking, f"item {item_id} has quantity {qty} (allowed 1-50)")
        if (Decimal(unit_price) * qty).quantize(Decimal("0.01")) != Decimal(line_total):
            issue("LINE_TOTAL", tracking, f"item {item_id}: {unit_price} x {qty} != {line_total}")
        if missing:
            issue("ITEM_MEDICINE", tracking, f"item {item_id} references a missing medicine")

    cur.execute("""
        SELECT o.id, o.tracking_number, o.status, o.payment_status, o.subtotal, o.delivery_fee, o.total_amount,
               coalesce((SELECT sum(line_total) FROM order_items WHERE order_id = o.id), 0),
               (SELECT count(*) FROM order_items WHERE order_id = o.id)
          FROM orders o WHERE o.id BETWEEN %s AND %s""", (lo, hi))
    orders = cur.fetchall()
    cur.execute("""
        SELECT order_id, status FROM order_status_history
         WHERE order_id BETWEEN %s AND %s ORDER BY order_id, changed_at, id""", (lo, hi))
    history = defaultdict(list)
    for order_id, status in cur.fetchall():
        history[order_id].append(status)
        checked["historyEntries"] += 1

    for oid, tracking, status, pay_status, subtotal, fee, total, items_sum, item_count in orders:
        checked["orders"] += 1
        if item_count == 0:
            issue("EMPTY_ORDER", tracking, "order has no items")
        if Decimal(subtotal) != Decimal(items_sum):
            issue("SUBTOTAL", tracking, f"subtotal {subtotal} != sum of items {items_sum}")
        if Decimal(subtotal) + Decimal(fee) != Decimal(total):
            issue("TOTAL", tracking, f"{subtotal} + {fee} != total {total}")
        steps = history.get(oid, [])
        if not steps:
            issue("NO_HISTORY", tracking, "order has no status history")
            continue
        if steps[0] != "PLACED":
            issue("HISTORY_START", tracking, f"first history entry is {steps[0]}, expected PLACED")
        ranks = [MILESTONES.index(s) for s in steps if s in MILESTONES]
        if any(b < a for a, b in zip(ranks, ranks[1:])):
            issue("HISTORY_ORDER", tracking, "status history moves backwards: " + " > ".join(steps))
        if steps[-1] != status:
            issue("STATUS_MISMATCH", tracking, f"order status {status} but latest history entry is {steps[-1]}")
        if status == "DELIVERED" and pay_status == "PENDING":
            issue("PAYMENT_OPEN", tracking, "delivered order still has payment PENDING")

    mlo, mhi = in_range(medicine_rng)
    cur.execute("""
        SELECT m.id, m.name, m.stock_quantity, m.active,
               coalesce(sum(oi.quantity) FILTER (WHERE o.status <> 'DELIVERED'), 0)
          FROM medicines m
          LEFT JOIN order_items oi ON oi.medicine_id = m.id
          LEFT JOIN orders o ON o.id = oi.order_id
         WHERE m.id BETWEEN %s AND %s
         GROUP BY m.id, m.name, m.stock_quantity, m.active""", (mlo, mhi))
    committed = []
    for mid, name, stock, active, open_units in cur.fetchall():
        checked["medicines"] += 1
        if stock < 0:
            issue("NEGATIVE_STOCK", name, f"medicine {mid} has stock {stock}")
        if not active and open_units:
            issue("INACTIVE_IN_PIPELINE", name, f"{open_units} units in undelivered orders for a hidden medicine")
        if open_units:
            committed.append({"medicineId": mid, "name": name, "openOrderUnits": int(open_units), "stock": stock})
    return {"checked": checked, "issues": issues, "committed": committed}


# --------------------------------------------------------------------------- merging (rank 0)

def merge_inventory(parts: list[dict]) -> dict:
    total = {"skus": 0, "activeSkus": 0, "units": 0, "valuation": Decimal(0),
             "inStock": 0, "lowStock": 0, "outOfStock": 0, "rxSkus": 0}
    categories = defaultdict(lambda: {"skus": 0, "units": 0, "valuation": Decimal(0)})
    reorder = []
    for p in parts:
        for k in total:
            total[k] += p[k]
        for name, c in p["byCategory"].items():
            for k in c:
                categories[name][k] += c[k]
        reorder.extend(p["reorder"])
    reorder.sort(key=lambda r: ({"OUT_OF_STOCK": 0, "LOW_STOCK": 1}.get(r["status"], 2),
                                r["daysOfCover"] if r["daysOfCover"] is not None else 1e9))
    total["valuation"] = money(total["valuation"])
    total["byCategory"] = sorted(({"category": k, "skus": v["skus"], "units": v["units"],
                                   "valuation": money(v["valuation"])} for k, v in categories.items()),
                                 key=lambda c: -c["valuation"])
    total["reorderRecommendations"] = reorder
    total["model"] = {"leadTimeDays": LEAD_TIME_DAYS, "coverDays": COVER_DAYS, "demandWindowDays": DEMAND_WINDOW_DAYS}
    return total


def merge_analytics(parts: list[dict]) -> dict:
    orders, revenue = 0, Decimal(0)
    buckets = {"byStatus": {}, "byPaymentStatus": {}, "byPaymentMethod": {}}
    sellers: dict = {}
    turnaround: dict = {}
    for p in parts:
        orders += p["orders"]
        revenue += p["revenue"]
        for key in buckets:
            for label, b in p[key].items():
                t = buckets[key].setdefault(label, {"orders": 0, "amount": Decimal(0)})
                t["orders"] += b["orders"]
                t["amount"] += b["amount"]
        for mid, s in p["sellers"].items():
            t = sellers.setdefault(mid, {"medicineId": mid, "name": s["name"], "units": 0,
                                         "revenue": Decimal(0), "orders": 0})
            t["units"] += s["units"]
            t["revenue"] += s["revenue"]
            t["orders"] += s["orders"]
        for status, t in p["turnaround"].items():
            agg = turnaround.setdefault(status, {"orders": 0, "sumHours": 0.0, "minHours": None, "maxHours": None})
            agg["orders"] += t["orders"]
            agg["sumHours"] += t["sumHours"]
            agg["minHours"] = t["minHours"] if agg["minHours"] is None else min(agg["minHours"], t["minHours"])
            agg["maxHours"] = t["maxHours"] if agg["maxHours"] is None else max(agg["maxHours"], t["maxHours"])

    def flat(d: dict) -> list:
        return sorted(({"key": k, "orders": v["orders"], "amount": money(v["amount"])} for k, v in d.items()),
                      key=lambda x: -x["orders"])

    top = sorted(sellers.values(), key=lambda s: (-s["units"], -s["revenue"]))[:TOP_SELLERS]
    for s in top:
        s["revenue"] = money(s["revenue"])
    return {
        "orders": orders,
        "revenue": money(revenue),
        "averageOrderValue": money(revenue / orders) if orders else 0.0,
        "byStatus": flat(buckets["byStatus"]),
        "byPaymentStatus": flat(buckets["byPaymentStatus"]),
        "byPaymentMethod": flat(buckets["byPaymentMethod"]),
        "topSellers": top,
        "fulfilmentHours": [
            {"milestone": m, "orders": t["orders"], "avgHours": round(t["sumHours"] / t["orders"], 1),
             "minHours": round(t["minHours"], 1), "maxHours": round(t["maxHours"], 1)}
            for m in MILESTONES if (t := turnaround.get(m))],
    }


def merge_reconcile(parts: list[dict]) -> dict:
    checked = defaultdict(int)
    issues, committed = [], []
    for p in parts:
        for k, v in p["checked"].items():
            checked[k] += v
        issues.extend(p["issues"])
        committed.extend(p["committed"])
    by_check = defaultdict(int)
    for i in issues:
        by_check[i["check"]] += 1
    committed.sort(key=lambda c: -c["openOrderUnits"])
    return {"checked": dict(checked), "issueCount": len(issues), "issuesByCheck": dict(by_check),
            "issues": issues[:100], "consistent": not issues, "openOrderCommitments": committed[:15]}


# --------------------------------------------------------------------------- main

def parse_args() -> argparse.Namespace:
    p = argparse.ArgumentParser(description="Parallel MPI batch jobs for the digital_pharmacy database.")
    p.add_argument("--job", choices=JOBS + ("all",), default="all")
    return p.parse_args()


def max_ranks() -> int:
    try:
        configured = int(os.environ.get("MPI_MAX_RANKS", DEFAULT_MAX_RANKS))
    except ValueError:
        configured = DEFAULT_MAX_RANKS
    return max(1, min(configured, HARD_MAX_RANKS))


def coordinator_plan(conn, jobs: list[str]) -> dict:
    """Rank 0: connection budget check, snapshot export and partitioning."""
    limit = max_ranks()
    if SIZE > limit:
        raise RuntimeError(f"{SIZE} ranks requested but MPI_MAX_RANKS allows at most {limit}.")
    with conn.cursor() as cur:
        cur.execute("SELECT current_setting('max_connections')::int, "
                    "current_setting('superuser_reserved_connections')::int, "
                    "(SELECT count(*) FROM pg_stat_activity), current_database(), "
                    "current_setting('server_version')")
        max_conn, su_reserved, in_use, dbname, version = cur.fetchone()
        free = max_conn - su_reserved - in_use - RESERVED_CONNECTIONS
        # Rank 0 already holds its connection; the other SIZE - 1 ranks still need one each.
        if SIZE - 1 > free:
            raise RuntimeError(f"Not enough free PostgreSQL connections for {SIZE} ranks "
                               f"(max_connections={max_conn}, in use={in_use}, reserved={RESERVED_CONNECTIONS + su_reserved}).")
        cur.execute("SELECT pg_export_snapshot()")
        snapshot = cur.fetchone()[0]
        plan = {"snapshot": snapshot, "jobs": jobs,
                "database": {"name": dbname, "serverVersion": version, "maxConnections": max_conn,
                             "connectionsInUse": in_use, "connectionBudget": free + 1}}
        if "inventory" in jobs or "reconcile" in jobs:
            plan["medicines"] = partition(cur, "medicines", SIZE)
        if "analytics" in jobs or "reconcile" in jobs:
            plan["orders"] = partition(cur, "orders", SIZE)
    return plan


def main() -> int:
    args = parse_args()
    jobs = list(JOBS) if args.job == "all" else [args.job]
    started = time.perf_counter()
    conn = None
    plan = None
    error = None

    try:
        settings = connection_settings()
        conn = connect(settings)
        if RANK == 0:
            log(f"coordinator up on {socket.gethostname()}: {SIZE} rank(s), job={args.job}, "
                f"db={settings['dbname']}@{settings['host']}:{settings['port']}")
            begin(conn, None)
            plan = coordinator_plan(conn, jobs)
    except Exception as exc:  # report and let every rank exit cleanly
        error = f"{type(exc).__name__}: {exc}"

    if RANK == 0 and error:
        plan = {"error": error}
    plan = COMM.bcast(plan, root=0)
    if "error" in plan:
        if RANK == 0:
            log(f"aborting: {plan['error']}")
            print(json.dumps({"ok": False, "error": plan["error"], "ranks": SIZE}), flush=True)
        if conn:
            conn.close()
        return 1

    # ---- every rank: own connection, imported snapshot, own partition
    partial = {"rank": RANK, "host": socket.gethostname(), "pid": os.getpid()}
    rank_started = time.perf_counter()
    try:
        if error:
            raise RuntimeError(error)
        if RANK != 0:
            begin(conn, plan["snapshot"])
        with conn.cursor() as cur:
            cur.execute("SELECT pg_backend_pid()")
            partial["backendPid"] = cur.fetchone()[0]
            partial["partitions"] = {}
            if "medicines" in plan:
                partial["partitions"]["medicines"] = plan["medicines"][RANK]
            if "orders" in plan:
                partial["partitions"]["orders"] = plan["orders"][RANK]
            log(f"connected (backend pid {partial['backendPid']}); partitions: "
                + ", ".join(f"{t} ids {r['from']}..{r['to']} ({r['rows']} rows)"
                            for t, r in partial["partitions"].items()))
            if "inventory" in jobs:
                partial["inventory"] = inventory_part(cur, plan["medicines"][RANK])
            if "analytics" in jobs:
                partial["analytics"] = analytics_part(cur, plan["orders"][RANK])
            if "reconcile" in jobs:
                partial["reconcile"] = reconcile_part(cur, plan["orders"][RANK], plan["medicines"][RANK])
    except Exception as exc:
        partial["error"] = f"{type(exc).__name__}: {exc}"
        log("failed: " + partial["error"])
        log(traceback.format_exc().strip().splitlines()[-1])
    partial["elapsedMs"] = round((time.perf_counter() - rank_started) * 1000, 1)
    if "error" not in partial:
        log(f"partition done in {partial['elapsedMs']} ms")

    try:
        pickle.dumps(partial)
    except Exception as exc:  # never let one bad payload take down the whole job
        partial = {k: partial[k] for k in ("rank", "host", "pid", "backendPid", "elapsedMs") if k in partial}
        partial["error"] = f"result not serialisable: {type(exc).__name__}: {exc}"
        log("failed: " + partial["error"])
    gathered = COMM.gather(partial, root=0)

    # Rank 0 keeps its transaction (and so the exported snapshot) open until every rank has finished.
    if conn:
        try:
            conn.rollback()
        finally:
            conn.close()

    if RANK != 0:
        return 0

    failures = [{"rank": p["rank"], "error": p["error"]} for p in gathered if "error" in p]
    report = {
        "ok": not failures,
        "job": args.job,
        "ranks": SIZE,
        "maxRanks": max_ranks(),
        "generatedAt": datetime.now(timezone.utc).isoformat(),
        "database": plan["database"],
        "elapsedMs": round((time.perf_counter() - started) * 1000, 1),
        "rankTelemetry": [{
            "rank": p["rank"], "host": p["host"], "pid": p["pid"], "backendPid": p.get("backendPid"),
            "elapsedMs": p["elapsedMs"], "partitions": p.get("partitions", {}), "error": p.get("error"),
        } for p in gathered],
        "results": {},
    }
    if failures:
        report["errors"] = failures
    else:
        if "inventory" in jobs:
            report["results"]["inventory"] = merge_inventory([p["inventory"] for p in gathered])
        if "analytics" in jobs:
            report["results"]["analytics"] = merge_analytics([p["analytics"] for p in gathered])
        if "reconcile" in jobs:
            report["results"]["reconciliation"] = merge_reconcile([p["reconcile"] for p in gathered])
    log(f"gathered {len(gathered)} partial result(s); total {report['elapsedMs']} ms; ok={report['ok']}")
    print(json.dumps(report, default=str), flush=True)
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    sys.exit(main())
