import { useState } from 'react';
import { api } from '../../api/client';
import { AlertMessage } from '../../components/Feedback';
import { MILESTONES, STATUS_META, nextStatus } from '../../utils/format';

/** Admin control to move an order forward along its milestones. */
export default function StatusUpdateForm({ order, onUpdated }) {
  const upcoming = MILESTONES.slice(MILESTONES.indexOf(order.status) + 1);
  const [status, setStatus] = useState(nextStatus(order.status) || '');
  const [note, setNote] = useState('');
  const [location, setLocation] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [success, setSuccess] = useState('');

  if (upcoming.length === 0) {
    return (
      <>
        {success && <AlertMessage type="success" onClose={() => setSuccess('')}>{success}</AlertMessage>}
        <p className="text-muted small mb-0"><i className="bi bi-check2-all" /> This order has been delivered.</p>
      </>
    );
  }

  const submit = async (e) => {
    e.preventDefault();
    setBusy(true);
    setError('');
    setSuccess('');
    try {
      const updated = await api.updateOrderStatus(order.id, {
        status, note: note.trim() || undefined, location: location.trim() || undefined,
      });
      setStatus(nextStatus(updated.status) || '');
      setNote('');
      setLocation('');
      setSuccess(`Order moved to ${STATUS_META[updated.status].label}.`);
      onUpdated(updated);
    } catch (err) {
      setError(err.message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <form onSubmit={submit}>
      <AlertMessage onClose={() => setError('')}>{error}</AlertMessage>
      {success && <AlertMessage type="success" onClose={() => setSuccess('')}>{success}</AlertMessage>}
      <div className="row g-2">
        <div className="col-md-4">
          <label className="form-label small" htmlFor={`status-${order.id}`}>Move to</label>
          <select id={`status-${order.id}`} className="form-select" value={status} onChange={(e) => setStatus(e.target.value)}>
            {upcoming.map((s) => <option key={s} value={s}>{STATUS_META[s].label}</option>)}
          </select>
        </div>
        <div className="col-md-4">
          <label className="form-label small" htmlFor={`loc-${order.id}`}>Location <span className="text-muted">(optional)</span></label>
          <input id={`loc-${order.id}`} className="form-control" maxLength={120} value={location}
            onChange={(e) => setLocation(e.target.value)} placeholder="e.g. Bengaluru hub" />
        </div>
        <div className="col-md-4">
          <label className="form-label small" htmlFor={`note-${order.id}`}>Note <span className="text-muted">(optional)</span></label>
          <input id={`note-${order.id}`} className="form-control" maxLength={300} value={note}
            onChange={(e) => setNote(e.target.value)} placeholder="Shown to the customer" />
        </div>
      </div>
      {upcoming.indexOf(status) > 0 && (
        <p className="small text-muted mt-2 mb-0"><i className="bi bi-info-circle" /> Skipped milestones will be recorded automatically.</p>
      )}
      <button type="submit" className="btn btn-brand mt-3" disabled={busy || !status}>
        {busy ? <span className="spinner-border spinner-border-sm me-2" /> : <i className="bi bi-arrow-right-circle me-2" />}
        Update status
      </button>
    </form>
  );
}
