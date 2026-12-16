const API_BASE_URL = (import.meta.env.VITE_API_BASE_URL || 'http://localhost:8080').replace(/\/+$/, '');
const TOKEN_KEY = 'zzp.token';

export class ApiError extends Error {
  constructor(message, status, fieldErrors) {
    super(message);
    this.status = status;
    this.fieldErrors = fieldErrors || {};
  }
}

export const tokenStore = {
  get: () => localStorage.getItem(TOKEN_KEY),
  set: (token) => localStorage.setItem(TOKEN_KEY, token),
  clear: () => localStorage.removeItem(TOKEN_KEY),
};

let unauthorizedHandler = null;
export function onUnauthorized(handler) {
  unauthorizedHandler = handler;
}

async function request(path, { method = 'GET', body, params } = {}) {
  const url = new URL(API_BASE_URL + path);
  if (params) {
    Object.entries(params).forEach(([k, v]) => {
      if (v !== undefined && v !== null && v !== '') url.searchParams.set(k, v);
    });
  }
  const headers = { Accept: 'application/json' };
  const token = tokenStore.get();
  if (token) headers.Authorization = `Bearer ${token}`;
  if (body !== undefined) headers['Content-Type'] = 'application/json';

  let response;
  try {
    response = await fetch(url, { method, headers, body: body !== undefined ? JSON.stringify(body) : undefined });
  } catch {
    throw new ApiError('Cannot reach the Zing Zing Pharmacy server. Check your connection and try again.', 0);
  }

  const text = await response.text();
  const data = text ? safeJson(text) : null;
  if (!response.ok) {
    if (response.status === 401 && token && unauthorizedHandler) unauthorizedHandler();
    throw new ApiError(data?.message || `Request failed (${response.status})`, response.status, data?.fieldErrors);
  }
  return data;
}

function safeJson(text) {
  try {
    return JSON.parse(text);
  } catch {
    return null;
  }
}

export const api = {
  login: (email, password) => request('/api/auth/login', { method: 'POST', body: { email, password } }),
  register: (payload) => request('/api/auth/register', { method: 'POST', body: payload }),
  me: () => request('/api/auth/me'),

  medicines: (params) => request('/api/medicines', { params }),
  categories: () => request('/api/medicines/categories'),
  createMedicine: (payload) => request('/api/medicines', { method: 'POST', body: payload }),
  updateMedicine: (id, payload) => request(`/api/medicines/${id}`, { method: 'PUT', body: payload }),
  updateStock: (id, quantity, mode) => request(`/api/medicines/${id}/stock`, { method: 'PATCH', body: { quantity, mode } }),

  placeOrder: (payload) => request('/api/orders', { method: 'POST', body: payload }),
  orders: () => request('/api/orders'),
  order: (id) => request(`/api/orders/${id}`),
  track: (trackingNumber) => request(`/api/orders/track/${encodeURIComponent(trackingNumber.trim())}`),
  updateOrderStatus: (id, payload) => request(`/api/orders/${id}/status`, { method: 'PATCH', body: payload }),

  dashboard: () => request('/api/admin/dashboard'),
  users: () => request('/api/admin/users'),
  user: (id) => request(`/api/admin/users/${id}`),
  updateUser: (id, payload) => request(`/api/admin/users/${id}`, { method: 'PATCH', body: payload }),

  inventoryReport: () => request('/api/admin/analytics/inventory'),
  salesReport: () => request('/api/admin/analytics/sales'),
  reconciliationReport: () => request('/api/admin/analytics/reconciliation'),
  observability: (params) => request('/api/admin/observability', { params }),
  llmCalls: (params) => request('/api/admin/observability/calls', { params }),
  alerts: (all = false) => request('/api/admin/alerts', { params: { all } }),
  acknowledgeAlert: (id) => request(`/api/admin/alerts/${encodeURIComponent(id)}/acknowledge`, { method: 'POST' }),

  assistantStatus: () => request('/api/assistant/status'),
  assistantSettings: (payload) => request('/api/assistant/settings', { method: 'PUT', body: payload }),
  assistantChat: (message) => request('/api/assistant/chat', { method: 'POST', body: { message } }),
  assistantClearHistory: () => request('/api/assistant/history', { method: 'DELETE' }),
  assistantConfirmOrder: (previewId, payload) =>
    request(`/api/assistant/orders/${encodeURIComponent(previewId)}/confirm`, { method: 'POST', body: payload }),
  assistantCancelOrder: (previewId) =>
    request(`/api/assistant/orders/${encodeURIComponent(previewId)}`, { method: 'DELETE' }),
  assistantFeedback: (callId, rating, comment) =>
    request('/api/assistant/feedback', { method: 'POST', body: { callId, rating, comment } }),

  scanPrescription: (file, onProgress) => uploadPrescription(file, onProgress),
};

/**
 * Prescription scan upload (multipart field "file"). Uses XHR rather than fetch so the
 * UI can show upload progress; onProgress receives 0-100.
 */
function uploadPrescription(file, onProgress) {
  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    xhr.open('POST', `${API_BASE_URL}/api/prescriptions/scan`);
    xhr.setRequestHeader('Accept', 'application/json');
    const token = tokenStore.get();
    if (token) xhr.setRequestHeader('Authorization', `Bearer ${token}`);
    xhr.timeout = 90000;
    xhr.upload.onprogress = (e) => {
      if (e.lengthComputable && onProgress) onProgress(Math.round((e.loaded / e.total) * 100));
    };
    xhr.upload.onload = () => onProgress && onProgress(100);
    xhr.onload = () => {
      const data = xhr.responseText ? safeJson(xhr.responseText) : null;
      if (xhr.status >= 200 && xhr.status < 300 && data) {
        resolve(data);
        return;
      }
      if (xhr.status === 401 && token && unauthorizedHandler) unauthorizedHandler();
      const fallback = xhr.status === 413 ? 'That image is larger than 8 MB. Please upload a smaller photo.'
        : xhr.status === 415 ? 'Please upload a JPG, PNG or WEBP photo of the prescription.'
          : `The prescription could not be scanned (${xhr.status || 'no response'}).`;
      reject(new ApiError(data?.message || fallback, xhr.status, data?.fieldErrors));
    };
    xhr.onerror = () => reject(new ApiError('Cannot reach the Zing Zing Pharmacy server. Check your connection and try again.', 0));
    xhr.ontimeout = () => reject(new ApiError('Scanning took too long. Please try again with a clearer, smaller photo.', 0));
    const form = new FormData();
    form.append('file', file, file.name || 'prescription');
    xhr.send(form);
  });
}
