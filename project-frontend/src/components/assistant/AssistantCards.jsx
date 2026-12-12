import { useState } from 'react';
import { Link } from 'react-router-dom';
import { api } from '../../api/client';
import { PaymentBadge, StatusBadge, StockBadge } from '../StatusBadge';
import TrackingStepper from '../TrackingStepper';
import { STATUS_META, formatCurrency, formatDateTime } from '../../utils/format';

export function AssistantCard({ card, onOrderPlaced, onPreviewClosed }) {
  switch (card.type) {
    case 'medicines':
      return <MedicineListCard medicines={card.data} />;
    case 'orderPreview':
      return <OrderPreviewCard preview={card.data} onOrderPlaced={onOrderPlaced} onClosed={onPreviewClosed} />;
    case 'orderTracking':
      return <TrackingCard order={card.data} />;
    case 'orderList':
      return <OrderListCard orders={card.data} />;
    case 'mpiReport':
      return <MpiReportCard run={card.data} />;
    default:
      return null;
  }
}

/* ---------- medicines ---------- */

function MedicineListCard({ medicines }) {
  return (
    <div className="za-card">
      <div className="za-card-head"><i className="bi bi-capsule" /> {medicines.length} medicine{medicines.length === 1 ? '' : 's'}</div>
      <ul className="za-med-list">
        {medicines.map((m) => (
          <li key={m.id} className={m.stockStatus === 'OUT_OF_STOCK' ? 'is-out' : ''}>
            <div className="min-w-0">
              <div className="za-med-name">
                {m.name} {m.strength && <span className="strength">{m.strength}</span>}
                {m.prescriptionRequired && <span className="rx-tag ms-1" title="Prescription required">Rx</span>}
              </div>
              <div className="za-med-meta">{m.category}{m.dosageForm ? ` · ${m.dosageForm}` : ''}</div>
            </div>
            <div className="text-end flex-shrink-0">
              <div className="za-price">{formatCurrency(m.price)}</div>
              <StockBadge medicine={m} />
              {m.stockStatus === 'IN_STOCK' && <div className="za-med-meta">{m.stockQuantity} units</div>}
            </div>
          </li>
        ))}
      </ul>
    </div>
  );
}

/* ---------- order preview & confirmation ---------- */

function OrderPreviewCard({ preview, onOrderPlaced, onClosed }) {
  const [state, setState] = useState(preview.canConfirm ? 'open' : 'blocked');
  const [form, setForm] = useState({
    recipientName: preview.delivery?.recipientName || '',
    deliveryAddress: preview.delivery?.deliveryAddress || '',
    contactPhone: preview.delivery?.contactPhone || '',
    method: 'COD',
    upiId: '',
    rxAck: false,
  });
  const [error, setError] = useState('');
  const set = (k) => (e) => setForm((f) => ({ ...f, [k]: e.target.type === 'checkbox' ? e.target.checked : e.target.value }));

  const confirm = async (e) => {
    e.preventDefault();
    setError('');
    if (preview.prescriptionRequired && !form.rxAck) {
      setError('Please confirm you have a valid prescription for the Rx items.');
      return;
    }
    setState('placing');
    try {
      const payment = form.method === 'UPI' ? { method: 'UPI', upiId: form.upiId.trim() } : { method: 'COD' };
      const res = await api.assistantConfirmOrder(preview.previewId, {
        recipientName: form.recipientName.trim(),
        deliveryAddress: form.deliveryAddress.trim(),
        contactPhone: form.contactPhone.trim(),
        payment,
        prescriptionAcknowledged: form.rxAck,
      });
      setState('placed');
      onOrderPlaced?.(res);
    } catch (err) {
      const fields = Object.values(err.fieldErrors || {});
      setError(fields.length ? fields.join(' ') : err.message);
      setState(err.status === 409 ? 'blocked' : 'open');
    }
  };

  const cancel = async () => {
    setState('cancelled');
    if (preview.previewId) api.assistantCancelOrder(preview.previewId).catch(() => {});
    onClosed?.('Order preview cancelled. Nothing was ordered.');
  };

  const done = state === 'placed' || state === 'cancelled';
  return (
    <div className={`za-card za-order ${done ? 'is-done' : ''}`}>
      <div className="za-card-head">
        <i className="bi bi-bag-check" /> Order preview
        <span className="za-card-sub">{preview.source}</span>
        {state === 'placed' && <span className="status-badge tone-success ms-auto"><i className="bi bi-check2" /> Placed</span>}
        {state === 'cancelled' && <span className="status-badge tone-secondary ms-auto">Cancelled</span>}
      </div>

      <table className="za-lines">
        <tbody>
          {preview.lines.map((l) => (
            <tr key={l.medicineId} className={l.included ? '' : 'is-excluded'}>
              <td>
                <div className="za-med-name">
                  {l.name} {l.strength && <span className="strength">{l.strength}</span>}
                  {l.prescriptionRequired && <span className="rx-tag ms-1">Rx</span>}
                </div>
                <div className="za-med-meta">
                  {l.quantity} × {formatCurrency(l.unitPrice)}
                  {l.issue ? <span className="text-danger fw-semibold"> · {l.issue}</span>
                    : l.stockStatus === 'LOW_STOCK' ? <span className="stock-low"> · only {l.stock} left</span> : null}
                </div>
              </td>
              <td className="text-end fw-semibold">{l.included ? formatCurrency(l.lineTotal) : '-'}</td>
            </tr>
          ))}
          {preview.unresolved.map((u) => (
            <tr key={u.query} className="is-excluded">
              <td colSpan={2}>
                <div className="za-med-name">“{u.query}” × {u.quantity}</div>
                <div className="za-med-meta text-danger">{u.reason}{u.suggestions.length ? `: ${u.suggestions.join(', ')}` : ''}</div>
              </td>
            </tr>
          ))}
        </tbody>
      </table>

      {preview.canConfirm && (
        <dl className="totals za-totals">
          <div><dt>Subtotal ({preview.itemCount} unit{preview.itemCount === 1 ? '' : 's'})</dt><dd>{formatCurrency(preview.subtotal)}</dd></div>
          <div><dt>Delivery</dt><dd>{Number(preview.deliveryFee) === 0 ? <span className="text-success">Free</span> : formatCurrency(preview.deliveryFee)}</dd></div>
          <div className="grand"><dt>Total</dt><dd>{formatCurrency(preview.total)}</dd></div>
        </dl>
      )}

      {(state === 'open' || state === 'placing') && (
        <form onSubmit={confirm} className="za-confirm" noValidate>
          <div className="row g-2">
            <div className="col-12 col-sm-6">
              <label className="form-label" htmlFor={`rn-${preview.previewId}`}>Recipient</label>
              <input id={`rn-${preview.previewId}`} className="form-control form-control-sm" value={form.recipientName} onChange={set('recipientName')} required maxLength={120} />
            </div>
            <div className="col-12 col-sm-6">
              <label className="form-label" htmlFor={`ph-${preview.previewId}`}>Phone</label>
              <input id={`ph-${preview.previewId}`} className="form-control form-control-sm" value={form.contactPhone} onChange={set('contactPhone')} required maxLength={20} inputMode="tel" />
            </div>
            <div className="col-12">
              <label className="form-label" htmlFor={`ad-${preview.previewId}`}>Delivery address</label>
              <textarea id={`ad-${preview.previewId}`} className="form-control form-control-sm" rows={2} value={form.deliveryAddress} onChange={set('deliveryAddress')} required maxLength={500} />
            </div>
            <div className="col-12">
              <div className="za-pay" role="radiogroup" aria-label="Payment method">
                {[['COD', 'bi-cash-coin', 'Cash on delivery'], ['UPI', 'bi-phone', 'UPI']].map(([id, icon, label]) => (
                  <label key={id} className={`za-pay-option ${form.method === id ? 'active' : ''}`}>
                    <input type="radio" name={`pm-${preview.previewId}`} value={id} checked={form.method === id} onChange={set('method')} />
                    <i className={`bi ${icon}`} /> {label}
                  </label>
                ))}
              </div>
              {form.method === 'UPI' && (
                <input className="form-control form-control-sm mt-2" placeholder="yourname@bank" value={form.upiId} onChange={set('upiId')} aria-label="UPI ID" maxLength={80} />
              )}
            </div>
            {preview.prescriptionRequired && (
              <div className="col-12">
                <label className="za-rx-ack">
                  <input type="checkbox" className="form-check-input" checked={form.rxAck} onChange={set('rxAck')} />
                  <span>I have a valid prescription for the Rx items. The pharmacist verifies it before dispatch.</span>
                </label>
              </div>
            )}
          </div>
          {error && <div className="za-inline-error"><i className="bi bi-exclamation-octagon" /> {error}</div>}
          <div className="za-actions">
            <button type="button" className="btn btn-sm btn-outline-secondary" onClick={cancel} disabled={state === 'placing'}>Cancel</button>
            <button type="submit" className="btn btn-sm btn-primary" disabled={state === 'placing'}>
              {state === 'placing' ? <><span className="spinner-border spinner-border-sm" aria-hidden="true" /> Placing…</> : <><i className="bi bi-shield-check" /> Confirm order · {formatCurrency(preview.total)}</>}
            </button>
          </div>
        </form>
      )}
      {state === 'blocked' && error && <div className="za-inline-error"><i className="bi bi-exclamation-octagon" /> {error}</div>}
      {preview.expiresAt && state === 'open' && <div className="za-foot">Prices held until {formatDateTime(preview.expiresAt)}</div>}
    </div>
  );
}

/* ---------- tracking ---------- */

function TrackingCard({ order }) {
  const history = [...(order.statusHistory || [])].reverse();
  return (
    <div className="za-card">
      <div className="za-card-head">
        <i className="bi bi-truck" /> <span className="za-mono">{order.trackingNumber}</span>
        <span className="ms-auto"><StatusBadge status={order.status} /></span>
      </div>
      <TrackingStepper status={order.status} history={order.statusHistory} compact />
      <ol className="za-timeline">
        {history.map((h, i) => (
          <li key={`${h.status}-${h.changedAt}-${i}`}>
            <span className={`za-dot tone-${STATUS_META[h.status]?.tone || 'secondary'}`}><i className={`bi ${STATUS_META[h.status]?.icon || 'bi-circle'}`} /></span>
            <div>
              <div className="fw-semibold">{STATUS_META[h.status]?.label || h.status}</div>
              <div className="za-med-meta">{h.note}{h.location ? ` · ${h.location}` : ''}</div>
              <div className="za-med-meta">{formatDateTime(h.changedAt)}</div>
            </div>
          </li>
        ))}
      </ol>
      <div className="za-items">
        {order.items.map((it) => <span key={it.id}>{it.quantity} × {it.medicineName}</span>)}
      </div>
      <div className="za-card-foot">
        <span>{formatCurrency(order.totalAmount)} · <PaymentBadge status={order.payment?.status} /></span>
        <Link to={`/orders/${order.id}`} className="btn btn-sm btn-link p-0">Full details <i className="bi bi-arrow-right" /></Link>
      </div>
    </div>
  );
}

function OrderListCard({ orders }) {
  return (
    <div className="za-card">
      <div className="za-card-head"><i className="bi bi-clock-history" /> Recent orders</div>
      <ul className="za-order-list">
        {orders.map((o) => (
          <li key={o.id}>
            <Link to={`/orders/${o.id}`} className="za-mono">{o.trackingNumber}</Link>
            <span className="za-med-meta">{formatDateTime(o.placedAt)} · {o.itemCount} unit{o.itemCount === 1 ? '' : 's'}</span>
            <span className="ms-auto text-end">
              <StatusBadge status={o.status} />
              <div className="fw-semibold small">{formatCurrency(o.totalAmount)}</div>
            </span>
          </li>
        ))}
      </ul>
    </div>
  );
}

/* ---------- MPI batch telemetry ---------- */

function MpiReportCard({ run }) {
  const [showLogs, setShowLogs] = useState(false);
  const ranks = run.rankTelemetry || [];
  const maxMs = Math.max(1, ...ranks.map((r) => r.elapsedMs || 0));
  const inv = run.results?.inventory;
  const an = run.results?.analytics;
  const rec = run.results?.reconciliation;
  return (
    <div className="za-card za-mpi">
      <div className="za-card-head">
        <i className="bi bi-cpu" /> MPI batch · {run.job?.toLowerCase()}
        <span className={`status-badge ms-auto tone-${run.ok ? 'success' : 'danger'}`}>{run.ok ? 'Completed' : 'Failed'}</span>
      </div>
      <div className="za-kpis">
        <div><span>{run.ranks}</span>ranks</div>
        <div><span>{Math.round(run.workerElapsedMs ?? run.wallTimeMs)}</span>ms in MPI</div>
        <div><span>{run.wallTimeMs}</span>ms total</div>
      </div>

      {ranks.length > 0 && (
        <div className="za-ranks" aria-label="Per-rank telemetry">
          {ranks.map((r) => {
            const p = r.partitions || {};
            const rows = Object.entries(p).map(([t, v]) => `${t} ${v.rows}`).join(' · ');
            return (
              <div key={r.rank} className="za-rank" title={`PID ${r.pid}, PostgreSQL backend ${r.backendPid}`}>
                <span className="za-rank-id">R{r.rank}</span>
                <div className="za-rank-bar"><span style={{ width: `${Math.max(6, (r.elapsedMs / maxMs) * 100)}%` }} className={r.error ? 'is-error' : ''} /></div>
                <span className="za-rank-meta">{rows || '-'} · {r.elapsedMs} ms</span>
              </div>
            );
          })}
        </div>
      )}

      {inv && (
        <div className="za-section">
          <div className="za-section-title">Inventory</div>
          <div className="za-stats">
            <span><b>{inv.activeSkus}</b> SKUs</span>
            <span><b>{formatCurrency(inv.valuation)}</b> stock value</span>
            <span className="stock-low"><b>{inv.lowStock}</b> low</span>
            <span className="stock-out"><b>{inv.outOfStock}</b> out</span>
          </div>
          {inv.reorderRecommendations?.length > 0 && (
            <table className="za-mini-table">
              <thead><tr><th>Restock</th><th>Stock</th><th>Cover</th><th>Order</th></tr></thead>
              <tbody>
                {inv.reorderRecommendations.slice(0, 6).map((r) => (
                  <tr key={r.medicineId}>
                    <td>{r.name}</td>
                    <td className={r.status === 'OUT_OF_STOCK' ? 'stock-out' : 'stock-low'}>{r.stock}</td>
                    <td>{r.daysOfCover == null ? '-' : `${r.daysOfCover} d`}</td>
                    <td className="fw-bold">+{r.recommendedQty}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </div>
      )}

      {an && (
        <div className="za-section">
          <div className="za-section-title">Orders &amp; revenue</div>
          <div className="za-stats">
            <span><b>{an.orders}</b> orders</span>
            <span><b>{formatCurrency(an.revenue)}</b> revenue</span>
            <span><b>{formatCurrency(an.averageOrderValue)}</b> avg</span>
          </div>
          <div className="za-chips-row">
            {an.byStatus.map((s) => <span key={s.key} className={`status-badge tone-${STATUS_META[s.key]?.tone || 'secondary'}`}>{STATUS_META[s.key]?.label || s.key}: {s.orders}</span>)}
          </div>
          {an.topSellers?.length > 0 && (
            <table className="za-mini-table">
              <thead><tr><th>Top seller</th><th>Units</th><th>Revenue</th></tr></thead>
              <tbody>
                {an.topSellers.slice(0, 5).map((s) => (
                  <tr key={s.medicineId}><td>{s.name}</td><td>{s.units}</td><td>{formatCurrency(s.revenue)}</td></tr>
                ))}
              </tbody>
            </table>
          )}
          {an.fulfilmentHours?.length > 0 && (
            <div className="za-med-meta mt-1">
              Avg hours from placement: {an.fulfilmentHours.map((f) => `${STATUS_META[f.milestone]?.label || f.milestone} ${f.avgHours}h`).join(' · ')}
            </div>
          )}
        </div>
      )}

      {rec && (
        <div className="za-section">
          <div className="za-section-title">Reconciliation</div>
          <div className="za-stats">
            <span><b>{rec.checked.orders}</b> orders</span>
            <span><b>{rec.checked.orderItems}</b> items</span>
            <span><b>{rec.checked.historyEntries}</b> history</span>
            <span className={rec.consistent ? 'stock-in' : 'stock-out'}><b>{rec.issueCount}</b> issues</span>
          </div>
          {rec.issues?.slice(0, 4).map((i, n) => <div key={n} className="za-med-meta">• {i.check} · {i.ref}: {i.detail}</div>)}
        </div>
      )}

      {run.error && <div className="za-inline-error">{run.error}</div>}
      {run.logs?.length > 0 && (
        <>
          <button type="button" className="btn btn-sm btn-link p-0 mt-1" onClick={() => setShowLogs((v) => !v)}>
            <i className={`bi ${showLogs ? 'bi-chevron-up' : 'bi-terminal'}`} /> {showLogs ? 'Hide' : 'Show'} rank logs
          </button>
          {showLogs && <pre className="za-logs">{run.logs.join('\n')}</pre>}
        </>
      )}
    </div>
  );
}
