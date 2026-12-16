import { useEffect, useState } from 'react';
import { Link, useLocation, useNavigate } from 'react-router-dom';
import CartPanel from '../components/CartPanel';
import PrescriptionUpload, { LAST_SCAN_KEY } from '../components/PrescriptionUpload';
import { AlertMessage } from '../components/Feedback';

const REVIEW_LABELS = {
  OUT_OF_STOCK: 'Out of stock',
  AMBIGUOUS: 'Needs a choice',
  UNRECOGNIZED: 'Not recognised',
  PARTIAL: 'Partly added',
};

function readLastScan() {
  try {
    return JSON.parse(sessionStorage.getItem(LAST_SCAN_KEY));
  } catch {
    return null;
  }
}

/** Order Cart. After a prescription scan it summarises what was added and what needs review. */
export default function CartPage() {
  const location = useLocation();
  const navigate = useNavigate();
  const [scan, setScan] = useState(() => location.state?.scan || readLastScan());
  const [error, setError] = useState('');

  useEffect(() => {
    if (location.state?.scan) {
      setScan(location.state.scan);
      // Drop the router state so a refresh does not re-announce it; the summary stays in session storage.
      navigate(location.pathname, { replace: true, state: null });
    }
  }, [location.state, location.pathname, navigate]);

  const dismissScan = () => {
    sessionStorage.removeItem(LAST_SCAN_KEY);
    setScan(null);
  };

  const added = scan?.items.filter((i) => i.status === 'ADDED' || i.status === 'PARTIAL') || [];
  const review = scan?.items.filter((i) => i.status !== 'ADDED') || [];

  return (
    <div className="container-xl py-4">
      <header className="page-header">
        <div>
          <h1 className="page-title">Order Cart</h1>
          <p className="page-subtitle">Review your medicines, then continue to payment.</p>
        </div>
        <div className="d-flex gap-2 flex-wrap">
          <PrescriptionUpload onError={setError} />
          <Link to="/catalog" className="btn btn-light"><i className="bi bi-grid me-1" /> Continue shopping</Link>
        </div>
      </header>

      <AlertMessage onClose={() => setError('')}>{error}</AlertMessage>

      {scan && (
        <section className="scan-banner card mb-4" aria-label="Prescription scan result">
          <div className="card-body">
            <div className="d-flex align-items-start gap-3">
              <span className="scan-banner-icon"><i className="bi bi-file-earmark-medical" /></span>
              <div className="flex-grow-1 min-w-0">
                <h2 className="h6 mb-1">
                  Prescription scanned · {scan.addedCount} item{scan.addedCount === 1 ? '' : 's'} added
                  {scan.reviewCount > 0 && <span className="text-warning-emphasis"> · {scan.reviewCount} need review</span>}
                </h2>
                <div className="small text-muted">
                  {scan.engine === 'GEMINI_VISION' ? `Read by Gemini Vision (${scan.model})` : 'Read with local OCR (Fallback Mode)'}
                  {scan.doctor && ` · ${scan.doctor}`}{scan.date && ` · ${scan.date}`}
                  {scan.prescriptionRequired && <> · Reference <b>{scan.prescriptionReference}</b></>}
                </div>
              </div>
              <button type="button" className="btn-close" aria-label="Dismiss scan summary" onClick={dismissScan} />
            </div>

            {scan.notices?.filter((n) => n.code !== 'RX_ATTACHED').map((n) => (
              <div key={n.code} className={`scan-notice scan-notice-${n.level}`}><i className="bi bi-info-circle" /> {n.message}</div>
            ))}

            {added.length > 0 && (
              <div className="scan-group">
                <div className="scan-group-title"><i className="bi bi-bag-check" /> Added to your cart</div>
                <ul className="scan-list">
                  {added.map((i, n) => (
                    <li key={`a${n}`}>
                      <span className="fw-semibold">{i.medicine.name} {i.medicine.strength}</span>
                      {i.medicine.prescriptionRequired && <span className="rx-tag ms-1">Rx</span>}
                      <span className="ms-auto">× {i.quantity}</span>
                      {i.status === 'PARTIAL' && <span className="scan-tag tone-warning">{i.reason}</span>}
                      {i.dosage && <span className="scan-sub">{i.dosage}{i.duration ? ` · ${i.duration}` : ''}</span>}
                    </li>
                  ))}
                </ul>
              </div>
            )}

            {review.filter((i) => i.status !== 'PARTIAL').length > 0 && (
              <div className="scan-group">
                <div className="scan-group-title text-warning-emphasis"><i className="bi bi-exclamation-triangle" /> Needs your review</div>
                <ul className="scan-list">
                  {review.filter((i) => i.status !== 'PARTIAL').map((i, n) => (
                    <li key={`r${n}`}>
                      <span className="fw-semibold">{i.medicine ? `${i.medicine.name} ${i.medicine.strength || ''}` : (i.name || i.line)}</span>
                      <span className={`scan-tag tone-${i.status === 'OUT_OF_STOCK' ? 'danger' : 'warning'}`}>{REVIEW_LABELS[i.status]}</span>
                      {i.reason && <span className="scan-sub">{i.reason}</span>}
                      {i.line && i.medicine && <span className="scan-sub">“{i.line}”</span>}
                      {i.suggestions?.length > 0 && (
                        <span className="scan-suggest">
                          {i.suggestions.slice(0, 3).map((s) => (
                            <Link key={s} to={`/catalog?search=${encodeURIComponent(s)}`} className="btn btn-sm btn-outline-brand">
                              <i className="bi bi-search" /> {s}
                            </Link>
                          ))}
                        </span>
                      )}
                    </li>
                  ))}
                </ul>
              </div>
            )}
          </div>
        </section>
      )}

      <div className="row justify-content-center">
        <div className="col-lg-8 col-xl-7">
          <CartPanel title="Items in your order" />
        </div>
      </div>
    </div>
  );
}
