export function PageLoader({ label = 'Loading…' }) {
  return (
    <div className="page-loader" role="status">
      <div className="spinner-border text-brand" aria-hidden="true" />
      <span>{label}</span>
    </div>
  );
}

export function AlertMessage({ type = 'danger', children, onClose }) {
  if (!children) return null;
  const icon = { danger: 'bi-exclamation-octagon', success: 'bi-check-circle', warning: 'bi-exclamation-triangle', info: 'bi-info-circle' }[type];
  return (
    <div className={`alert alert-${type} d-flex align-items-start gap-2 app-alert`} role="alert">
      <i className={`bi ${icon} flex-shrink-0 mt-1`} aria-hidden="true" />
      <div className="flex-grow-1">{children}</div>
      {onClose && <button type="button" className="btn-close btn-sm" aria-label="Dismiss" onClick={onClose} />}
    </div>
  );
}

export function EmptyState({ icon = 'bi-inbox', title, children, action }) {
  return (
    <div className="empty-state">
      <div className="empty-state-icon"><i className={`bi ${icon}`} aria-hidden="true" /></div>
      <h3 className="h6 mb-1">{title}</h3>
      {children && <p className="text-muted small mb-3">{children}</p>}
      {action}
    </div>
  );
}
