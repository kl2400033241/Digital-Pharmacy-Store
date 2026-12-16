import { Navigate, Route, Routes, useLocation } from 'react-router-dom';
import AppNavbar from './components/AppNavbar';
import ProtectedRoute from './components/ProtectedRoute';
import { PageLoader } from './components/Feedback';
import { useAuth } from './context/AuthContext';
import AuthPage from './pages/AuthPage';
import CatalogPage from './pages/CatalogPage';
import CartPage from './pages/CartPage';
import PaymentPage from './pages/PaymentPage';
import OrdersPage from './pages/OrdersPage';
import OrderDetailPage from './pages/OrderDetailPage';
import AdminPage from './pages/AdminPage';
import NotFoundPage from './pages/NotFoundPage';
import AssistantWidget from './components/assistant/AssistantWidget';

function HomeRedirect() {
  const { user, loading } = useAuth();
  if (loading) return <PageLoader />;
  if (!user) return <Navigate to="/login" replace />;
  return <Navigate to={user.role === 'ADMIN' ? '/admin' : '/catalog'} replace />;
}

const AUTH_ROUTES = ['/login', '/register'];

export default function App() {
  // Sign-in and registration are a focused, chrome-free screen.
  const isAuthRoute = AUTH_ROUTES.includes(useLocation().pathname);
  const { user } = useAuth();
  return (
    <div className="app-shell">
      {!isAuthRoute && <AppNavbar />}
      <main className="app-main">
        <Routes>
          <Route path="/" element={<HomeRedirect />} />
          <Route path="/login" element={<AuthPage mode="login" />} />
          <Route path="/register" element={<AuthPage mode="register" />} />
          <Route path="/catalog" element={<ProtectedRoute role="USER"><CatalogPage /></ProtectedRoute>} />
          <Route path="/cart" element={<ProtectedRoute role="USER"><CartPage /></ProtectedRoute>} />
          <Route path="/payment" element={<ProtectedRoute role="USER"><PaymentPage /></ProtectedRoute>} />
          <Route path="/orders" element={<ProtectedRoute><OrdersPage /></ProtectedRoute>} />
          <Route path="/orders/:id" element={<ProtectedRoute><OrderDetailPage /></ProtectedRoute>} />
          <Route path="/admin" element={<ProtectedRoute role="ADMIN"><AdminPage /></ProtectedRoute>} />
          <Route path="*" element={<NotFoundPage />} />
        </Routes>
      </main>
      {!isAuthRoute && (
        <footer className="app-footer">
          <div className="container-xl d-flex flex-wrap justify-content-between gap-2">
            <span><i className="bi bi-capsule" /> Zing Zing Pharmacy · Digital Medical &amp; Pharmacy</span>
            <span>Medicines are dispensed by licensed pharmacists. Consult your doctor before use.</span>
          </div>
        </footer>
      )}
      {user && !isAuthRoute && <AssistantWidget key={user.id} />}
    </div>
  );
}
