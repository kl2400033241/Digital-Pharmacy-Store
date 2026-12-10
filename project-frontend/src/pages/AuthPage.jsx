import { useState } from 'react';
import { Navigate, useLocation, useNavigate } from 'react-router-dom';
import { useAuth } from '../context/AuthContext';
import { AlertMessage } from '../components/Feedback';

// Demo credentials come from build-time env (see .env.example); nothing is hardcoded here.
const DEMO = {
  USER: { email: import.meta.env.VITE_DEMO_USER_EMAIL || '', password: import.meta.env.VITE_DEMO_USER_PASSWORD || '' },
  ADMIN: { email: import.meta.env.VITE_DEMO_ADMIN_EMAIL || '', password: import.meta.env.VITE_DEMO_ADMIN_PASSWORD || '' },
};

const emptyRegister = { fullName: '', email: '', phone: '', address: '', password: '', confirm: '' };

export default function AuthPage({ mode: initialMode = 'login' }) {
  const { user, login, register } = useAuth();
  const navigate = useNavigate();
  const location = useLocation();
  const [mode, setMode] = useState(initialMode);
  const [loginForm, setLoginForm] = useState({ email: '', password: '' });
  const [registerForm, setRegisterForm] = useState(emptyRegister);
  const [showPassword, setShowPassword] = useState(false);
  const [error, setError] = useState('');
  const [info, setInfo] = useState('');
  const [fieldErrors, setFieldErrors] = useState({});
  const [submitting, setSubmitting] = useState(false);

  if (user) return <Navigate to={user.role === 'ADMIN' ? '/admin' : '/catalog'} replace />;

  const goHome = (u) => {
    const from = location.state?.from;
    navigate(from && from !== '/login' ? from : u.role === 'ADMIN' ? '/admin' : '/catalog', { replace: true });
  };

  const switchMode = (next) => {
    setMode(next);
    setError('');
    setInfo('');
    setFieldErrors({});
    navigate(next === 'login' ? '/login' : '/register', { replace: true });
  };

  const fillDemo = (role) => {
    const creds = DEMO[role];
    setMode('login');
    setError('');
    setFieldErrors({});
    setLoginForm({ email: creds.email, password: creds.password });
    setInfo(creds.password ? `${role === 'ADMIN' ? 'Admin' : 'Customer'} demo account filled in. Press Sign in.`
      : `Demo email filled in. Enter the ${role.toLowerCase()} password configured for this environment.`);
  };

  const handleLogin = async (e) => {
    e.preventDefault();
    setError('');
    setInfo('');
    setSubmitting(true);
    try {
      goHome(await login(loginForm.email.trim(), loginForm.password));
    } catch (err) {
      setError(err.message);
      setFieldErrors(err.fieldErrors);
    } finally {
      setSubmitting(false);
    }
  };

  const handleRegister = async (e) => {
    e.preventDefault();
    setError('');
    setFieldErrors({});
    if (registerForm.password !== registerForm.confirm) {
      setFieldErrors({ confirm: 'Passwords do not match' });
      return;
    }
    setSubmitting(true);
    try {
      const { confirm: _ignored, ...payload } = registerForm;
      goHome(await register({ ...payload, email: payload.email.trim() }));
    } catch (err) {
      setError(err.message);
      setFieldErrors(err.fieldErrors);
    } finally {
      setSubmitting(false);
    }
  };

  const bindRegister = (field) => ({
    value: registerForm[field],
    onChange: (e) => setRegisterForm((f) => ({ ...f, [field]: e.target.value })),
    className: `form-control${fieldErrors[field] ? ' is-invalid' : ''}`,
    id: `reg-${field}`,
  });

  return (
    <div className="auth-page">
      <section className="auth-card card">
        <div className="card-body">
          <header className="auth-brand">
            <span className="brand-mark brand-mark-lg"><i className="bi bi-capsule" aria-hidden="true" /></span>
            <h1 className="auth-brand-name">Zing Zing Pharmacy</h1>
            <p className="auth-brand-sub">Digital Medical &amp; Pharmacy</p>
          </header>

          <div className="auth-tabs" role="tablist">
            <button role="tab" aria-selected={mode === 'login'} className={mode === 'login' ? 'active' : ''} onClick={() => switchMode('login')}>Sign in</button>
            <button role="tab" aria-selected={mode === 'register'} className={mode === 'register' ? 'active' : ''} onClick={() => switchMode('register')}>Create account</button>
          </div>

          <AlertMessage onClose={() => setError('')}>{error}</AlertMessage>
          {info && <AlertMessage type="info" onClose={() => setInfo('')}>{info}</AlertMessage>}

          {mode === 'login' ? (
            <form onSubmit={handleLogin} noValidate>
              <div className="mb-3">
                <label className="form-label" htmlFor="login-email">Email address</label>
                <div className="input-group input-icon">
                  <span className="input-group-text"><i className="bi bi-envelope" /></span>
                  <input id="login-email" type="email" className="form-control" autoComplete="username" required
                    value={loginForm.email} onChange={(e) => setLoginForm((f) => ({ ...f, email: e.target.value }))} placeholder="you@example.com" />
                </div>
              </div>
              <div className="mb-4">
                <label className="form-label" htmlFor="login-password">Password</label>
                <div className="input-group input-icon">
                  <span className="input-group-text"><i className="bi bi-lock" /></span>
                  <input id="login-password" type={showPassword ? 'text' : 'password'} className="form-control" autoComplete="current-password" required
                    value={loginForm.password} onChange={(e) => setLoginForm((f) => ({ ...f, password: e.target.value }))} placeholder="Your password" />
                  <button type="button" className="btn btn-input-addon" onClick={() => setShowPassword((s) => !s)} aria-label={showPassword ? 'Hide password' : 'Show password'}>
                    <i className={`bi ${showPassword ? 'bi-eye-slash' : 'bi-eye'}`} />
                  </button>
                </div>
              </div>
              <button type="submit" className="btn btn-brand w-100 btn-lg" disabled={submitting || !loginForm.email || !loginForm.password}>
                {submitting ? <span className="spinner-border spinner-border-sm me-2" /> : <i className="bi bi-box-arrow-in-right me-2" />}
                Sign in
              </button>

              <div className="demo-divider"><span>Quick demo access</span></div>
              <div className="row g-2">
                <div className="col-6">
                  <button type="button" className="btn btn-demo btn-sm w-100" onClick={() => fillDemo('USER')} disabled={!DEMO.USER.email}>
                    <i className="bi bi-person-heart" /> Customer demo
                  </button>
                </div>
                <div className="col-6">
                  <button type="button" className="btn btn-demo btn-sm w-100" onClick={() => fillDemo('ADMIN')} disabled={!DEMO.ADMIN.email}>
                    <i className="bi bi-shield-lock" /> Admin demo
                  </button>
                </div>
              </div>
            </form>
          ) : (
            <form onSubmit={handleRegister} noValidate>
              <div className="row g-3">
                <div className="col-12">
                  <label className="form-label" htmlFor="reg-fullName">Full name</label>
                  <input {...bindRegister('fullName')} autoComplete="name" required />
                  <div className="invalid-feedback">{fieldErrors.fullName}</div>
                </div>
                <div className="col-12">
                  <label className="form-label" htmlFor="reg-email">Email</label>
                  <input {...bindRegister('email')} type="email" autoComplete="email" required />
                  <div className="invalid-feedback">{fieldErrors.email}</div>
                </div>
                <div className="col-12">
                  <label className="form-label" htmlFor="reg-phone">Phone <span className="text-muted">(optional)</span></label>
                  <input {...bindRegister('phone')} type="tel" autoComplete="tel" placeholder="+91 98765 43210" />
                  <div className="invalid-feedback">{fieldErrors.phone}</div>
                </div>
                <div className="col-12">
                  <label className="form-label" htmlFor="reg-address">Delivery address <span className="text-muted">(optional)</span></label>
                  <textarea {...bindRegister('address')} rows={2} autoComplete="street-address" />
                </div>
                <div className="col-12">
                  <label className="form-label" htmlFor="reg-password">Password</label>
                  <input {...bindRegister('password')} type="password" autoComplete="new-password" required />
                  <div className="invalid-feedback">{fieldErrors.password}</div>
                  <div className="form-text">At least 8 characters with letters and numbers.</div>
                </div>
                <div className="col-12">
                  <label className="form-label" htmlFor="reg-confirm">Confirm password</label>
                  <input {...bindRegister('confirm')} type="password" autoComplete="new-password" required />
                  <div className="invalid-feedback">{fieldErrors.confirm}</div>
                </div>
              </div>
              <button type="submit" className="btn btn-brand w-100 btn-lg mt-4" disabled={submitting}>
                {submitting ? <span className="spinner-border spinner-border-sm me-2" /> : <i className="bi bi-person-plus me-2" />}
                Create account
              </button>
            </form>
          )}
        </div>
      </section>
    </div>
  );
}
