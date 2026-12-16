import { useCallback, useEffect, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { api } from '../api/client';
import { formatCurrency } from '../utils/format';
import MedicinesTab from './admin/MedicinesTab';
import OrdersTab from './admin/OrdersTab';
import UsersTab from './admin/UsersTab';
import ObservabilityTab from './admin/ObservabilityTab';

const TABS = [
  { id: 'medicines', label: 'Medicines & Stock', icon: 'bi-capsule' },
  { id: 'orders', label: 'Orders & Tracking', icon: 'bi-truck' },
  { id: 'users', label: 'Users', icon: 'bi-people' },
  { id: 'observability', label: 'Observability & LLM Insights', icon: 'bi-activity' },
];

export default function AdminPage() {
  const [params, setParams] = useSearchParams();
  const tab = TABS.some((t) => t.id === params.get('tab')) ? params.get('tab') : 'medicines';
  const [stats, setStats] = useState(null);

  const loadStats = useCallback(() => { api.dashboard().then(setStats).catch(() => {}); }, []);
  useEffect(() => { loadStats(); }, [loadStats]);

  const cards = stats ? [
    { label: 'Total orders', value: stats.totalOrders, icon: 'bi-receipt', tone: 'info' },
    { label: 'In progress', value: stats.activeOrders, icon: 'bi-truck', tone: 'accent' },
    { label: 'Revenue', value: formatCurrency(stats.revenue), icon: 'bi-currency-rupee', tone: 'success' },
    { label: 'Low / out of stock', value: `${stats.lowStockMedicines} of ${stats.medicines}`, icon: 'bi-exclamation-triangle', tone: 'warning' },
    { label: 'Registered users', value: stats.users, icon: 'bi-people', tone: 'primary' },
  ] : [];

  return (
    <div className="container-xl py-4">
      <header className="page-header">
        <div>
          <h1 className="page-title">Admin Console</h1>
          <p className="page-subtitle">Manage the Zing Zing Pharmacy catalog, fulfilment and customer accounts.</p>
        </div>
      </header>

      <div className="stat-grid mb-4">
        {stats === null
          ? Array.from({ length: 5 }).map((_, i) => <div key={i} className="stat-card card skeleton" />)
          : cards.map((c) => (
            <div key={c.label} className="stat-card card">
              <div className="card-body">
                <span className={`stat-icon tone-${c.tone}`}><i className={`bi ${c.icon}`} /></span>
                <div>
                  <div className="stat-value">{c.value}</div>
                  <div className="stat-label">{c.label}</div>
                </div>
              </div>
            </div>
          ))}
      </div>

      <div className="admin-tabs" role="tablist">
        {TABS.map((t) => (
          <button key={t.id} type="button" role="tab" aria-selected={tab === t.id} className={tab === t.id ? 'active' : ''}
            onClick={() => setParams({ tab: t.id }, { replace: true })}>
            <i className={`bi ${t.icon}`} /> <span>{t.label}</span>
          </button>
        ))}
      </div>

      <div className="admin-panel" role="tabpanel">
        {tab === 'medicines' && <MedicinesTab onChanged={loadStats} />}
        {tab === 'orders' && <OrdersTab onChanged={loadStats} />}
        {tab === 'users' && <UsersTab onChanged={loadStats} />}
        {tab === 'observability' && <ObservabilityTab />}
      </div>
    </div>
  );
}
