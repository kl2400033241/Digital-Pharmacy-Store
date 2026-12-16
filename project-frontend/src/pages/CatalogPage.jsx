import { useEffect, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { api } from '../api/client';
import { useCart } from '../context/CartContext';
import { AlertMessage, EmptyState } from '../components/Feedback';
import { StockBadge } from '../components/StatusBadge';
import CartPanel from '../components/CartPanel';
import PrescriptionUpload from '../components/PrescriptionUpload';
import { formatCurrency } from '../utils/format';

function useDebounced(value, delay = 300) {
  const [debounced, setDebounced] = useState(value);
  useEffect(() => {
    const t = setTimeout(() => setDebounced(value), delay);
    return () => clearTimeout(t);
  }, [value, delay]);
  return debounced;
}

export default function CatalogPage() {
  const [medicines, setMedicines] = useState([]);
  const [categories, setCategories] = useState([]);
  const [params] = useSearchParams();
  const [search, setSearch] = useState(() => params.get('search') || '');
  const [category, setCategory] = useState('all');
  const [inStockOnly, setInStockOnly] = useState(false);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [toast, setToast] = useState('');
  const debouncedSearch = useDebounced(search);
  const { syncWithCatalog } = useCart();

  useEffect(() => {
    api.categories().then(setCategories).catch(() => {});
  }, []);

  useEffect(() => {
    let cancelled = false;
    setLoading(true);
    api.medicines({ search: debouncedSearch, category: category === 'all' ? '' : category, inStock: inStockOnly || undefined })
      .then((data) => {
        if (cancelled) return;
        setMedicines(data);
        syncWithCatalog(data);
        setError('');
      })
      .catch((err) => !cancelled && setError(err.message))
      .finally(() => !cancelled && setLoading(false));
    return () => { cancelled = true; };
  }, [debouncedSearch, category, inStockOnly, syncWithCatalog]);

  useEffect(() => {
    if (!toast) return undefined;
    const t = setTimeout(() => setToast(''), 2200);
    return () => clearTimeout(t);
  }, [toast]);

  return (
    <div className="container-xl py-4">
      <header className="page-header">
        <div>
          <h1 className="page-title">Medicine Catalog</h1>
          <p className="page-subtitle">Genuine medicines and health essentials, dispatched by licensed pharmacists.</p>
        </div>
        <PrescriptionUpload className="btn btn-brand" onError={setError} />
      </header>

      <div className="row g-4">
        <div className="col-lg-8 col-xl-9">
          <div className="filter-bar card">
            <div className="card-body">
              <div className="row g-2 align-items-center">
                <div className="col-md-6">
                  <div className="input-group input-icon">
                    <span className="input-group-text"><i className="bi bi-search" /></span>
                    <input type="search" className="form-control" placeholder="Search by medicine, salt or brand…"
                      aria-label="Search medicines" value={search} onChange={(e) => setSearch(e.target.value)} />
                  </div>
                </div>
                <div className="col-7 col-md-4">
                  <select className="form-select" aria-label="Filter by category" value={category} onChange={(e) => setCategory(e.target.value)}>
                    <option value="all">All categories</option>
                    {categories.map((c) => <option key={c} value={c}>{c}</option>)}
                  </select>
                </div>
                <div className="col-5 col-md-2">
                  <div className="form-check form-switch mb-0">
                    <input className="form-check-input" type="checkbox" role="switch" id="in-stock" checked={inStockOnly} onChange={(e) => setInStockOnly(e.target.checked)} />
                    <label className="form-check-label small" htmlFor="in-stock">In stock</label>
                  </div>
                </div>
              </div>
              <div className="category-chips">
                {['all', ...categories].map((c) => (
                  <button key={c} type="button" className={`chip${category === c ? ' active' : ''}`} onClick={() => setCategory(c)}>
                    {c === 'all' ? 'All' : c}
                  </button>
                ))}
              </div>
            </div>
          </div>

          <AlertMessage onClose={() => setError('')}>{error}</AlertMessage>

          {loading && medicines.length === 0 ? (
            <div className="row g-3">
              {Array.from({ length: 6 }).map((_, i) => (
                <div className="col-sm-6 col-xl-4" key={i}><div className="medicine-card card skeleton" /></div>
              ))}
            </div>
          ) : medicines.length === 0 ? (
            <EmptyState icon="bi-search" title="No medicines match your search">Try another name, salt or category.</EmptyState>
          ) : (
            <>
              <p className="result-count">{medicines.length} product{medicines.length === 1 ? '' : 's'}</p>
              <div className={`row g-3 ${loading ? 'is-refreshing' : ''}`}>
                {medicines.map((m) => (
                  <div className="col-sm-6 col-xl-4" key={m.id}>
                    <MedicineCard medicine={m} onAdded={(name) => setToast(`${name} added to cart`)} />
                  </div>
                ))}
              </div>
            </>
          )}
        </div>

        <div className="col-lg-4 col-xl-3">
          <CartPanel />
        </div>
      </div>

      {toast && (
        <div className="app-toast" role="status"><i className="bi bi-bag-check" /> {toast}</div>
      )}
    </div>
  );
}

function MedicineCard({ medicine, onAdded }) {
  const { items, add, setQuantity } = useCart();
  const inCart = items.find((i) => i.medicine.id === medicine.id);
  const outOfStock = medicine.stockQuantity <= 0;
  const atLimit = inCart && inCart.quantity >= Math.min(50, medicine.stockQuantity);

  return (
    <article className={`medicine-card card h-100${outOfStock ? ' is-out' : ''}`}>
      <div className="card-body d-flex flex-column">
        <div className="d-flex justify-content-between align-items-start gap-2 mb-2">
          <span className="category-tag">{medicine.category}</span>
          {medicine.prescriptionRequired && <span className="rx-tag" title="Prescription required at delivery">Rx</span>}
        </div>
        <h2 className="medicine-name">{medicine.name} {medicine.strength && <span className="strength">{medicine.strength}</span>}</h2>
        <p className="medicine-meta">{[medicine.genericName, medicine.dosageForm].filter(Boolean).join(' · ')}</p>
        {medicine.manufacturer && <p className="medicine-maker"><i className="bi bi-building" /> {medicine.manufacturer}</p>}
        <p className="medicine-desc">{medicine.description}</p>
        <div className="mt-auto">
          <div className="d-flex justify-content-between align-items-center mb-3">
            <span className="price">{formatCurrency(medicine.price)}</span>
            <StockBadge medicine={medicine} />
          </div>
          {inCart ? (
            <div className="qty-control w-100">
              <button type="button" aria-label="Decrease quantity" onClick={() => setQuantity(medicine.id, inCart.quantity - 1)}><i className="bi bi-dash-lg" /></button>
              <span aria-live="polite">{inCart.quantity} in cart</span>
              <button type="button" aria-label="Increase quantity" disabled={atLimit} onClick={() => add(medicine)}><i className="bi bi-plus-lg" /></button>
            </div>
          ) : (
            <button type="button" className="btn btn-brand w-100" disabled={outOfStock}
              onClick={() => { add(medicine); onAdded(medicine.name); }}>
              <i className={`bi ${outOfStock ? 'bi-slash-circle' : 'bi-bag-plus'} me-1`} /> {outOfStock ? 'Unavailable' : 'Add to cart'}
            </button>
          )}
        </div>
      </div>
    </article>
  );
}
