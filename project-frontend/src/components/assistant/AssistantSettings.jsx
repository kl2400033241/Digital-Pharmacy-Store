import { useEffect, useRef, useState } from 'react';
import { api } from '../../api/client';

const MODEL_NOTES = {
  'gemini-3.5-flash-lite': 'Fastest, highest free-tier request quota. Recommended.',
  'gemini-3.1-flash-lite': 'Lightweight fallback with its own free-tier quota.',
  'gemini-3.8-flash': 'Stronger reasoning, lower free-tier rate limits.',
};

// Google AI Studio key formats: legacy standard keys ("AIza…") and the newer auth keys ("AQ.…").
// The server applies the same rules; this check only gives instant feedback.
const KEY_PATTERNS = [/^AIza[0-9A-Za-z_-]{35}$/, /^AQ\.[0-9A-Za-z_-]{20,200}$/];
export const isValidApiKey = (key) => KEY_PATTERNS.some((p) => p.test(key));

/** AI engine settings: a session-only API key (kept in server memory) and the preferred free-tier model. */
export default function AssistantSettings({ status, onClose, onSaved }) {
  const [model, setModel] = useState(status?.model || 'gemini-3.5-flash-lite');
  const [apiKey, setApiKey] = useState('');
  const [reveal, setReveal] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const dialogRef = useRef(null);

  useEffect(() => {
    dialogRef.current?.querySelector('select, input, button')?.focus();
    const onKey = (e) => e.key === 'Escape' && onClose();
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, [onClose]);

  const save = async (payload) => {
    setSaving(true);
    setError('');
    try {
      const next = await api.assistantSettings(payload);
      setApiKey('');
      onSaved(next);
    } catch (err) {
      setError(err.message);
    } finally {
      setSaving(false);
    }
  };

  const trimmedKey = apiKey.trim();
  const keyInvalid = trimmedKey !== '' && !isValidApiKey(trimmedKey);

  const submit = (e) => {
    e.preventDefault();
    if (keyInvalid) {
      setError('That doesn\'t look like a Google AI Studio API key. Keys start with "AIza" or "AQ.".');
      return;
    }
    save({ model, apiKey: trimmedKey || undefined });
  };

  return (
    <div className="za-modal-backdrop" onMouseDown={(e) => e.target === e.currentTarget && onClose()}>
      <form className="za-modal" role="dialog" aria-modal="true" aria-labelledby="za-settings-title" ref={dialogRef} onSubmit={submit}>
        <div className="za-modal-head">
          <h2 id="za-settings-title" className="h6 mb-0"><i className="bi bi-sliders" /> AI Engine Settings</h2>
          <button type="button" className="btn-close" aria-label="Close" onClick={onClose} />
        </div>

        <div className="za-modal-body">
          <fieldset className="mb-3">
            <legend className="form-label">Gemini model (Google AI Studio free tier)</legend>
            <div className="za-model-options">
              {(status?.models || []).map((m) => (
                <label key={m.id} className={`za-model-option ${model === m.id ? 'active' : ''}`}>
                  <input type="radio" name="za-model" value={m.id} checked={model === m.id} onChange={() => setModel(m.id)} />
                  <span>
                    <strong>{m.label}</strong>
                    <small>{MODEL_NOTES[m.id] || m.id}</small>
                  </span>
                </label>
              ))}
            </div>
            <div className="za-hint">If a model hits its rate limit, the assistant retries with backoff, moves to the next model, and finally uses the built-in assistant.</div>
          </fieldset>

          <label className="form-label" htmlFor="za-api-key">Google AI Studio API key</label>
          <div className="input-group input-group-sm">
            <input
              id="za-api-key"
              type={reveal ? 'text' : 'password'}
              className={`form-control ${keyInvalid ? 'is-invalid' : ''}`}
              aria-invalid={keyInvalid}
              aria-describedby="za-api-key-help"
              autoComplete="off"
              spellCheck={false}
              placeholder={status?.keyActive ? `Active (${status.keySource === 'SESSION' ? 'this session' : 'server'}) ${status.keyHint || ''}` : 'Paste a key to enable Gemini'}
              value={apiKey}
              onChange={(e) => setApiKey(e.target.value)}
              maxLength={256}
            />
            <button type="button" className="btn btn-outline-secondary" onClick={() => setReveal((v) => !v)} aria-label={reveal ? 'Hide key' : 'Show key'}>
              <i className={`bi ${reveal ? 'bi-eye-slash' : 'bi-eye'}`} />
            </button>
          </div>
          {status?.keyProblem && (
            <div className="za-notice za-notice-danger mt-2" role="alert">
              <i className="bi bi-key" /> <b>{status.keySource === 'SESSION' ? 'Your session key' : 'The server key'} was rejected.</b>{' '}
              {status.keyProblem} {status.keySource !== 'SESSION' && 'You can paste a working key here to use it for your session.'}
            </div>
          )}
          <div id="za-api-key-help" className={`za-hint ${keyInvalid ? 'text-danger' : ''}`}>
            Accepts both AI Studio key formats: <code>AQ.…</code> (current) and <code>AIza…</code> (legacy).
          </div>
          <div className="za-hint">
            <i className="bi bi-shield-lock" /> Kept only in server memory for your session. It is never saved to disk or in this browser,
            and is forgotten when the session expires.
          </div>
          {status?.keySource === 'SESSION' && (
            <button type="button" className="btn btn-sm btn-link text-danger px-0" onClick={() => save({ clearKey: true })} disabled={saving}>
              <i className="bi bi-trash3" /> Forget my session key
            </button>
          )}
          {error && <div className="za-inline-error mt-2"><i className="bi bi-exclamation-octagon" /> {error}</div>}
        </div>

        <div className="za-modal-foot">
          <button type="button" className="btn btn-sm btn-outline-secondary" onClick={onClose}>Close</button>
          <button type="submit" className="btn btn-sm btn-primary" disabled={saving || keyInvalid}>
            {saving ? <span className="spinner-border spinner-border-sm" aria-hidden="true" /> : <i className="bi bi-check2" />} Save
          </button>
        </div>
      </form>
    </div>
  );
}
