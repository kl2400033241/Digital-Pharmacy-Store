import { useCallback, useEffect, useState } from 'react';
import { api } from '../../api/client';
import { AlertMessage, EmptyState, PageLoader } from '../../components/Feedback';
import { formatDateTime } from '../../utils/format';

const STATUSES = ['SUCCESS', 'FALLBACK', 'RATE_LIMITED', 'AUTH_ERROR', 'PARSE_ERROR', 'TIMEOUT', 'NETWORK_ERROR', 'LOW_CONFIDENCE'];
const STATUS_TONE = {
  SUCCESS: 'success', FALLBACK: 'info', RATE_LIMITED: 'warning', AUTH_ERROR: 'danger', PARSE_ERROR: 'danger', TIMEOUT: 'warning', NETWORK_ERROR: 'danger', LOW_CONFIDENCE: 'warning',
};
const pct = (v) => `${(Number(v || 0) * 100).toFixed(0)}%`;
const num = (v) => Math.round(Number(v || 0)).toLocaleString();
const taskLabel = (t) => (t ? t.replaceAll('_', ' ') : '-');
const REFRESH_MS = 15000;

/** Observability & LLM Insights: alerts, model comparison, recent calls, health and Prometheus counters. */
export default function ObservabilityTab() {
  const [data, setData] = useState(null);
  const [filters, setFilters] = useState({ model: '', status: '' });
  const [error, setError] = useState('');
  const [acking, setAcking] = useState('');

  const load = useCallback(() => {
    api.observability({ ...filters, limit: 60 })
      .then((d) => { setData(d); setError(''); })
      .catch((err) => setError(err.message));
  }, [filters]);

  useEffect(() => {
    load();
    const t = setInterval(load, REFRESH_MS);
    return () => clearInterval(t);
  }, [load]);

  const acknowledge = async (id) => {
    setAcking(id);
    try {
      await api.acknowledgeAlert(id);
      load();
    } catch (err) {
      setError(err.message);
    } finally {
      setAcking('');
    }
  };

  if (!data) return error ? <AlertMessage>{error}</AlertMessage> : <PageLoader label="Loading observability data…" />;

  const { health, counters, thresholds, telemetry, recentCalls } = data;
  const alerts = telemetry.activeAlerts || [];
  const models = telemetry.models || [];
  const mistakes = telemetry.mistakes;
  const tokens = telemetry.tokens;

  return (
    <div className="obs">
      <AlertMessage onClose={() => setError('')}>{error}</AlertMessage>

      {/* ---- active alerts ---- */}
      {alerts.length === 0 ? (
        <div className="obs-ok"><i className="bi bi-shield-check" /> No active alerts. Thresholds: fallback &gt; {pct(thresholds.fallbackRateThreshold)} of the last {thresholds.fallbackWindow} calls, {thresholds.consecutiveFailures} consecutive failures, latency &gt; {thresholds.highLatencyMs} ms.</div>
      ) : (
        <div className="obs-alerts" aria-label="Active alerts">
          {alerts.map((a) => (
            <div key={a.id} className={`obs-alert obs-alert-${a.severity}`}>
              <i className={`bi ${a.severity === 'critical' ? 'bi-exclamation-octagon' : 'bi-exclamation-triangle'}`} />
              <div className="flex-grow-1 min-w-0">
                <div className="fw-semibold">{a.type.replaceAll('_', ' ')} {a.model && <span className="obs-muted">· {a.model}</span>} {a.task && <span className="obs-muted">· {taskLabel(a.task)}</span>}</div>
                <div className="small">{a.message}</div>
                <div className="obs-muted small">First {formatDateTime(a.firstSeenAt)} · last {formatDateTime(a.lastSeenAt)} · {a.occurrences}×</div>
              </div>
              <button type="button" className="btn btn-sm btn-light" disabled={acking === a.id} onClick={() => acknowledge(a.id)}>
                {acking === a.id ? <span className="spinner-border spinner-border-sm" /> : <><i className="bi bi-check2" /> Acknowledge</>}
              </button>
            </div>
          ))}
        </div>
      )}

      {/* ---- health and counters ---- */}
      <div className="obs-grid">
        <div className="obs-tile">
          <span className="obs-tile-label">Health</span>
          <span className={`obs-tile-value ${health.status === 'UP' ? 'text-success' : 'text-danger'}`}>{health.status}</span>
          <span className="obs-muted small">DB {health.database} · up {Math.floor(health.uptimeSeconds / 3600)}h {Math.floor((health.uptimeSeconds % 3600) / 60)}m</span>
        </div>
        {[
          ['LLM calls', counters.llmCalls, 'pharmacy.llm.calls'],
          ['Alerts triggered', counters.alertsTriggered, 'pharmacy.alerts.triggered'],
          ['Prescription scans', counters.prescriptionScans, 'pharmacy.prescription.scans'],
          ['Orders created', counters.ordersCreated, 'pharmacy.orders.created'],
          ['HTTP requests', counters.httpRequests, 'pharmacy.http.requests'],
        ].map(([label, value, metric]) => (
          <div key={metric} className="obs-tile" title={`Prometheus: ${metric}`}>
            <span className="obs-tile-label">{label}</span>
            <span className="obs-tile-value">{Math.round(value)}</span>
            <code className="obs-muted small">{metric}</code>
          </div>
        ))}
      </div>

      {/* ---- token consumption (llm_call_logs) ---- */}
      {tokens && (
        <div className="obs-grid" aria-label="Token consumption">
          <div className="obs-tile" title="Sum of total_tokens in llm_call_logs">
            <span className="obs-tile-label">Total tokens</span>
            <span className="obs-tile-value">{num(tokens.totalTokens)}</span>
            <span className="obs-muted small">{tokens.persisted ? 'all persisted calls' : 'in-memory window (DB unavailable)'}</span>
          </div>
          <div className="obs-tile">
            <span className="obs-tile-label">Input / output</span>
            <span className="obs-tile-value">{num(tokens.inputTokens)} <span className="obs-muted">/</span> {num(tokens.outputTokens)}</span>
            <span className="obs-muted small">prompt / candidates tokens</span>
          </div>
          <div className="obs-tile">
            <span className="obs-tile-label">Avg tokens per call</span>
            <span className="obs-tile-value">{num(tokens.avgTotalTokensPerCall)}</span>
            <span className="obs-muted small">{num(tokens.callsWithUsage)} of {num(tokens.calls)} calls reported usage</span>
          </div>
        </div>
      )}

      {/* ---- model comparison ---- */}
      <section className="card obs-card">
        <div className="card-header d-flex justify-content-between align-items-center">
          <h2 className="h6 mb-0"><i className="bi bi-bar-chart-line me-2" />Model comparison</h2>
          <span className="obs-muted small">{num(telemetry.recordedCalls)} calls recorded{telemetry.persistent ? ' (persisted)' : ''} · stats over the last {num(telemetry.bufferCapacity)} calls</span>
        </div>
        {models.length === 0 ? (
          <div className="card-body"><EmptyState icon="bi-activity" title="No LLM calls yet">Assistant chats and prescription scans appear here.</EmptyState></div>
        ) : (
          <div className="table-responsive">
            <table className="table align-middle mb-0 obs-table">
              <thead>
                <tr><th>Model</th><th>Calls</th><th>Success</th><th>Fallback</th><th>Errors</th><th>Avg / p95</th><th>Mistake rate</th><th>Tokens in / out</th><th>Avg tokens</th><th>Feedback</th><th>Best task</th><th>Weak task</th></tr>
              </thead>
              <tbody>
                {models.map((m) => (
                  <tr key={m.model}>
                    <td><div className="fw-semibold">{m.label}</div><code className="obs-muted small">{m.model}</code></td>
                    <td>{m.calls}</td>
                    <td><Meter value={m.successRate} tone="success" /></td>
                    <td>{pct(m.fallbackRate)}</td>
                    <td className={m.errorRate > 0 ? 'text-danger' : ''}>{pct(m.errorRate)}</td>
                    <td>{Math.round(m.avgLatencyMs)} / {m.p95LatencyMs} ms</td>
                    <td className={m.unresolvedRate > 0.3 ? 'text-warning-emphasis fw-semibold' : ''}>{pct(m.unresolvedRate)}</td>
                    <td className="text-nowrap" title={`${num(m.totalTokens)} total tokens`}>{num(m.inputTokens)} / {num(m.outputTokens)}</td>
                    <td>{num(m.avgTotalTokens)}</td>
                    <td><i className="bi bi-hand-thumbs-up" /> {m.positiveFeedback} <i className="bi bi-hand-thumbs-down ms-1" /> {m.negativeFeedback}</td>
                    <td><span className="obs-task good">{taskLabel(m.bestTask)}</span></td>
                    <td>{m.weakTask && m.weakTask !== m.bestTask ? <span className="obs-task weak">{taskLabel(m.weakTask)}</span> : '-'}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>

      {mistakes && (mistakes.failedCalls + mistakes.lowConfidenceCalls + mistakes.negativeFeedback) > 0 && (
        <div className="obs-mistakes small">
          <b>Mistakes:</b> {mistakes.failedCalls} failed · {mistakes.lowConfidenceCalls} low confidence · {mistakes.callsWithUnresolvedItems} with unresolved items · {mistakes.negativeFeedback} thumbs-down
          {Object.keys(mistakes.byModel || {}).length > 0 && <> · by model: {Object.entries(mistakes.byModel).map(([k, v]) => `${k} ${v}`).join(', ')}</>}
        </div>
      )}

      {/* ---- recent calls ---- */}
      <section className="card obs-card">
        <div className="card-header d-flex flex-wrap gap-2 justify-content-between align-items-center">
          <h2 className="h6 mb-0"><i className="bi bi-list-columns me-2" />Recent calls</h2>
          <div className="d-flex gap-2">
            <select className="form-select form-select-sm" aria-label="Filter by model" value={filters.model}
              onChange={(e) => setFilters((f) => ({ ...f, model: e.target.value }))}>
              <option value="">All models</option>
              {models.map((m) => <option key={m.model} value={m.model}>{m.label}</option>)}
            </select>
            <select className="form-select form-select-sm" aria-label="Filter by status" value={filters.status}
              onChange={(e) => setFilters((f) => ({ ...f, status: e.target.value }))}>
              <option value="">All statuses</option>
              {STATUSES.map((s) => <option key={s} value={s}>{s.replaceAll('_', ' ').toLowerCase()}</option>)}
            </select>
            <button type="button" className="btn btn-sm btn-light" onClick={load} title="Refresh" aria-label="Refresh"><i className="bi bi-arrow-clockwise" /></button>
          </div>
        </div>
        {recentCalls.length === 0 ? (
          <div className="card-body text-muted small">No calls match these filters.</div>
        ) : (
          <div className="table-responsive obs-log">
            <table className="table table-sm align-middle mb-0 obs-table">
              <thead><tr><th>Time</th><th>Task</th><th>Model</th><th>Status</th><th>Latency</th><th>Tokens</th><th>Matched / unresolved</th><th>Reason</th><th>Request</th></tr></thead>
              <tbody>
                {recentCalls.map((c) => (
                  <tr key={c.id}>
                    <td className="text-nowrap">{formatDateTime(c.timestamp)}</td>
                    <td>{taskLabel(c.task)}</td>
                    <td><code className="small">{c.model}</code></td>
                    <td><span className={`status-badge tone-${STATUS_TONE[c.status] || 'secondary'}`}>{c.status.replaceAll('_', ' ').toLowerCase()}</span>
                      {c.feedback && <i className={`bi bi-hand-thumbs-${c.feedback} ms-1`} title={`User rated ${c.feedback}`} />}</td>
                    <td className={c.latencyMs > thresholds.highLatencyMs ? 'text-danger fw-semibold' : ''}>{c.latencyMs} ms</td>
                    <td className="text-nowrap" title={`input ${c.inputTokens || 0} · output ${c.outputTokens || 0}${c.langfuseTraceId ? ` · Langfuse trace ${c.langfuseTraceId}` : ''}`}>
                      {c.totalTokens ? num(c.totalTokens) : <span className="obs-muted">0</span>}
                      {c.langfuseTraceId && <i className="bi bi-diagram-3 ms-1 obs-muted" aria-label="Traced in Langfuse" />}</td>
                    <td>{c.matchedItems} / <span className={c.unresolvedItems ? 'text-warning-emphasis' : ''}>{c.unresolvedItems}</span></td>
                    <td className="obs-reason" title={c.reason}>{c.reason || '-'}</td>
                    <td><code className="obs-muted small">{c.requestId ? c.requestId.slice(0, 8) : '-'}</code></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>
      <p className="obs-muted small mb-0">
        Prometheus scrape endpoint: <code>/actuator/prometheus</code> (admin token required) · webhook {thresholds.webhookConfigured ? 'configured' : 'not configured'} · alert cooldown {thresholds.cooldownSeconds}s · refreshes every {REFRESH_MS / 1000}s
      </p>
    </div>
  );
}

function Meter({ value, tone }) {
  return (
    <div className="obs-meter" title={pct(value)}>
      <span className={`tone-${tone}`} style={{ width: `${Math.round((value || 0) * 100)}%` }} />
      <b>{pct(value)}</b>
    </div>
  );
}
