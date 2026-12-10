const currency = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', minimumFractionDigits: 2 });
const dateTime = new Intl.DateTimeFormat('en-IN', { dateStyle: 'medium', timeStyle: 'short' });
const dateOnly = new Intl.DateTimeFormat('en-IN', { dateStyle: 'medium' });

export const formatCurrency = (value) => currency.format(Number(value || 0));
export const formatDateTime = (value) => (value ? dateTime.format(new Date(value)) : '-');
export const formatDate = (value) => (value ? dateOnly.format(new Date(value)) : '-');

export const MILESTONES = ['PLACED', 'VERIFIED', 'PACKED', 'OUT_FOR_DELIVERY', 'DELIVERED'];

export const STATUS_META = {
  PLACED: { label: 'Order Placed', icon: 'bi-receipt', tone: 'info' },
  VERIFIED: { label: 'Verified', icon: 'bi-patch-check', tone: 'primary' },
  PACKED: { label: 'Packed', icon: 'bi-box-seam', tone: 'warning' },
  OUT_FOR_DELIVERY: { label: 'Out for Delivery', icon: 'bi-truck', tone: 'accent' },
  DELIVERED: { label: 'Delivered', icon: 'bi-house-check', tone: 'success' },
};

export const PAYMENT_LABELS = { UPI: 'UPI', CARD: 'Credit / Debit Card', COD: 'Cash on Delivery' };

export const FREE_DELIVERY_THRESHOLD = 499;
export const DELIVERY_FEE = 40;

export function nextStatus(status) {
  const i = MILESTONES.indexOf(status);
  return i >= 0 && i < MILESTONES.length - 1 ? MILESTONES[i + 1] : null;
}

export function initials(name = '') {
  return name.split(/\s+/).filter(Boolean).slice(0, 2).map((p) => p[0].toUpperCase()).join('') || '?';
}
