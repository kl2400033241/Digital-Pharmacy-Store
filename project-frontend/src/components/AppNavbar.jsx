import { Link, NavLink, useNavigate } from 'react-router-dom';
import { useState } from 'react';
import { useAuth } from '../context/AuthContext';
import { useCart } from '../context/CartContext';
import { initials } from '../utils/format';

export default function AppNavbar() {
  const { user, isAdmin, logout } = useAuth();
  const { totals } = useCart();
  const navigate = useNavigate();
  const [open, setOpen] = useState(false);
  const close = () => setOpen(false);

  const handleLogout = () => {
    logout();
    close();
    navigate('/login');
  };

  const linkClass = ({ isActive }) => `nav-link app-nav-link${isActive ? ' active' : ''}`;

  return (
    <nav className="navbar navbar-expand-lg app-navbar sticky-top">
      <div className="container-xl">
        <Link className="navbar-brand brand" to={user ? (isAdmin ? '/admin' : '/catalog') : '/login'} onClick={close}>
          <span className="brand-mark"><i className="bi bi-capsule" aria-hidden="true" /></span>
          <span className="brand-text">
            <strong>Zing Zing Pharmacy</strong>
            <small>Digital Medical &amp; Pharmacy</small>
          </span>
        </Link>

        {user && (
          <>
            <button className="navbar-toggler" type="button" aria-label="Toggle navigation" aria-expanded={open}
              onClick={() => setOpen((o) => !o)}>
              <i className={`bi ${open ? 'bi-x-lg' : 'bi-list'}`} />
            </button>
            <div className={`collapse navbar-collapse ${open ? 'show' : ''}`}>
              <ul className="navbar-nav me-auto ms-lg-4 gap-lg-1">
                {isAdmin ? (
                  <li className="nav-item"><NavLink className={linkClass} to="/admin" onClick={close}><i className="bi bi-speedometer2" /> Admin Console</NavLink></li>
                ) : (
                  <li className="nav-item"><NavLink className={linkClass} to="/catalog" onClick={close}><i className="bi bi-grid" /> Medicines</NavLink></li>
                )}
                <li className="nav-item"><NavLink className={linkClass} to="/orders" end={false} onClick={close}><i className="bi bi-truck" /> {isAdmin ? 'Track Orders' : 'My Orders'}</NavLink></li>
              </ul>
              <div className="d-flex align-items-lg-center flex-column flex-lg-row gap-2 py-2 py-lg-0">
                {!isAdmin && (
                  <Link to="/payment" className="btn btn-cart position-relative" onClick={close} aria-label={`Cart with ${totals.count} items`}>
                    <i className="bi bi-bag" /> Cart
                    {totals.count > 0 && <span className="cart-count">{totals.count}</span>}
                  </Link>
                )}
                <div className="user-chip" title={user.email}>
                  <span className="avatar">{initials(user.fullName)}</span>
                  <span className="d-flex flex-column lh-sm">
                    <span className="fw-semibold small">{user.fullName}</span>
                    <span className="role-tag">{user.role}</span>
                  </span>
                </div>
                <button className="btn btn-outline-brand btn-sm" onClick={handleLogout}><i className="bi bi-box-arrow-right" /> Sign out</button>
              </div>
            </div>
          </>
        )}
      </div>
    </nav>
  );
}
