import { useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { api } from '../api/client';
import { useCart } from '../context/CartContext';
import { resizeForUpload } from '../utils/image';

const ACCEPT = 'image/jpeg,image/png,image/webp';
const MAX_BYTES = 8 * 1024 * 1024;
// Larger originals are not even decoded (memory); anything up to this is shrunk before upload.
const MAX_SOURCE_BYTES = 40 * 1024 * 1024;
export const LAST_SCAN_KEY = 'zzp.lastScan';

/**
 * "Upload Prescription" button. Sends the image to the scanner, adds the in-stock
 * matches to the cart, attaches the prescription reference for Rx items and opens
 * the cart with a summary of what was added and what needs review.
 */
export default function PrescriptionUpload({ className = 'btn btn-outline-brand', label = 'Upload Prescription', compact = false, onError, onScanned }) {
  const inputRef = useRef(null);
  const navigate = useNavigate();
  const { addMany, attachPrescription } = useCart();
  const [progress, setProgress] = useState(null);
  const [phase, setPhase] = useState('');

  const fail = (message) => {
    setProgress(null);
    if (onError) onError(message);
    else window.dispatchEvent(new CustomEvent('zzp:toast', { detail: message }));
  };

  const handleFile = async (file) => {
    if (!file) return;
    if (!ACCEPT.split(',').includes(file.type)) {
      fail('Please choose a JPG, PNG or WEBP image of the prescription.');
      return;
    }
    if (file.size > MAX_SOURCE_BYTES) {
      fail('That image is too large. Please upload a photo under 40 MB.');
      return;
    }
    setProgress(0);
    setPhase('Preparing image');
    try {
      // Phone photos are shrunk to about 1600 px on the longest side: faster upload and AI reading.
      const { file: upload } = await resizeForUpload(file);
      if (upload.size > MAX_BYTES) {
        fail('That image is larger than 8 MB even after resizing. Please upload a smaller photo.');
        return;
      }
      setPhase('Uploading');
      const scan = await api.scanPrescription(upload, (pct) => {
        setProgress(pct);
        if (pct >= 100) setPhase('Reading prescription');
      });
      const lines = scan.items
        .filter((i) => (i.status === 'ADDED' || i.status === 'PARTIAL') && i.medicine)
        .map((i) => ({ medicine: i.medicine, quantity: i.quantity }));
      addMany(lines);
      if (scan.prescriptionRequired) attachPrescription(scan.prescriptionReference, scan.referenceExpiresAt);
      sessionStorage.setItem(LAST_SCAN_KEY, JSON.stringify(scan));
      setProgress(null);
      onScanned?.(scan);
      navigate('/cart', { state: { scan } });
    } catch (err) {
      fail(err.message);
    } finally {
      if (inputRef.current) inputRef.current.value = '';
    }
  };

  const busy = progress !== null;
  return (
    <>
      <button type="button" className={className} onClick={() => inputRef.current?.click()} disabled={busy}
        title="Scan a prescription photo and add its medicines to your cart">
        <i className="bi bi-file-earmark-medical" />{!compact && <span className="ms-1">{label}</span>}
      </button>
      <input ref={inputRef} type="file" accept={ACCEPT} hidden onChange={(e) => handleFile(e.target.files?.[0])}
        aria-label="Prescription image" />
      {busy && (
        <div className="rx-scan-overlay" role="status" aria-live="polite">
          <div className="rx-scan-card">
            <div className="rx-scan-visual"><i className="bi bi-file-earmark-medical" /><span className="rx-scan-beam" /></div>
            <div className="fw-semibold">{phase}…</div>
            <div className="progress rx-scan-progress" role="progressbar" aria-valuenow={progress} aria-valuemin={0} aria-valuemax={100}>
              <div className={`progress-bar ${progress >= 100 ? 'progress-bar-striped progress-bar-animated' : ''}`} style={{ width: `${Math.max(progress, 4)}%` }} />
            </div>
            <small className="text-muted">
              {phase === 'Preparing image' ? 'Resizing the photo for a faster scan'
                : progress >= 100 ? 'Matching medicines against the catalog' : `${progress}% uploaded`}
            </small>
          </div>
        </div>
      )}
    </>
  );
}
