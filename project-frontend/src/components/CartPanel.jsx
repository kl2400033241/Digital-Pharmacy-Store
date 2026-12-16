import { Link, useNavigate } from 'react-router-dom';
import { useCart } from '../context/CartContext';
import { EmptyState } from './Feedback';
import { FREE_DELIVERY_THRESHOLD, formatCurrency } from '../utils/format';

/** Cart lines with quantity controls, totals and the checkout button. */
export default function CartPanel({ title = 'Your cart', showTrackLink = true }) {
  const { items, setQuantity, remove, totals, prescription, maxPerItem } = useCart();
  const navigate = useNavigate();
  const remaining = FREE_DELIVERY_THRESHOLD - totals.subtotal;

  return (
    <aside className="cart-panel card">
      <div className="card-header d-flex justify-content-between align-items-center">
        <h2 className="h6 mb-0"><i className="bi bi-bag me-2" />{title}</h2>
        <span className="badge rounded-pill text-bg-light">{totals.count} item{totals.count === 1 ? '' : 's'}</span>
      </div>
      {items.length === 0 ? (
        <div className="card-body">
          <EmptyState icon="bi-bag" title="Your cart is empty">Add medicines from the catalog or upload a prescription.</EmptyState>
        </div>
      ) : (
        <>
          <ul className="cart-list">
            {items.map(({ medicine, quantity }) => (
              <li key={medicine.id} className="cart-line">
                <div className="flex-grow-1 min-w-0">
                  <div className="cart-line-name">
                    {medicine.name} {medicine.strength}
                    {medicine.prescriptionRequired && <span className="rx-tag ms-1" title="Prescription required">Rx</span>}
                  </div>
                  <div className="cart-line-price">{formatCurrency(medicine.price)} × {quantity}</div>
                  <div className="qty-control qty-sm mt-2">
                    <button type="button" aria-label="Decrease" onClick={() => setQuantity(medicine.id, quantity - 1)}><i className="bi bi-dash" /></button>
                    <span>{quantity}</span>
                    <button type="button" aria-label="Increase" disabled={quantity >= Math.min(maxPerItem, medicine.stockQuantity)}
                      onClick={() => setQuantity(medicine.id, quantity + 1)}><i className="bi bi-plus" /></button>
                  </div>
                </div>
                <div className="text-end d-flex flex-column justify-content-between">
                  <strong>{formatCurrency(Number(medicine.price) * quantity)}</strong>
                  <button type="button" className="btn btn-link btn-sm text-danger p-0" onClick={() => remove(medicine.id)}>Remove</button>
                </div>
              </li>
            ))}
          </ul>
          <div className="card-body border-top">
            {totals.hasRx && (
              <div className={`rx-attach ${prescription ? 'is-attached' : ''}`}>
                <i className={`bi ${prescription ? 'bi-patch-check' : 'bi-file-earmark-medical'}`} />
                {prescription
                  ? <span>Prescription <b>{prescription.reference}</b> attached</span>
                  : <span>Rx items: keep your prescription ready or upload it</span>}
              </div>
            )}
            {remaining > 0 && (
              <div className="free-delivery-hint"><i className="bi bi-truck" /> Add {formatCurrency(remaining)} more for free delivery</div>
            )}
            <dl className="totals">
              <div><dt>Subtotal</dt><dd>{formatCurrency(totals.subtotal)}</dd></div>
              <div><dt>Delivery</dt><dd>{totals.deliveryFee === 0 ? <span className="text-success">Free</span> : formatCurrency(totals.deliveryFee)}</dd></div>
              <div className="grand"><dt>Total</dt><dd>{formatCurrency(totals.total)}</dd></div>
            </dl>
            <button type="button" className="btn btn-brand btn-lg w-100" onClick={() => navigate('/payment')}>
              Proceed to payment <i className="bi bi-arrow-right ms-1" />
            </button>
          </div>
        </>
      )}
      {showTrackLink && (
        <div className="card-footer small text-muted text-center">
          <Link to="/orders" className="link-brand"><i className="bi bi-truck" /> Track an existing order</Link>
        </div>
      )}
    </aside>
  );
}
