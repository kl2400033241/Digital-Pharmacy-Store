import { Link } from 'react-router-dom';
import { STATUS_META, formatCurrency } from '../../utils/format';

/* Admin analytics cards rendered in the assistant: computed natively by the backend (JPA queries). */

const pct = (v) => `${Math.round((v || 0) * 100)}%`;

export function InventoryReportCard({ report }) {
  const restock = report.restockSuggestions || [];
  return (
    <div className="za-card">
      <div className="za-card-head"><i className="bi bi-box-seam" /> Inventory audit <span className="za-card-sub">{report.elapsedMs} ms</span></div>
      <div className="za-kpis">
        <div><span>{report.activeSkus}</span>active SKUs</div>
        <div><span>{formatCurrency(report.valuation)}</span>stock value</div>
        <div><span>{report.units}</span>units</div>
      </div>
      <div className="za-stats">
        <span className="stock-in"><b>{report.inStock}</b> in stock</span>
        <span className="stock-low"><b>{report.lowStock}</b> low</span>
        <span className="stock-out"><b>{report.outOfStock}</b> out</span>
        <span><b>{report.rxSkus}</b> Rx</span>
      </div>
      {restock.length > 0 && (
        <div className="za-section">
          <div className="za-section-title">Restock suggestions</div>
          <table className="za-mini-table">
            <thead><tr><th>Medicine</th><th>Stock</th><th>Cover</th><th>Order</th></tr></thead>
            <tbody>
              {restock.slice(0, 6).map((r) => (
                <tr key={r.medicineId}>
                  <td>{r.name}</td>
                  <td className={r.status === 'OUT_OF_STOCK' ? 'stock-out' : r.status === 'LOW_STOCK' ? 'stock-low' : ''}>{r.stock}</td>
                  <td>{r.daysOfCover == null ? '-' : `${r.daysOfCover} d`}</td>
                  <td className="fw-bold">+{r.recommendedQty}</td>
                </tr>
              ))}
            </tbody>
          </table>
          <div className="za-hint">Demand over {report.model?.demandWindowDays} days, {report.model?.leadTimeDays}-day lead time, {report.model?.coverDays} days of cover.</div>
        </div>
      )}
      {report.byCategory?.length > 0 && (
        <div className="za-section">
          <div className="za-section-title">Value by category</div>
          {report.byCategory.slice(0, 5).map((c) => (
            <div key={c.category} className="za-bar-row">
              <span>{c.category}</span>
              <div className="za-bar"><span style={{ width: `${Math.max(4, (Number(c.valuation) / Math.max(1, Number(report.valuation))) * 100)}%` }} /></div>
              <b>{formatCurrency(c.valuation)}</b>
            </div>
          ))}
        </div>
      )}
    </div>
  );
}

export function SalesReportCard({ report }) {
  return (
    <div className="za-card">
      <div className="za-card-head"><i className="bi bi-graph-up-arrow" /> Sales analytics <span className="za-card-sub">{report.elapsedMs} ms</span></div>
      <div className="za-kpis">
        <div><span>{report.orders}</span>orders</div>
        <div><span>{formatCurrency(report.revenue)}</span>revenue</div>
        <div><span>{formatCurrency(report.averageOrderValue)}</span>avg order</div>
      </div>
      <div className="za-stats"><span><b>{report.ordersLast30Days}</b> orders · <b>{formatCurrency(report.revenueLast30Days)}</b> in the last 30 days</span></div>
      <div className="za-chips-row">
        {report.byStatus?.map((s) => (
          <span key={s.key} className={`status-badge tone-${STATUS_META[s.key]?.tone || 'secondary'}`}>{STATUS_META[s.key]?.label || s.key}: {s.orders}</span>
        ))}
      </div>
      {report.topSellers?.length > 0 && (
        <table className="za-mini-table">
          <thead><tr><th>Top seller</th><th>Units</th><th>Revenue</th></tr></thead>
          <tbody>
            {report.topSellers.slice(0, 5).map((s) => (
              <tr key={s.medicineId}><td>{s.name}</td><td>{s.units}</td><td>{formatCurrency(s.revenue)}</td></tr>
            ))}
          </tbody>
        </table>
      )}
      {report.fulfilmentHours?.length > 0 && (
        <div className="za-med-meta mt-1">
          Avg hours from placement: {report.fulfilmentHours.map((f) => `${STATUS_META[f.milestone]?.label || f.milestone} ${f.avgHours}h`).join(' · ')}
        </div>
      )}
    </div>
  );
}

export function ReconciliationCard({ report }) {
  return (
    <div className="za-card">
      <div className="za-card-head">
        <i className="bi bi-clipboard2-check" /> Stock reconciliation
        <span className={`status-badge ms-auto tone-${report.consistent ? 'success' : 'warning'}`}>{report.consistent ? 'Consistent' : `${report.issueCount} issue${report.issueCount === 1 ? '' : 's'}`}</span>
      </div>
      <div className="za-stats">
        <span><b>{report.checked?.orders}</b> orders</span>
        <span><b>{report.checked?.orderItems}</b> items</span>
        <span><b>{report.checked?.historyEntries}</b> history</span>
        <span><b>{report.checked?.medicines}</b> medicines</span>
      </div>
      {report.issues?.slice(0, 5).map((i, n) => <div key={n} className="za-med-meta">• {i.check} · {i.ref}: {i.detail}</div>)}
      {report.openOrderCommitments?.length > 0 && (
        <table className="za-mini-table">
          <thead><tr><th>Committed to open orders</th><th>Units</th><th>Stock</th></tr></thead>
          <tbody>
            {report.openOrderCommitments.slice(0, 5).map((c) => (
              <tr key={c.medicineId}><td>{c.name}</td><td>{c.openOrderUnits}</td><td>{c.stock}</td></tr>
            ))}
          </tbody>
        </table>
      )}
    </div>
  );
}

export function LlmInsightsCard({ summary }) {
  const models = summary.models || [];
  const alerts = summary.activeAlerts || [];
  return (
    <div className="za-card">
      <div className="za-card-head"><i className="bi bi-activity" /> LLM metrics &amp; alerts <span className="za-card-sub">{summary.recordedCalls} calls</span></div>
      {alerts.length > 0 && (
        <div className="za-section-flush">
          {alerts.slice(0, 3).map((a) => (
            <div key={a.id} className={`za-notice za-notice-${a.severity === 'critical' ? 'danger' : 'warning'}`}>
              <i className="bi bi-bell" /> <b>{a.type.replaceAll('_', ' ')}</b> · {a.message}
            </div>
          ))}
        </div>
      )}
      {models.length === 0 ? (
        <div className="za-med-meta">No assistant calls recorded yet.</div>
      ) : (
        <table className="za-mini-table">
          <thead><tr><th>Engine</th><th>Calls</th><th>OK</th><th>Avg</th><th>Unres.</th></tr></thead>
          <tbody>
            {models.map((m) => (
              <tr key={m.model} title={`Best: ${m.bestTask || '-'} · Weak: ${m.weakTask || '-'}`}>
                <td>{m.label}</td>
                <td>{m.calls}</td>
                <td>{pct(m.successRate + m.fallbackRate)}</td>
                <td>{Math.round(m.avgLatencyMs)} ms</td>
                <td>{pct(m.unresolvedRate)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      <Link to="/admin?tab=observability" className="btn btn-sm btn-link p-0 mt-1"><i className="bi bi-speedometer" /> Open the observability dashboard</Link>
    </div>
  );
}
