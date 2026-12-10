import { createContext, useCallback, useContext, useEffect, useMemo, useState } from 'react';
import { useAuth } from './AuthContext';
import { DELIVERY_FEE, FREE_DELIVERY_THRESHOLD } from '../utils/format';

const CartContext = createContext(null);
const MAX_PER_ITEM = 50;

/**
 * Cart lines keep a snapshot of the medicine (name, price, stock) so the cart and
 * payment pages render without refetching. The server re-validates everything
 * when the order is placed.
 */
export function CartProvider({ children }) {
  const { user } = useAuth();
  const storageKey = user ? `zzp.cart.${user.id}` : null;
  const [items, setItems] = useState([]);

  useEffect(() => {
    if (!storageKey) {
      setItems([]);
      return;
    }
    try {
      setItems(JSON.parse(localStorage.getItem(storageKey)) || []);
    } catch {
      setItems([]);
    }
  }, [storageKey]);

  useEffect(() => {
    if (storageKey) localStorage.setItem(storageKey, JSON.stringify(items));
  }, [items, storageKey]);

  const limitFor = (medicine) => Math.min(MAX_PER_ITEM, medicine.stockQuantity);

  const add = useCallback((medicine, qty = 1) => {
    setItems((current) => {
      const existing = current.find((i) => i.medicine.id === medicine.id);
      if (existing) {
        const quantity = Math.min(existing.quantity + qty, limitFor(medicine));
        return current.map((i) => (i.medicine.id === medicine.id ? { medicine, quantity } : i));
      }
      return [...current, { medicine, quantity: Math.min(qty, limitFor(medicine)) }];
    });
  }, []);

  const setQuantity = useCallback((medicineId, quantity) => {
    setItems((current) =>
      current
        .map((i) => (i.medicine.id === medicineId
          ? { ...i, quantity: Math.max(0, Math.min(quantity, limitFor(i.medicine))) }
          : i))
        .filter((i) => i.quantity > 0),
    );
  }, []);

  const remove = useCallback((medicineId) => setItems((c) => c.filter((i) => i.medicine.id !== medicineId)), []);
  const clear = useCallback(() => setItems([]), []);

  /** Refresh stored snapshots with fresh catalog data, trimming quantities that exceed stock. */
  const syncWithCatalog = useCallback((medicines) => {
    const byId = new Map(medicines.map((m) => [m.id, m]));
    setItems((current) => {
      let changed = false;
      const next = current
        .map((i) => {
          const fresh = byId.get(i.medicine.id);
          if (!fresh) return i;
          const quantity = Math.min(i.quantity, limitFor(fresh));
          if (quantity !== i.quantity || fresh !== i.medicine) changed = true;
          return { medicine: fresh, quantity };
        })
        .filter((i) => i.quantity > 0);
      return changed || next.length !== current.length ? next : current;
    });
  }, []);

  const totals = useMemo(() => {
    const subtotal = items.reduce((sum, i) => sum + Number(i.medicine.price) * i.quantity, 0);
    const deliveryFee = subtotal === 0 || subtotal >= FREE_DELIVERY_THRESHOLD ? 0 : DELIVERY_FEE;
    const count = items.reduce((sum, i) => sum + i.quantity, 0);
    return { subtotal, deliveryFee, total: subtotal + deliveryFee, count };
  }, [items]);

  const value = useMemo(
    () => ({ items, add, setQuantity, remove, clear, syncWithCatalog, totals, maxPerItem: MAX_PER_ITEM }),
    [items, add, setQuantity, remove, clear, syncWithCatalog, totals],
  );
  return <CartContext.Provider value={value}>{children}</CartContext.Provider>;
}

export const useCart = () => useContext(CartContext);
