import { useEffect, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { api } from '../api/client';
import { useAuth } from '../context/AuthContext';
import { useCart } from '../context/CartContext';
import { AlertMessage, EmptyState } from '../components/Feedback';
import { formatCurrency } from '../utils/format';

const METHODS = [
  { id: 'UPI', title: 'UPI', subtitle: 'Pay instantly with any UPI app', icon: 'bi-phone' },
  { id: 'CARD', title: 'Credit / Debit Card', subtitle: 'Visa, Mastercard, RuPay, Amex', icon: 'bi-credit-card' },
  { id: 'COD', title: 'Cash on Delivery', subtitle: 'Pay when your order arrives', icon: 'bi-cash-coin' },
];

const UPI_PATTERN = /^[a-zA-Z0-9._-]{2,64}@[a-zA-Z][a-zA-Z0-9]{1,63}$/;
const PHONE_PATTERN = /^[+0-9][0-9 -]{6,18}$/;

function luhnValid(digits) {
  let sum = 0;
  let double = false;
  for (let i = digits.length - 1; i >= 0; i -= 1) {
    let d = Number(digits[i]);
    if (double) {
      d *= 2;
      if (d > 9) d -= 9;
    }
    sum += d;
    double = !double;
  }
  return digits.length >= 12 && sum % 10 === 0;
}

function cardBrand(digits) {
  if (/^4/.test(digits)) return 'VISA';
  if (/^(5[1-5]|2[2-7])/.test(digits)) return 'MASTERCARD';
  if (/^3[47]/.test(digits)) return 'AMEX';
  if (/^(60|65|81|82|508)/.test(digits)) return 'RUPAY';
  return 'CARD';
}

function expiryValid(value) {
  const m = /^(\d{2})\/(\d{2})$/.exec(value);
  if (!m) return false;
  const month = Number(m[1]);
  const year = 2000 + Number(m[2]);
  if (month < 1 || month > 12) return false;
  const now = new Date();
  return year > now.getFullYear() || (year === now.getFullYear() && month >= now.getMonth() + 1);
}

export default function PaymentPage() {
  const { user } = useAuth();
  const { items, totals, clear, prescription, attachPrescription } = useCart();
  const navigate = useNavigate();

  const [delivery, setDelivery] = useState({
    recipientName: user?.fullName || '',
    contactPhone: user?.phone || '',
    deliveryAddress: user?.address || '',
  });
  const [method, setMethod] = useState('UPI');
  const [upiId, setUpiId] = useState('');
  const [card, setCard] = useState({ number: '', holder: '', expiry: '', cvv: '' });
  const [errors, setErrors] = useState({});
  const [serverError, setServerError] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [placed, setPlaced] = useState(null);

  // Redirect to tracking shortly after a successful order.
  useEffect(() => {
    if (!placed) return undefined;
    const t = setTimeout(() => navigate(`/orders/${placed.id}`, { replace: true, state: { justPlaced: true } }), 2200);
    return () => clearTimeout(t);
  }, [placed, navigate]);

  if (placed) {
    return (
      <div className="container-xl py-5">
        <div className="order-success card mx-auto">
          <div className="card-body text-center p-5">
            <div className="success-check"><i className="bi bi-check-lg" /></div>
            <h1 className="h4 mt-3">Order placed successfully!</h1>
            <p className="text-muted mb-1">Tracking number</p>
            <p className="tracking-code">{placed.trackingNumber}</p>
            <p className="small text-muted">
              {placed.payment.status === 'PAID' ? `Payment of ${formatCurrency(placed.totalAmount)} received · Ref ${placed.payment.reference}`
                : `Pay ${formatCurrency(placed.totalAmount)} on delivery`}
            </p>
            <div className="d-flex align-items-center justify-content-center gap-2 text-brand small">
              <span className="spinner-border spinner-border-sm" /> Taking you to order tracking…
            </div>
          </div>
        </div>
      </div>
    );
  }

  if (items.length === 0) {
    return (
      <div className="container-xl py-5">
        <EmptyState icon="bi-bag" title="Your cart is empty"
          action={<Link to="/catalog" className="btn btn-brand"><i className="bi bi-grid me-1" /> Browse medicines</Link>}>
          Add medicines to your cart before checking out.
        </EmptyState>
      </div>
    );
  }

  const cardDigits = card.number.replace(/\D/g, '');

  const validate = () => {
    const e = {};
    if (!delivery.recipientName.trim()) e.recipientName = 'Recipient name is required';
    if (!PHONE_PATTERN.test(delivery.contactPhone.trim())) e.contactPhone = 'Enter a valid phone number';
    if (delivery.deliveryAddress.trim().length < 10) e.deliveryAddress = 'Enter a complete delivery address';
    if (method === 'UPI' && !UPI_PATTERN.test(upiId.trim())) e.upiId = 'Enter a valid UPI ID, e.g. name@bank';
    if (method === 'CARD') {
      if (!luhnValid(cardDigits) || cardDigits.length > 19) e.cardNumber = 'Enter a valid card number';
      if (!card.holder.trim()) e.cardHolder = 'Name on card is required';
      if (!expiryValid(card.expiry)) e.cardExpiry = 'Enter a valid future expiry (MM/YY)';
      if (!/^\d{3,4}$/.test(card.cvv)) e.cardCvv = 'Enter the 3 or 4 digit CVV';
    }
    setErrors(e);
    return Object.keys(e).length === 0;
  };

  const handleSubmit = async (event) => {
    event.preventDefault();
    setServerError('');
    if (!validate()) return;
    setSubmitting(true);
    // Only the last four digits and brand leave the browser; the full card number, expiry and CVV never do.
    const payment = method === 'UPI' ? { method, upiId: upiId.trim() }
      : method === 'CARD' ? { method, cardHolderName: card.holder.trim(), cardLast4: cardDigits.slice(-4), cardBrand: cardBrand(cardDigits) }
        : { method };
    try {
      const order = await api.placeOrder({
        items: items.map((i) => ({ medicineId: i.medicine.id, quantity: i.quantity })),
        recipientName: delivery.recipientName.trim(),
        contactPhone: delivery.contactPhone.trim(),
        deliveryAddress: delivery.deliveryAddress.trim(),
        payment,
        prescriptionReference: totals.hasRx && prescription ? prescription.reference : undefined,
      });
      setCard({ number: '', holder: '', expiry: '', cvv: '' });
      clear();
      setPlaced(order);
    } catch (err) {
      setServerError(err.message);
      if (/prescription/i.test(err.message) && /upload/i.test(err.message)) attachPrescription(null);
      if (err.fieldErrors) setErrors((prev) => ({ ...prev, ...err.fieldErrors }));
    } finally {
      setSubmitting(false);
    }
  };

  const field = (name) => ({
    id: `pay-${name}`,
    value: delivery[name],
    onChange: (e) => setDelivery((d) => ({ ...d, [name]: e.target.value })),
    className: `form-control${errors[name] ? ' is-invalid' : ''}`,
  });

  const formatCardNumber = (value) => value.replace(/\D/g, '').slice(0, 19).replace(/(.{4})/g, '$1 ').trim();
  const formatExpiry = (value) => {
    const d = value.replace(/\D/g, '').slice(0, 4);
    return d.length > 2 ? `${d.slice(0, 2)}/${d.slice(2)}` : d;
  };

  return (
    <div className="container-xl py-4">
      <nav aria-label="breadcrumb">
        <ol className="breadcrumb small">
          <li className="breadcrumb-item"><Link to="/catalog" className="link-brand">Catalog</Link></li>
          <li className="breadcrumb-item"><Link to="/cart" className="link-brand">Cart</Link></li>
          <li className="breadcrumb-item active" aria-current="page">Payment</li>
        </ol>
      </nav>
      <header className="page-header">
        <div>
          <h1 className="page-title">Checkout &amp; Payment</h1>
          <p className="page-subtitle">Confirm where we should deliver and how you'd like to pay.</p>
        </div>
        <ol className="checkout-steps" aria-label="Checkout progress">
          <li className="done"><i className="bi bi-bag-check" /> Cart</li>
          <li className="current"><i className="bi bi-credit-card" /> Payment</li>
          <li><i className="bi bi-truck" /> Tracking</li>
        </ol>
      </header>

      <AlertMessage onClose={() => setServerError('')}>{serverError}</AlertMessage>

      <form className="payment-layout" onSubmit={handleSubmit} noValidate>
        <div className="payment-main">
          <section className="card section-card">
            <div className="card-body">
              <h2 className="section-title"><span className="section-num">1</span> Delivery address</h2>
              <div className="row g-3">
                <div className="col-md-6">
                  <label className="form-label" htmlFor="pay-recipientName">Recipient name</label>
                  <input {...field('recipientName')} autoComplete="name" />
                  <div className="invalid-feedback">{errors.recipientName}</div>
                </div>
                <div className="col-md-6">
                  <label className="form-label" htmlFor="pay-contactPhone">Contact phone</label>
                  <input {...field('contactPhone')} type="tel" autoComplete="tel" placeholder="+91 98765 43210" />
                  <div className="invalid-feedback">{errors.contactPhone}</div>
                </div>
                <div className="col-12">
                  <label className="form-label" htmlFor="pay-deliveryAddress">Full address</label>
                  <textarea {...field('deliveryAddress')} rows={3} autoComplete="street-address" placeholder="House / flat, street, area, city, PIN code" />
                  <div className="invalid-feedback">{errors.deliveryAddress}</div>
                </div>
              </div>
            </div>
          </section>

          <section className="card section-card">
            <div className="card-body">
              <h2 className="section-title"><span className="section-num">2</span> Payment method</h2>
              <div className="payment-methods" role="radiogroup" aria-label="Payment method">
                {METHODS.map((m) => (
                  <label key={m.id} className={`payment-method-card${method === m.id ? ' selected' : ''}`}>
                    <input type="radio" name="payment-method" value={m.id} checked={method === m.id}
                      onChange={() => { setMethod(m.id); setErrors({}); }} className="visually-hidden" />
                    <span className="pm-icon"><i className={`bi ${m.icon}`} /></span>
                    <span className="pm-text">
                      <span className="pm-title">{m.title}</span>
                      <span className="pm-sub">{m.subtitle}</span>
                    </span>
                    <span className="pm-radio" aria-hidden="true"><i className="bi bi-check-lg" /></span>
                  </label>
                ))}
              </div>

              <div className="payment-details">
                {method === 'UPI' && (
                  <div>
                    <label className="form-label" htmlFor="upi-id">UPI ID</label>
                    <input id="upi-id" className={`form-control${errors.upiId ? ' is-invalid' : ''}`} placeholder="yourname@bank"
                      value={upiId} onChange={(e) => setUpiId(e.target.value)} autoComplete="off" />
                    <div className="invalid-feedback">{errors.upiId}</div>
                    <div className="form-text">You'll approve the payment request in your UPI app.</div>
                  </div>
                )}
                {method === 'CARD' && (
                  <div className="row g-3">
                    <div className="col-12">
                      <label className="form-label" htmlFor="card-number">Card number</label>
                      <div className="input-group input-icon">
                        <span className="input-group-text"><i className="bi bi-credit-card-2-front" /></span>
                        <input id="card-number" inputMode="numeric" autoComplete="cc-number" placeholder="1234 5678 9012 3456"
                          className={`form-control${errors.cardNumber ? ' is-invalid' : ''}`} value={card.number}
                          onChange={(e) => setCard((c) => ({ ...c, number: formatCardNumber(e.target.value) }))} />
                        {cardDigits.length >= 2 && <span className="input-group-text card-brand">{cardBrand(cardDigits)}</span>}
                        <div className="invalid-feedback">{errors.cardNumber}</div>
                      </div>
                    </div>
                    <div className="col-12">
                      <label className="form-label" htmlFor="card-holder">Name on card</label>
                      <input id="card-holder" autoComplete="cc-name" className={`form-control${errors.cardHolder ? ' is-invalid' : ''}`}
                        value={card.holder} onChange={(e) => setCard((c) => ({ ...c, holder: e.target.value }))} />
                      <div className="invalid-feedback">{errors.cardHolder}</div>
                    </div>
                    <div className="col-6">
                      <label className="form-label" htmlFor="card-expiry">Expiry</label>
                      <input id="card-expiry" inputMode="numeric" autoComplete="cc-exp" placeholder="MM/YY"
                        className={`form-control${errors.cardExpiry ? ' is-invalid' : ''}`} value={card.expiry}
                        onChange={(e) => setCard((c) => ({ ...c, expiry: formatExpiry(e.target.value) }))} />
                      <div className="invalid-feedback">{errors.cardExpiry}</div>
                    </div>
                    <div className="col-6">
                      <label className="form-label" htmlFor="card-cvv">CVV</label>
                      <input id="card-cvv" type="password" inputMode="numeric" autoComplete="cc-csc" placeholder="•••"
                        className={`form-control${errors.cardCvv ? ' is-invalid' : ''}`} value={card.cvv}
                        onChange={(e) => setCard((c) => ({ ...c, cvv: e.target.value.replace(/\D/g, '').slice(0, 4) }))} />
                      <div className="invalid-feedback">{errors.cardCvv}</div>
                    </div>
                    <div className="col-12 form-text"><i className="bi bi-lock-fill" /> Your full card number and CVV are never stored by Zing Zing Pharmacy.</div>
                  </div>
                )}
                {method === 'COD' && (
                  <div className="cod-note">
                    <i className="bi bi-info-circle" />
                    <span>Please keep <strong>{formatCurrency(totals.total)}</strong> ready. Our delivery partner accepts cash and UPI at the door.</span>
                  </div>
                )}
              </div>
            </div>
          </section>
        </div>

        <aside className="payment-summary">
          <div className="card section-card sticky-summary">
            <div className="card-body">
              <h2 className="section-title"><span className="section-num">3</span> Order summary</h2>
              <ul className="summary-items">
                {items.map(({ medicine, quantity }) => (
                  <li key={medicine.id}>
                    <span className="summary-qty">{quantity}×</span>
                    <span className="flex-grow-1 min-w-0">
                      <span className="d-block text-truncate fw-medium">{medicine.name} {medicine.strength}</span>
                      <span className="small text-muted">{formatCurrency(medicine.price)} each{medicine.prescriptionRequired ? ' · Rx' : ''}</span>
                    </span>
                    <span className="fw-semibold">{formatCurrency(Number(medicine.price) * quantity)}</span>
                  </li>
                ))}
              </ul>
              <Link to="/catalog" className="small link-brand"><i className="bi bi-pencil" /> Edit cart</Link>
              <dl className="totals mt-3">
                <div><dt>Subtotal ({totals.count} items)</dt><dd>{formatCurrency(totals.subtotal)}</dd></div>
                <div><dt>Delivery</dt><dd>{totals.deliveryFee === 0 ? <span className="text-success">Free</span> : formatCurrency(totals.deliveryFee)}</dd></div>
                <div className="grand"><dt>Total payable</dt><dd>{formatCurrency(totals.total)}</dd></div>
              </dl>
              {items.some((i) => i.medicine.prescriptionRequired) && (
                <div className="rx-note"><i className="bi bi-file-earmark-medical" /> {prescription
                    ? <>Prescription <b>{prescription.reference}</b> is attached for the Rx items. The pharmacist verifies it before dispatch.</>
                    : <>Some items need a valid prescription. Keep it ready for verification at delivery, or <Link to="/cart" className="link-brand">upload it from your cart</Link>.</>}</div>
              )}
              <button type="submit" className="btn btn-brand btn-lg w-100 mt-3" disabled={submitting}>
                {submitting ? <><span className="spinner-border spinner-border-sm me-2" />Processing payment…</>
                  : method === 'COD' ? <><i className="bi bi-bag-check me-2" />Place order</>
                    : <><i className="bi bi-shield-lock me-2" />Pay {formatCurrency(totals.total)}</>}
              </button>
              <p className="secure-note"><i className="bi bi-shield-check" /> Secure checkout by Zing Zing Pharmacy</p>
            </div>
          </div>
        </aside>
      </form>
    </div>
  );
}
