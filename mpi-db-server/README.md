# MPI database server / worker

Parallel batch jobs for the `digital_pharmacy` PostgreSQL database, written with `mpi4py`. The Spring Boot backend starts this runner (`POST /api/admin/mpi/jobs`), and you can also run it on its own.

## How it works

```
mpiexec -n N python pharmacy_mpi.py --job all

rank 0 (coordinator)                         ranks 1..N-1 (workers)
  connect, check connection budget             connect (own connection)
  BEGIN READ ONLY, REPEATABLE READ
  pg_export_snapshot()
  partition ids with ntile(N)  ── bcast ──▶   SET TRANSACTION SNAPSHOT <rank 0's>
  process partition 0                          process own partition
  gather partial results  ◀── gather ──       send partial results
  merge, print one JSON report to stdout
```

- **Isolated connections.** Each rank opens its own PostgreSQL connection (`application_name = zzp-mpi-rank-<n>`). No connection, cursor or transaction is shared between ranks.
- **Consistent snapshot.** Every rank imports the snapshot exported by rank 0, so all ranks read exactly the same committed data while the shop keeps taking orders. Rank 0 keeps its transaction open until every rank has reported.
- **No contention.** Tables are split into contiguous, non-overlapping, balanced id ranges (`ntile`). The jobs only read, so no two ranks ever touch the same rows.
- **Bounded ranks.** The rank count is capped by `MPI_MAX_RANKS` (default 8, hard ceiling 32). Before any work starts, rank 0 also checks `max_connections` against the connections in use and keeps 10 free for the web application. The backend enforces the same cap and allows only one run at a time.

## Jobs

| `--job` | Partitioned table | Output |
| --- | --- | --- |
| `inventory` | `medicines` (with `order_items` demand) | Stock valuation by category; in-stock, low and out-of-stock counts; reorder recommendations based on 30-day (or lifetime) daily demand, a 7-day lead time and 21 days of cover |
| `analytics` | `orders`, `order_items`, `order_status_history` | Order volume and amount by status, payment status and method; revenue and average order value; top sellers; hours from placement to each milestone |
| `reconcile` | `orders` and `medicines` | Line totals, subtotals and totals, item quantities, history present / starting at `PLACED` / moving forward only / matching the order status, delivered orders with pending payment, negative stock, hidden medicines in open orders |
| `all` | all of the above | All three result blocks |

Rank 0 prints one JSON document: `ok`, `ranks`, `elapsedMs`, `database` (server version, `max_connections`, connection budget), `rankTelemetry` (per rank: host, pid, PostgreSQL backend pid, id range and row count per table, elapsed ms) and `results`. Logs from every rank go to stderr.

## Setup and run (Windows)

```powershell
cd mpi-db-server
powershell -ExecutionPolicy Bypass -File setup.ps1      # .venv + mpi4py + psycopg + Intel MPI runtime, then a 3-rank smoke test
powershell -ExecutionPolicy Bypass -File run-mpi.ps1 -Ranks 4 -Job all -Pretty
```

`setup.ps1` installs the Intel MPI runtime wheel (`impi-rt`), which ships `mpiexec.exe` inside the virtual environment, so no administrator rights are needed. To use MS-MPI or another MPI installed on the system instead, set `MPI_EXEC` to its `mpiexec`.

Credentials come only from the environment: `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USERNAME`, `DB_PASSWORD`, or `DB_URL` in JDBC form for host, port and name. If `DB_PASSWORD` is not set, `run-mpi.ps1` asks for it in a hidden prompt and keeps it in memory only.
