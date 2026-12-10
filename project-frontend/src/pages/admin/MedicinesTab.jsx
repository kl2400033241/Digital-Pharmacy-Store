import { useCallback, useEffect, useState } from 'react';
import { api } from '../../api/client';
import { AlertMessage, EmptyState, PageLoader } from '../../components/Feedback';
import { StockBadge } from '../../components/StatusBadge';
import { formatCurrency } from '../../utils/format';
import Modal from './Modal';

const EMPTY = {
  name: '', genericName: '', manufacturer: '', category: '', dosageForm: '', strength: '', description: '',
  price: '', stockQuantity: '', reorderLevel: 10, prescriptionRequired: false, active: true,
};

export default function MedicinesTab({ onChanged }) {
  const [medicines, setMedicines] = useState(null);
  const [search, setSearch] = useState('');
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [editing, setEditing] = useState(null);

  useEffect(() => {
    api.medicines({ includeInactive: true }).then(setMedicines).catch((err) => setError(err.message));
  }, []);

  const replace = (updated) => {
    setMedicines((list) => {
      const exists = list.some((m) => m.id === updated.id);
      return exists
        ? list.map((m) => (m.id === updated.id ? updated : m))
        : [...list, updated].sort((a, b) => a.name.localeCompare(b.name));
    });
    onChanged?.();
  };

  const toggleActive = (m) => {
    setError('');
    api.updateMedicine(m.id, { ...m, active: !m.active })
      .then((u) => { replace(u); setNotice(`${u.name} is now ${u.active ? 'visible in' : 'hidden from'} the catalog.`); })
      .catch((err) => setError(err.message));
  };

  const closeEditor = useCallback(() => setEditing(null), []);

  const q = search.trim().toLowerCase();
  const visible = (medicines || []).filter((m) => !q
    || [m.name, m.genericName, m.category, m.manufacturer].some((v) => v?.toLowerCase().includes(q)));
  const categories = [...new Set((medicines || []).map((m) => m.category))].sort();

  return (
    <div>
      <div className="d-flex flex-wrap gap-2 justify-content-between align-items-center mb-3">
        <div className="input-group input-icon admin-search">
          <span className="input-group-text"><i className="bi bi-search" /></span>
          <input type="search" className="form-control" placeholder="Search medicines…" value={search}
            onChange={(e) => setSearch(e.target.value)} aria-label="Search medicines" />
        </div>
        <button type="button" className="btn btn-brand" onClick={() => setEditing(EMPTY)}>
          <i className="bi bi-plus-lg me-1" /> Add medicine
        </button>
      </div>
      <AlertMessage onClose={() => setError('')}>{error}</AlertMessage>
      {notice && <AlertMessage type="success" onClose={() => setNotice('')}>{notice}</AlertMessage>}

      {medicines === null ? <PageLoader /> : visible.length === 0 ? <EmptyState icon="bi-capsule" title="No medicines found" /> : (
        <div className="card table-card">
          <div className="table-responsive">
            <table className="table table-hover align-middle mb-0 admin-table">
              <thead>
                <tr>
                  <th>Medicine</th><th>Category</th><th className="text-end">Price</th><th>Stock</th>
                  <th style={{ minWidth: 230 }}>Adjust stock</th><th className="text-end">Actions</th>
                </tr>
              </thead>
              <tbody>
                {visible.map((m) => (
                  <tr key={m.id} className={m.active ? '' : 'row-muted'}>
                    <td>
                      <div className="fw-semibold">{m.name} <span className="text-muted fw-normal small">{m.strength}</span></div>
                      <div className="small text-muted">
                        {m.genericName}
                        {m.prescriptionRequired && <span className="rx-tag ms-2">Rx</span>}
                        {!m.active && <span className="badge text-bg-secondary ms-2">Hidden</span>}
                      </div>
                    </td>
                    <td><span className="category-tag">{m.category}</span></td>
                    <td className="text-end fw-medium">{formatCurrency(m.price)}</td>
                    <td><div className="fw-bold">{m.stockQuantity}</div><StockBadge medicine={m} /></td>
                    <td>
                      <StockAdjuster medicine={m} onError={setError}
                        onSaved={(u) => { replace(u); setNotice(`Stock for ${u.name} is now ${u.stockQuantity}.`); }} />
                    </td>
                    <td className="text-end text-nowrap">
                      <button type="button" className="btn btn-sm btn-outline-brand me-1" onClick={() => setEditing(m)}
                        title="Edit" aria-label={`Edit ${m.name}`}><i className="bi bi-pencil" /></button>
                      <button type="button" className={`btn btn-sm ${m.active ? 'btn-outline-secondary' : 'btn-outline-success'}`}
                        title={m.active ? 'Hide from catalog' : 'Show in catalog'} aria-label={m.active ? `Hide ${m.name}` : `Show ${m.name}`}
                        onClick={() => toggleActive(m)}>
                        <i className={`bi ${m.active ? 'bi-eye-slash' : 'bi-eye'}`} />
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}

      {editing && (
        <MedicineForm initial={editing} categories={categories} onClose={closeEditor}
          onSaved={(saved) => { replace(saved); setEditing(null); setNotice(`${saved.name} saved.`); }} />
      )}
    </div>
  );
}

function StockAdjuster({ medicine, onSaved, onError }) {
  const [qty, setQty] = useState('');
  const [busy, setBusy] = useState(false);
  const n = Number(qty);
  const valid = qty !== '' && Number.isInteger(n) && n >= 0;

  const apply = async (mode) => {
    if (mode === 'REMOVE' && n > medicine.stockQuantity) {
      onError(`Cannot remove ${n} units of ${medicine.name}: only ${medicine.stockQuantity} in stock.`);
      return;
    }
    setBusy(true);
    try {
      onSaved(await api.updateStock(medicine.id, n, mode));
      setQty('');
    } catch (err) {
      onError(err.message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="input-group input-group-sm stock-adjuster">
      <input type="number" min="0" step="1" className="form-control" placeholder="Qty" value={qty}
        onChange={(e) => setQty(e.target.value)} aria-label={`Stock quantity for ${medicine.name}`} />
      <button type="button" className="btn btn-outline-success" disabled={!valid || n === 0 || busy}
        onClick={() => apply('ADD')} title="Add to stock" aria-label="Add to stock"><i className="bi bi-plus" /></button>
      <button type="button" className="btn btn-outline-danger" disabled={!valid || n === 0 || busy}
        onClick={() => apply('REMOVE')} title="Remove from stock" aria-label="Remove from stock"><i className="bi bi-dash" /></button>
      <button type="button" className="btn btn-outline-brand" disabled={!valid || busy} onClick={() => apply('SET')}>Set</button>
    </div>
  );
}

function MedicineForm({ initial, categories, onClose, onSaved }) {
  const [form, setForm] = useState({ ...EMPTY, ...initial });
  const [errors, setErrors] = useState({});
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const isNew = !initial.id;

  const set = (field) => (e) => setForm((f) => ({ ...f, [field]: e.target.type === 'checkbox' ? e.target.checked : e.target.value }));
  const input = (field, props = {}) => (
    <>
      <input id={`med-${field}`} className={`form-control${errors[field] ? ' is-invalid' : ''}`}
        value={form[field] ?? ''} onChange={set(field)} {...props} />
      <div className="invalid-feedback">{errors[field]}</div>
    </>
  );

  const submit = async (e) => {
    e.preventDefault();
    const local = {};
    if (!form.name.trim()) local.name = 'Name is required';
    if (!form.category.trim()) local.category = 'Category is required';
    if (!(Number(form.price) > 0)) local.price = 'Price must be greater than zero';
    const stock = Number(form.stockQuantity);
    if (form.stockQuantity === '' || !Number.isInteger(stock) || stock < 0) local.stockQuantity = 'Stock must be a whole number of 0 or more';
    setErrors(local);
    if (Object.keys(local).length) return;
    setBusy(true);
    setError('');
    const payload = {
      ...form, price: Number(form.price), stockQuantity: stock, reorderLevel: Number(form.reorderLevel || 0),
    };
    try {
      onSaved(isNew ? await api.createMedicine(payload) : await api.updateMedicine(initial.id, payload));
    } catch (err) {
      setError(err.message);
      setErrors(err.fieldErrors || {});
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal title={isNew ? 'Add medicine' : `Edit ${initial.name}`} onClose={onClose}
      footer={(
        <>
          <button type="button" className="btn btn-light" onClick={onClose}>Cancel</button>
          <button type="submit" form="medicine-form" className="btn btn-brand" disabled={busy}>
            {busy && <span className="spinner-border spinner-border-sm me-2" />}{isNew ? 'Create medicine' : 'Save changes'}
          </button>
        </>
      )}>
      <AlertMessage onClose={() => setError('')}>{error}</AlertMessage>
      <form id="medicine-form" onSubmit={submit} noValidate>
        <div className="row g-3">
          <div className="col-md-6"><label className="form-label" htmlFor="med-name">Name *</label>{input('name', { maxLength: 140 })}</div>
          <div className="col-md-6"><label className="form-label" htmlFor="med-genericName">Generic / salt</label>{input('genericName', { maxLength: 140 })}</div>
          <div className="col-md-6">
            <label className="form-label" htmlFor="med-category">Category *</label>
            {input('category', { list: 'category-options', maxLength: 60 })}
            <datalist id="category-options">{categories.map((c) => <option key={c} value={c} />)}</datalist>
          </div>
          <div className="col-md-6"><label className="form-label" htmlFor="med-manufacturer">Manufacturer</label>{input('manufacturer', { maxLength: 140 })}</div>
          <div className="col-md-4"><label className="form-label" htmlFor="med-dosageForm">Dosage form</label>{input('dosageForm', { placeholder: 'Tablet, Syrup…', maxLength: 60 })}</div>
          <div className="col-md-4"><label className="form-label" htmlFor="med-strength">Strength</label>{input('strength', { placeholder: '500 mg', maxLength: 60 })}</div>
          <div className="col-md-4"><label className="form-label" htmlFor="med-price">Price (₹) *</label>{input('price', { type: 'number', min: '0.01', step: '0.01' })}</div>
          <div className="col-md-4"><label className="form-label" htmlFor="med-stockQuantity">Stock quantity *</label>{input('stockQuantity', { type: 'number', min: '0', step: '1' })}</div>
          <div className="col-md-4"><label className="form-label" htmlFor="med-reorderLevel">Low-stock alert at</label>{input('reorderLevel', { type: 'number', min: '0', step: '1' })}</div>
          <div className="col-md-4 d-flex flex-column justify-content-end gap-1">
            <div className="form-check form-switch">
              <input className="form-check-input" type="checkbox" id="med-rx" checked={form.prescriptionRequired} onChange={set('prescriptionRequired')} />
              <label className="form-check-label" htmlFor="med-rx">Prescription required</label>
            </div>
            <div className="form-check form-switch">
              <input className="form-check-input" type="checkbox" id="med-active" checked={form.active} onChange={set('active')} />
              <label className="form-check-label" htmlFor="med-active">Visible in catalog</label>
            </div>
          </div>
          <div className="col-12">
            <label className="form-label" htmlFor="med-description">Description</label>
            <textarea id="med-description" className="form-control" rows={3} maxLength={1000}
              value={form.description ?? ''} onChange={set('description')} />
          </div>
        </div>
      </form>
    </Modal>
  );
}
