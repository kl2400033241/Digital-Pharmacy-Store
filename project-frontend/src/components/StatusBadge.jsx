import { STATUS_META } from '../utils/format';

export function StatusBadge({ status }) {
  const meta = STATUS_META[status] || { label: status, icon: 'bi-circle', tone: 'secondary' };
  return (
    <span className={`status-badge tone-${meta.tone}`}>
      <i className={`bi ${meta.icon}`} aria-hidden="true" /> {meta.label}
    </span>
  );
}

export function PaymentBadge({ status }) {
  const tone = { PAID: 'success', PENDING: 'warning', FAILED: 'danger' }[status] || 'secondary';
  const label = { PAID: 'Paid', PENDING: 'Payment pending', FAILED: 'Payment failed' }[status] || status;
  return <span className={`status-badge tone-${tone}`}>{label}</span>;
}

export function StockBadge({ medicine }) {
  const { stockStatus, stockQuantity } = medicine;
  if (stockStatus === 'OUT_OF_STOCK') return <span className="stock-badge stock-out"><i className="bi bi-x-circle" /> Out of stock</span>;
  if (stockStatus === 'LOW_STOCK') return <span className="stock-badge stock-low"><i className="bi bi-hourglass-split" /> Only {stockQuantity} left</span>;
  return <span className="stock-badge stock-in"><i className="bi bi-check-circle" /> In stock</span>;
}
