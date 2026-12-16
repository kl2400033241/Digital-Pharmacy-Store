import { useCallback, useEffect, useRef, useState } from 'react';
import { api } from '../../api/client';
import { useAuth } from '../../context/AuthContext';
import { AssistantCard } from './AssistantCards';
import AssistantSettings from './AssistantSettings';
import PrescriptionUpload from '../PrescriptionUpload';

const MAX_STORED = 40;
const storageKey = (userId) => `zzp.assistant.${userId}`;
const newId = () => `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 8)}`;

function loadHistory(userId) {
  try {
    return JSON.parse(sessionStorage.getItem(storageKey(userId))) || [];
  } catch {
    return [];
  }
}

const NOTICE_ICONS = {
  info: 'bi-info-circle',
  warning: 'bi-exclamation-triangle',
  danger: 'bi-exclamation-octagon',
};

/** Floating pharmacy assistant drawer, available on every signed-in page. */
export default function AssistantWidget() {
  const { user, isAdmin } = useAuth();
  const [open, setOpen] = useState(false);
  const [messages, setMessages] = useState(() => loadHistory(user.id));
  const [input, setInput] = useState('');
  const [busy, setBusy] = useState(false);
  const [status, setStatus] = useState(null);
  const [showSettings, setShowSettings] = useState(false);
  const listRef = useRef(null);
  const inputRef = useRef(null);

  useEffect(() => {
    sessionStorage.setItem(storageKey(user.id), JSON.stringify(messages.slice(-MAX_STORED)));
  }, [messages, user.id]);

  const refreshStatus = useCallback(() => api.assistantStatus().then(setStatus).catch(() => {}), []);

  useEffect(() => {
    if (open) {
      refreshStatus();
      setTimeout(() => inputRef.current?.focus(), 50);
    }
  }, [open, refreshStatus]);

  useEffect(() => {
    listRef.current?.scrollTo({ top: listRef.current.scrollHeight, behavior: 'smooth' });
  }, [messages, busy]);

  useEffect(() => {
    if (!open) return undefined;
    const onKey = (e) => e.key === 'Escape' && !showSettings && setOpen(false);
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, [open, showSettings]);

  const push = (msg) => setMessages((list) => [...list, { id: newId(), at: new Date().toISOString(), ...msg }]);

  const send = async (text) => {
    const message = (text ?? input).trim();
    if (!message || busy) return;
    setInput('');
    push({ role: 'user', text: message });
    setBusy(true);
    try {
      const res = await api.assistantChat(message);
      push({ role: 'assistant', text: res.reply, cards: res.cards, notices: res.notices, suggestions: res.suggestions, engine: res.engine, model: res.model, telemetryId: res.telemetryId });
      setStatus((s) => (s ? { ...s, lastEngine: res.engine, lastModel: res.model } : s));
    } catch (err) {
      push({ role: 'assistant', text: err.message, notices: [{ level: 'danger', code: 'ERROR', message: err.status === 429 ? 'Too many requests. Please wait a moment.' : 'The request did not complete.' }] });
    } finally {
      setBusy(false);
      inputRef.current?.focus();
    }
  };

  const onOrderPlaced = (res) => push({ role: 'assistant', text: res.reply, cards: res.cards, notices: res.notices, suggestions: res.suggestions, engine: 'ACTION' });
  const onPreviewClosed = (text) => push({ role: 'assistant', text, engine: 'ACTION' });

  const rate = (msg, rating) => {
    setMessages((list) => list.map((m) => (m.id === msg.id ? { ...m, rating } : m)));
    api.assistantFeedback(msg.telemetryId, rating).catch(() => {
      setMessages((list) => list.map((m) => (m.id === msg.id ? { ...m, rating: undefined } : m)));
    });
  };

  const clear = () => {
    setMessages([]);
    api.assistantClearHistory().catch(() => {});
  };

  const engineLive = status?.engine === 'GEMINI';
  const lastWasFallback = engineLive && status?.lastEngine === 'FALLBACK';
  const pillLabel = !status ? 'Connecting…' : engineLive && !lastWasFallback ? status.modelLabel : 'Fallback Mode';
  const pillTone = !status ? 'secondary' : engineLive && !lastWasFallback ? 'live' : 'fallback';
  const lastAssistant = [...messages].reverse().find((m) => m.role === 'assistant');
  const chips = (messages.length ? lastAssistant?.suggestions : null) || status?.suggestions
    || (isAdmin ? ['Run inventory audit', 'Show sales analytics', 'Run stock reconciliation', 'Show LLM metrics & alerts'] : ['Check medicine stock', 'Order medicines', 'Track my latest order', 'Reorder last prescription']);

  return (
    <>
      <button
        type="button"
        className={`za-fab ${open ? 'is-open' : ''}`}
        onClick={() => setOpen((v) => !v)}
        aria-label={open ? 'Close pharmacy assistant' : 'Open pharmacy assistant'}
        aria-expanded={open}
        aria-controls="za-drawer"
      >
        <i className={`bi ${open ? 'bi-x-lg' : 'bi-chat-heart'}`} aria-hidden="true" />
        {!open && <span className="za-fab-label">Assistant</span>}
      </button>

      {open && (
        <section id="za-drawer" className="za-drawer" role="dialog" aria-label="Pharmacy assistant">
          <header className="za-head">
            <div className="za-avatar" aria-hidden="true"><i className="bi bi-capsule-pill" /></div>
            <div className="min-w-0 flex-grow-1">
              <div className="za-title">Pharmacy Assistant</div>
              <span className={`za-pill za-pill-${pillTone}`} title={engineLive ? `Model: ${status?.model}` : 'Built-in assistant (no Gemini key or rate-limited)'}>
                <span className="za-pill-dot" /> {pillLabel}
              </span>
            </div>
            <button type="button" className="za-icon-btn" onClick={clear} title="Clear conversation" aria-label="Clear conversation" disabled={!messages.length}>
              <i className="bi bi-eraser" />
            </button>
            <button type="button" className="za-icon-btn" onClick={() => setShowSettings(true)} title="AI engine settings" aria-label="AI engine settings">
              <i className="bi bi-gear" />
            </button>
            <button type="button" className="za-icon-btn" onClick={() => setOpen(false)} aria-label="Close assistant">
              <i className="bi bi-chevron-down" />
            </button>
          </header>

          <div className="za-body" ref={listRef} aria-live="polite">
            {messages.length === 0 && (
              <div className="za-welcome">
                <div className="za-welcome-icon"><i className="bi bi-stars" /></div>
                <h3 className="h6 mb-1">Hi {user.fullName?.split(' ')[0] || 'there'}, how can I help?</h3>
                <p className="mb-0">
                  {isAdmin
                    ? 'Check stock, track any order, run inventory, sales and reconciliation reports, or review LLM metrics and alerts.'
                    : 'Check medicine availability and prices, order with one confirmation, upload a prescription, track deliveries or reorder your last order.'}
                </p>
              </div>
            )}
            {messages.map((m) => (
              <div key={m.id} className={`za-msg za-${m.role}`}>
                {m.text && <div className="za-bubble">{m.text}</div>}
                {m.notices?.map((n, i) => (
                  <div key={i} className={`za-notice za-notice-${n.level}`}>
                    <i className={`bi ${NOTICE_ICONS[n.level] || 'bi-info-circle'}`} /> {n.message}
                  </div>
                ))}
                {m.cards?.map((c, i) => (
                  <AssistantCard key={i} card={c} onOrderPlaced={onOrderPlaced} onPreviewClosed={onPreviewClosed} />
                ))}
                {m.role === 'assistant' && m.engine && m.engine !== 'ACTION' && (
                  <div className="za-meta">
                    <span>{m.engine === 'GEMINI' ? `Gemini · ${m.model}` : 'Built-in assistant'}</span>
                    {m.telemetryId && (
                      <span className="za-rate" role="group" aria-label="Rate this reply">
                        {['up', 'down'].map((r) => (
                          <button key={r} type="button" className={m.rating === r ? 'active' : ''} disabled={!!m.rating}
                            onClick={() => rate(m, r)} aria-label={r === 'up' ? 'Helpful' : 'Not helpful'} title={r === 'up' ? 'Helpful' : 'Not helpful'}>
                            <i className={`bi bi-hand-thumbs-${r}${m.rating === r ? '-fill' : ''}`} />
                          </button>
                        ))}
                      </span>
                    )}
                  </div>
                )}
              </div>
            ))}
            {busy && (
              <div className="za-msg za-assistant">
                <div className="za-bubble za-typing" aria-label="Assistant is working"><span /><span /><span /></div>
              </div>
            )}
          </div>

          <div className="za-chips" aria-label="Suggestions">
            {chips.slice(0, 4).map((c) => (
              <button key={c} type="button" className="za-chip" onClick={() => send(c)} disabled={busy}>{c}</button>
            ))}
          </div>

          <form className="za-input" onSubmit={(e) => { e.preventDefault(); send(); }}>
            {!isAdmin && status?.prescriptionScanEnabled !== false && (
              <PrescriptionUpload compact className="za-upload" label="Upload Prescription"
                onScanned={(scan) => {
                  const review = scan.reviewCount ? `, ${scan.reviewCount} need review` : '';
                  push({ role: 'assistant', engine: 'ACTION', text: `Prescription scanned: ${scan.addedCount} item(s) added to your cart${review}.` });
                  setOpen(false);
                }}
                onError={(message) => push({ role: 'assistant', text: message, notices: [{ level: 'warning', code: 'SCAN', message: 'The prescription could not be scanned.' }] })} />
            )}
            <textarea
              ref={inputRef}
              rows={1}
              value={input}
              maxLength={1000}
              placeholder={isAdmin ? 'Ask about stock, orders or analytics…' : 'e.g. Order 2 Paracetamol and 1 Vitamin D3'}
              onChange={(e) => setInput(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === 'Enter' && !e.shiftKey) {
                  e.preventDefault();
                  send();
                }
              }}
              aria-label="Message the pharmacy assistant"
            />
            <button type="submit" className="za-send" disabled={busy || !input.trim()} aria-label="Send">
              <i className="bi bi-send-fill" />
            </button>
          </form>
        </section>
      )}

      {showSettings && (
        <AssistantSettings status={status} onClose={() => setShowSettings(false)} onSaved={(s) => { setStatus(s); setShowSettings(false); }} />
      )}
    </>
  );
}
