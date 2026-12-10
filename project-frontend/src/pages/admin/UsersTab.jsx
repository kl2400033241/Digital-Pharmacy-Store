import { useCallback, useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { api } from '../../api/client';
import { useAuth } from '../../context/AuthContext';
import { AlertMessage, EmptyState, PageLoader } from '../../components/Feedback';
import { StatusBadge } from '../../components/StatusBadge';
import { formatCurrency, formatDate, formatDateTime, initials } from '../../utils/format';
import Modal from './Modal';

export default function UsersTab({ onChanged }) {
  const { user: me } = useAuth();
  const [users, setUsers] = useState(null);
  const [search, setSearch] = useState('');
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [detail, setDetail] = useState(null);
  const [busyId, setBusyId] = useState(null);

  useEffect(() => { api.users().then(setUsers).catch((err) => setError(err.message)); }, []);

  const update = async (u, patch, message) => {
    setBusyId(u.id);
    setError('');
    setNotice('');
    try {
      const updated = await api.updateUser(u.id, patch);
      setUsers((list) => list.map((x) => (x.id === updated.id ? updated : x)));
      setNotice(message(updated));
      onChanged?.();
    } catch (err) {
      setError(err.message);
    } finally {
      setBusyId(null);
    }
  };

  const openDetail = (id) => api.user(id).then(setDetail).catch((err) => setError(err.message));
  const closeDetail = useCallback(() => setDetail(null), []);

  const q = search.trim().toLowerCase();
  const visible = (users || []).filter((u) => !q || [u.fullName, u.email, u.role].some((v) => v.toLowerCase().includes(q)));

  return (
    <div>
      <div className="input-group input-icon admin-search mb-3">
        <span className="input-group-text"><i className="bi bi-search" /></span>
        <input type="search" className="form-control" placeholder="Search by name, email or role…" value={search}
          onChange={(e) => setSearch(e.target.value)} aria-label="Search users" />
      </div>
      <AlertMessage onClose={() => setError('')}>{error}</AlertMessage>
      {notice && <AlertMessage type="success" onClose={() => setNotice('')}>{notice}</AlertMessage>}

      {users === null ? <PageLoader /> : visible.length === 0 ? <EmptyState icon="bi-people" title="No users found" /> : (
        <div className="card table-card">
          <div className="table-responsive">
            <table className="table table-hover align-middle mb-0 admin-table">
              <thead>
                <tr><th>User</th><th>Role</th><th>Status</th><th>Joined</th><th>Last sign-in</th><th className="text-end">Actions</th></tr>
              </thead>
              <tbody>
                {visible.map((u) => {
                  const self = u.id === me.id;
                  return (
                    <tr key={u.id} className={u.enabled ? '' : 'row-muted'}>
                      <td>
                        <div className="d-flex align-items-center gap-2">
                          <span className="avatar">{initials(u.fullName)}</span>
                          <div>
                            <div className="fw-semibold">{u.fullName} {self && <span className="badge text-bg-light">You</span>}</div>
                            <div className="small text-muted">{u.email}</div>
                          </div>
                        </div>
                      </td>
                      <td>
                        <select className="form-select form-select-sm role-select" value={u.role} disabled={self || busyId === u.id}
                          aria-label={`Role for ${u.fullName}`}
                          onChange={(e) => update(u, { role: e.target.value }, (x) => `${x.fullName} is now ${x.role}.`)}>
                          <option value="USER">USER</option>
                          <option value="ADMIN">ADMIN</option>
                        </select>
                      </td>
                      <td><span className={`status-badge tone-${u.enabled ? 'success' : 'danger'}`}>{u.enabled ? 'Active' : 'Suspended'}</span></td>
                      <td className="small">{formatDate(u.createdAt)}</td>
                      <td className="small">{u.lastLoginAt ? formatDateTime(u.lastLoginAt) : <span className="text-muted">Never</span>}</td>
                      <td className="text-end text-nowrap">
                        <button type="button" className="btn btn-sm btn-outline-brand me-1" onClick={() => openDetail(u.id)}
                          title="View account" aria-label={`View ${u.fullName}`}><i className="bi bi-person-lines-fill" /></button>
                        <button type="button" className={`btn btn-sm ${u.enabled ? 'btn-outline-danger' : 'btn-outline-success'}`}
                          disabled={self || busyId === u.id}
                          onClick={() => update(u, { enabled: !u.enabled }, (x) => `${x.fullName} has been ${x.enabled ? 'reactivated' : 'suspended'}.`)}>
                          {u.enabled ? <><i className="bi bi-pause-circle" /> Suspend</> : <><i className="bi bi-play-circle" /> Activate</>}
                        </button>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        </div>
      )}

      {detail && (
        <Modal title="Account details" onClose={closeDetail}>
          <div className="d-flex align-items-center gap-3 mb-3">
            <span className="avatar avatar-lg">{initials(detail.user.fullName)}</span>
            <div>
              <div className="h5 mb-0">{detail.user.fullName}</div>
              <div className="text-muted small">{detail.user.email}</div>
            </div>
          </div>
          <div className="row g-3 mb-3">
            <div className="col-4"><div className="mini-stat"><span>Orders</span><strong>{detail.orderCount}</strong></div></div>
            <div className="col-4"><div className="mini-stat"><span>Total spent</span><strong>{formatCurrency(detail.totalSpent)}</strong></div></div>
            <div className="col-4"><div className="mini-stat"><span>Role</span><strong>{detail.user.role}</strong></div></div>
          </div>
          <dl className="info-list">
            <div><dt>Phone</dt><dd>{detail.user.phone || '-'}</dd></div>
            <div><dt>Address</dt><dd>{detail.user.address || '-'}</dd></div>
            <div><dt>Status</dt><dd>{detail.user.enabled ? 'Active' : 'Suspended'}</dd></div>
            <div><dt>Member since</dt><dd>{formatDate(detail.user.createdAt)}</dd></div>
          </dl>
          <h3 className="h6 mt-3">Recent orders</h3>
          {detail.recentOrders.length === 0 ? <p className="text-muted small">No orders yet.</p> : (
            <ul className="list-group">
              {detail.recentOrders.map((o) => (
                <li key={o.id} className="list-group-item d-flex flex-wrap justify-content-between align-items-center gap-2">
                  <Link to={`/orders/${o.id}`} className="tracking-link">{o.trackingNumber}</Link>
                  <StatusBadge status={o.status} />
                  <span className="fw-semibold">{formatCurrency(o.totalAmount)}</span>
                </li>
              ))}
            </ul>
          )}
        </Modal>
      )}
    </div>
  );
}
