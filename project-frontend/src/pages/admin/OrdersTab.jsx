import { useCallback, useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { api } from '../../api/client';
import { AlertMessage, EmptyState, PageLoader } from '../../components/Feedback';
import { PaymentBadge, StatusBadge } from '../../components/StatusBadge';
import TrackingStepper from '../../components/TrackingStepper';
import { MILESTONES, PAYMENT_LABELS, STATUS_META, formatCurrency, formatDateTime, nextStatus } from '../../utils/format';
import StatusUpdateForm from './StatusUpdateForm';
import Modal from './Modal';

export default function OrdersTab({ onChanged }) {
  const [orders, setOrders] = useState(null);
  const [statusFilter, setStatusFilter] = useState('ALL');
  const [search, setSearch] = useState('');
  const [error, setError] = useState('');
  const [busyId, setBusyId] = useState(null);
  const [managing, setManaging] = useState(null);

  const load = useCallback(() => api.orders().then(setOrders).catch((err) => setError(err.message)), []);
  useEffect(() => { load(); }, [load]);

  const advance = async (order) => {
    const next = nextStatus(order.status);
    if (!next) return;
    setBusyId(order.id);
    setError('');
    try {
      await api.updateOrderStatus(order.id, { status: next });
      await load();
      onChanged?.();
    } catch (err) {
      setError(err.message);
    } finally {
      setBusyId(null);
    }
  };

  const openManage = async (id) => {
    try {
      setManaging(await api.order(id));
    } catch (err) {
      setError(err.message);
    }
  };

  const closeManage = useCallback(() => setManaging(null), []);

  const counts = Object.fromEntries(MILESTONES.map((s) => [s, (orders || []).filter((o) => o.status === s).length]));
  const q = search.trim().toLowerCase();
  const visible = (orders || []).filter((o) => (statusFilter === 'ALL' || o.status === statusFilter)
    && (!q || [o.trackingNumber, o.customerName, o.customerEmail].some((v) => v?.toLowerCase().includes(q))));

  return (
    <div>
      <div className="category-chips status-filter mb-3">
        <button type="button" className={`chip${statusFilter === 'ALL' ? ' active' : ''}`} onClick={() => setStatusFilter('ALL')}>
          All <span className="chip-count">{orders?.length ?? 0}</span>
        </button>
        {MILESTONES.map((s) => (
          <button key={s} type="button" className={`chip${statusFilter === s ? ' active' : ''}`} onClick={() => setStatusFilter(s)}>
            {STATUS_META[s].label} <span className="chip-count">{counts[s]}</span>
          </button>
        ))}
      </div>
      <div className="input-group input-icon admin-search mb-3">
        <span className="input-group-text"><i className="bi bi-search" /></span>
        <input type="search" className="form-control" placeholder="Search tracking number or customer…" value={search}
          onChange={(e) => setSearch(e.target.value)} aria-label="Search orders" />
      </div>
      <AlertMessage onClose={() => setError('')}>{error}</AlertMessage>

      {orders === null ? <PageLoader /> : visible.length === 0 ? <EmptyState icon="bi-receipt" title="No orders match" /> : (
        <div className="card table-card">
          <div className="table-responsive">
            <table className="table table-hover align-middle mb-0 admin-table">
              <thead>
                <tr>
                  <th>Tracking #</th><th>Customer</th><th>Placed</th><th className="text-end">Total</th>
                  <th>Payment</th><th>Status</th><th className="text-end">Actions</th>
                </tr>
              </thead>
              <tbody>
                {visible.map((o) => {
                  const next = nextStatus(o.status);
                  return (
                    <tr key={o.id}>
                      <td>
                        <Link to={`/orders/${o.id}`} className="tracking-link">{o.trackingNumber}</Link>
                        <div className="small text-muted">{o.itemCount} item{o.itemCount === 1 ? '' : 's'}</div>
                      </td>
                      <td><div className="fw-medium">{o.customerName}</div><div className="small text-muted">{o.customerEmail}</div></td>
                      <td className="small">{formatDateTime(o.placedAt)}</td>
                      <td className="text-end fw-semibold">{formatCurrency(o.totalAmount)}</td>
                      <td><div className="small">{PAYMENT_LABELS[o.paymentMethod]}</div><PaymentBadge status={o.paymentStatus} /></td>
                      <td><StatusBadge status={o.status} /></td>
                      <td className="text-end text-nowrap">
                        {next ? (
                          <button type="button" className="btn btn-sm btn-brand me-1" disabled={busyId === o.id} onClick={() => advance(o)}
                            title={`Advance to ${STATUS_META[next].label}`}>
                            {busyId === o.id ? <span className="spinner-border spinner-border-sm" /> : <><i className="bi bi-arrow-right" /> {STATUS_META[next].label}</>}
                          </button>
                        ) : <span className="text-success small me-2"><i className="bi bi-check2-all" /> Complete</span>}
                        <button type="button" className="btn btn-sm btn-outline-brand" onClick={() => openManage(o.id)}
                          title="Manage tracking" aria-label={`Manage tracking for ${o.trackingNumber}`}><i className="bi bi-sliders" /></button>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        </div>
      )}

      {managing && (
        <Modal title={`Manage ${managing.trackingNumber}`} onClose={closeManage}>
          <div className="d-flex flex-wrap gap-2 align-items-center mb-3">
            <StatusBadge status={managing.status} />
            <span className="small text-muted">{managing.customerName} · {formatCurrency(managing.totalAmount)}</span>
          </div>
          <TrackingStepper status={managing.status} history={managing.statusHistory} compact />
          <div className="mt-3">
            <StatusUpdateForm order={managing} onUpdated={(u) => { setManaging(u); load(); onChanged?.(); }} />
          </div>
          <h3 className="h6 mt-4">History</h3>
          <ul className="timeline compact">
            {[...managing.statusHistory].reverse().map((h) => (
              <li key={`${h.status}-${h.changedAt}`}>
                <span className={`timeline-dot tone-${STATUS_META[h.status].tone}`}><i className={`bi ${STATUS_META[h.status].icon}`} /></span>
                <div>
                  <strong className="small">{STATUS_META[h.status].label}</strong>{' '}
                  <span className="small text-muted">· {formatDateTime(h.changedAt)} · {h.changedBy}</span>
                  {h.note && <div className="small">{h.note}</div>}
                </div>
              </li>
            ))}
          </ul>
        </Modal>
      )}
    </div>
  );
}
