import { useEffect, useMemo, useState } from 'react';
import { Link } from 'react-router-dom';
import { api } from '../api/client';
import { useAuth } from '../context/AuthContext';
import { AlertMessage, EmptyState, PageLoader } from '../components/Feedback';
import { PaymentBadge, StatusBadge } from '../components/StatusBadge';
import TrackingStepper from '../components/TrackingStepper';
import TrackSearch from '../components/TrackSearch';
import { MILESTONES, PAYMENT_LABELS, STATUS_META, formatCurrency, formatDateTime } from '../utils/format';

export default function OrdersPage() {
  const { isAdmin } = useAuth();
  const [orders, setOrders] = useState(null);
  const [error, setError] = useState('');
  const [filter, setFilter] = useState('ALL');

  useEffect(() => {
    api.orders().then(setOrders).catch((err) => { setError(err.message); setOrders([]); });
  }, []);

  const visible = useMemo(() => {
    if (!orders) return [];
    if (filter === 'ACTIVE') return orders.filter((o) => o.status !== 'DELIVERED');
    if (filter === 'DELIVERED') return orders.filter((o) => o.status === 'DELIVERED');
    return orders;
  }, [orders, filter]);

  return (
    <div className="container-xl py-4">
      <header className="page-header">
        <div>
          <h1 className="page-title">{isAdmin ? 'Order Tracking' : 'My Orders'}</h1>
          <p className="page-subtitle">{isAdmin ? 'Look up any order across all customers.' : 'Track deliveries and review past purchases.'}</p>
        </div>
      </header>

      <div className="card track-hero mb-4">
        <div className="card-body">
          <h2 className="h6 mb-3"><i className="bi bi-geo-alt me-1" /> Track a shipment</h2>
          <TrackSearch />
        </div>
      </div>

      <AlertMessage onClose={() => setError('')}>{error}</AlertMessage>

      <div className="d-flex flex-wrap justify-content-between align-items-center gap-2 mb-3">
        <h2 className="h5 mb-0">{isAdmin ? 'All orders' : 'Order history'}</h2>
        <div className="btn-group btn-group-sm segmented" role="group" aria-label="Filter orders">
          {['ALL', 'ACTIVE', 'DELIVERED'].map((f) => (
            <button key={f} type="button" className={`btn ${filter === f ? 'active' : ''}`} onClick={() => setFilter(f)}>
              {f === 'ALL' ? 'All' : f === 'ACTIVE' ? 'In progress' : 'Delivered'}
            </button>
          ))}
        </div>
      </div>

      {orders === null ? <PageLoader label="Loading orders…" /> : visible.length === 0 ? (
        <EmptyState icon="bi-receipt" title="No orders here yet"
          action={!isAdmin && <Link className="btn btn-brand" to="/catalog">Start shopping</Link>}>
          {filter === 'ALL' ? 'Orders you place will appear here with live tracking.' : 'No orders match this filter.'}
        </EmptyState>
      ) : (
        <div className="order-list">
          {visible.map((o) => (
            <Link key={o.id} to={`/orders/${o.id}`} className="order-row card">
              <div className="card-body">
                <div className="order-row-head">
                  <div>
                    <div className="tracking-number"><i className="bi bi-upc" /> {o.trackingNumber}</div>
                    <div className="small text-muted">
                      Placed {formatDateTime(o.placedAt)} · {o.itemCount} item{o.itemCount === 1 ? '' : 's'}
                      {isAdmin && <> · {o.customerName}</>}
                    </div>
                  </div>
                  <div className="order-row-meta">
                    <StatusBadge status={o.status} />
                    <span className="fw-bold">{formatCurrency(o.totalAmount)}</span>
                  </div>
                </div>
                <TrackingStepper status={o.status} compact />
                <div className="order-row-foot small">
                  <span><i className="bi bi-wallet2" /> {PAYMENT_LABELS[o.paymentMethod]}</span>
                  <PaymentBadge status={o.paymentStatus} />
                  <span className="ms-auto link-brand">
                    {o.status === 'DELIVERED' ? 'View details' : `Next: ${STATUS_META[MILESTONES[MILESTONES.indexOf(o.status) + 1]]?.label}`}
                    <i className="bi bi-chevron-right" />
                  </span>
                </div>
              </div>
            </Link>
          ))}
        </div>
      )}
    </div>
  );
}
