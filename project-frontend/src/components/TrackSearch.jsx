import { useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { api } from '../api/client';

export default function TrackSearch({ initial = '' }) {
  const [value, setValue] = useState(initial);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const navigate = useNavigate();

  const submit = async (e) => {
    e.preventDefault();
    if (!value.trim()) return;
    setBusy(true);
    setError('');
    try {
      const order = await api.track(value);
      navigate(`/orders/${order.id}`);
    } catch (err) {
      setError(err.status === 404 ? 'No order found with that tracking number on your account.' : err.message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <form className="track-search" onSubmit={submit} role="search">
      <div className="input-group input-group-lg input-icon">
        <span className="input-group-text"><i className="bi bi-upc-scan" /></span>
        <input className={`form-control${error ? ' is-invalid' : ''}`} placeholder="Enter tracking number, e.g. ZZP261210AB12CD"
          aria-label="Tracking number" value={value} onChange={(e) => setValue(e.target.value.toUpperCase())} maxLength={32} />
        <button className="btn btn-brand px-4" type="submit" disabled={busy || !value.trim()}>
          {busy ? <span className="spinner-border spinner-border-sm" /> : <><i className="bi bi-search me-1" /> Track</>}
        </button>
      </div>
      {error && <div className="text-danger small mt-2"><i className="bi bi-exclamation-circle" /> {error}</div>}
    </form>
  );
}
