import { useEffect, useState } from 'react';
import { Link, useLocation, useParams } from 'react-router-dom';
import { api } from '../api/client';
import { useAuth } from '../context/AuthContext';
import { AlertMessage, EmptyState, PageLoader } from '../components/Feedback';
import { PaymentBadge, StatusBadge } from '../components/StatusBadge';
import TrackingStepper from '../components/TrackingStepper';
import TrackSearch from '../components/TrackSearch';
import StatusUpdateForm from './admin/StatusUpdateForm';
import { PAYMENT_LABELS, STATUS_META, formatCurrency, formatDate, formatDateTime } from '../utils/format';

export default function OrderDetailPage() {
  const { id } = useParams();
  const { isAdmin } = useAuth();
  const location = useLocation();
  const [order, setOrder] = useState(null);
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(true);
  const [banner, setBanner] = useState(location.state?.justPlaced ? 'Your order is confirmed. We will notify you at every milestone.' : '');

  useEffect(() => {
    setLoading(true);
    setError('');
    api.order(id)
      .then(setOrder)
      .catch((err) => setError(err.status === 404 ? 'not-found' : err.message))
      .finally(() => setLoading(false));
  }, [id]);

  if (loading) return <PageLoader label="Fetching tracking details…" />;
  if (error === 'not-found' || (!order && !error)) {
    return (
      <div className="container-xl py-5">
        <EmptyState icon="bi-question-circle" title="Order not found" action={<Link className="btn btn-brand" to="/orders">Back to orders</Link>}>
          We couldn't find this order on your account.
        </EmptyState>
      </div>
    );
  }
  if (!order) return <div className="container-xl py-4"><AlertMessage>{error}</AlertMessage></div>;

  const history = [...order.statusHistory].reverse();
  const delivered = order.status === 'DELIVERED';

  return (
    <div className="container-xl py-4">
      <nav aria-label="breadcrumb">
        <ol className="breadcrumb small">
          <li className="breadcrumb-item"><Link to="/orders" className="link-brand">{isAdmin ? 'Orders' : 'My orders'}</Link></li>
          <li className="breadcrumb-item active" aria-current="page">{order.trackingNumber}</li>
        </ol>
      </nav>

      {banner && <AlertMessage type="success" onClose={() => setBanner('')}>{banner}</AlertMessage>}

      <section className="card tracking-card mb-4">
        <div className="card-body">
          <div className="tracking-head">
            <div>
              <span className="eyebrow">Tracking number</span>
              <h1 className="tracking-code mb-1">{order.trackingNumber}</h1>
              <span className="small text-muted">Placed {formatDateTime(order.placedAt)}</span>
            </div>
            <div className="tracking-eta">
              <StatusBadge status={order.status} />
              <div className="eta-box">
                <span className="eyebrow">{delivered ? 'Delivered on' : 'Estimated delivery'}</span>
                <strong>{formatDate(order.estimatedDelivery)}</strong>
              </div>
            </div>
          </div>
          <TrackingStepper status={order.status} history={order.statusHistory} />
          {order.currentLocation && (
            <div className="current-location"><i className="bi bi-geo-alt-fill" /> Current location: <strong>{order.currentLocation}</strong></div>
          )}
        </div>
      </section>

      <div className="row g-4">
        <div className="col-lg-7">
          {isAdmin && !delivered && (
            <section className="card section-card mb-4">
              <div className="card-body">
                <h2 className="section-title"><i className="bi bi-sliders" /> Update tracking</h2>
                <StatusUpdateForm order={order} onUpdated={setOrder} />
              </div>
            </section>
          )}

          <section className="card section-card mb-4">
            <div className="card-body">
              <h2 className="section-title"><i className="bi bi-clock-history" /> Tracking history</h2>
              <ul className="timeline">
                {history.map((h, i) => (
                  <li key={`${h.status}-${h.changedAt}`} className={i === 0 ? 'latest' : ''}>
                    <span className={`timeline-dot tone-${STATUS_META[h.status]?.tone}`}><i className={`bi ${STATUS_META[h.status]?.icon}`} /></span>
                    <div>
                      <div className="d-flex flex-wrap justify-content-between gap-2">
                        <strong>{STATUS_META[h.status]?.label}</strong>
                        <span className="small text-muted">{formatDateTime(h.changedAt)}</span>
                      </div>
                      {h.note && <p className="mb-1 small">{h.note}</p>}
                      {h.location && <span className="small text-muted"><i className="bi bi-geo-alt" /> {h.location}</span>}
                    </div>
                  </li>
                ))}
              </ul>
            </div>
          </section>

          <section className="card section-card">
            <div className="card-body">
              <h2 className="section-title"><i className="bi bi-capsule" /> Items ({order.items.length})</h2>
              <div className="table-responsive">
                <table className="table align-middle items-table mb-0">
                  <thead><tr><th>Medicine</th><th className="text-center">Qty</th><th className="text-end">Price</th><th className="text-end">Total</th></tr></thead>
                  <tbody>
                    {order.items.map((it) => (
                      <tr key={it.id}>
                        <td className="fw-medium">{it.medicineName}</td>
                        <td className="text-center">{it.quantity}</td>
                        <td className="text-end">{formatCurrency(it.unitPrice)}</td>
                        <td className="text-end fw-semibold">{formatCurrency(it.lineTotal)}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>
          </section>
        </div>

        <div className="col-lg-5">
          <section className="card section-card mb-4">
            <div className="card-body">
              <h2 className="section-title"><i className="bi bi-wallet2" /> Payment summary</h2>
              <dl className="info-list">
                <div><dt>Method</dt><dd>{PAYMENT_LABELS[order.payment.method]}</dd></div>
                <div><dt>Status</dt><dd><PaymentBadge status={order.payment.status} /></dd></div>
                {order.payment.detail && <div><dt>Paid with</dt><dd>{order.payment.detail}</dd></div>}
                <div><dt>Reference</dt><dd className="font-monospace small">{order.payment.reference}</dd></div>
                {order.payment.paidAt && <div><dt>Paid on</dt><dd>{formatDateTime(order.payment.paidAt)}</dd></div>}
              </dl>
              <dl className="totals border-top pt-3 mt-3">
                <div><dt>Subtotal</dt><dd>{formatCurrency(order.subtotal)}</dd></div>
                <div><dt>Delivery</dt><dd>{Number(order.deliveryFee) === 0 ? <span className="text-success">Free</span> : formatCurrency(order.deliveryFee)}</dd></div>
                <div className="grand"><dt>{order.payment.status === 'PAID' ? 'Total paid' : 'Amount due'}</dt><dd>{formatCurrency(order.totalAmount)}</dd></div>
              </dl>
            </div>
          </section>

          <section className="card section-card mb-4">
            <div className="card-body">
              <h2 className="section-title"><i className="bi bi-house-door" /> Delivery details</h2>
              <p className="mb-1 fw-semibold">{order.recipientName}</p>
              <p className="mb-2 text-muted small">{order.deliveryAddress}</p>
              <p className="mb-0 small"><i className="bi bi-telephone" /> {order.contactPhone}</p>
              {isAdmin && <p className="mb-0 mt-2 small text-muted"><i className="bi bi-person" /> Account: {order.customerName} ({order.customerEmail})</p>}
            </div>
          </section>

          <section className="card section-card">
            <div className="card-body">
              <h2 className="section-title"><i className="bi bi-search" /> Track another order</h2>
              <TrackSearch />
            </div>
          </section>
        </div>
      </div>
    </div>
  );
}
