const TOKEN_KEY = "procurement_jwt";

export function getToken() {
  return sessionStorage.getItem(TOKEN_KEY) || "";
}

export function setToken(token) {
  const clean = token.trim();
  if (clean) {
    sessionStorage.setItem(TOKEN_KEY, clean);
  } else {
    sessionStorage.removeItem(TOKEN_KEY);
  }
}

export function newIdempotencyKey() {
  if (globalThis.crypto?.randomUUID) {
    return globalThis.crypto.randomUUID();
  }
  if (globalThis.crypto?.getRandomValues) {
    const bytes = new Uint8Array(16);
    globalThis.crypto.getRandomValues(bytes);
    const hex = Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("");
    return `req-${hex}`;
  }
  return `req-${Date.now()}-${performance.now().toString(16).replace(".", "")}`;
}

async function request(path, options = {}) {
  const { timeoutMs = 30_000, ...fetchOptions } = options;
  const headers = new Headers(fetchOptions.headers || {});
  const token = getToken();
  if (token) {
    headers.set("Authorization", `Bearer ${token}`);
  }
  if (fetchOptions.body !== undefined && !headers.has("Content-Type")) {
    headers.set("Content-Type", "application/json");
  }

  const controller = new AbortController();
  const timer = timeoutMs > 0 ? setTimeout(() => controller.abort(), timeoutMs) : null;
  let res;
  try {
    res = await fetch(path, { ...fetchOptions, headers, signal: controller.signal });
  } catch (err) {
    if (err?.name === "AbortError") {
      const timeoutErr = new Error("Tempo limite da requisição excedido.");
      timeoutErr.status = 408;
      timeoutErr.payload = null;
      timeoutErr.ruleTriggered = null;
      throw timeoutErr;
    }
    throw err;
  } finally {
    if (timer) clearTimeout(timer);
  }

  if (res.status === 204) {
    return null;
  }

  const contentType = res.headers.get("content-type") || "";
  const isJson = contentType.includes("json");
  const payload = isJson ? await res.json().catch(() => null) : await res.text().catch(() => "");

  if (!res.ok) {
    const detail =
      payload?.detail || payload?.message || (typeof payload === "string" && payload) || `Erro HTTP ${res.status}`;
    const err = new Error(detail);
    err.status = res.status;
    err.payload = payload;
    err.ruleTriggered = payload?.ruleTriggered || null;
    throw err;
  }
  return payload;
}

export const api = {
  listOrders: () => request("/api/orders"),
  getOrder: (id) => request(`/api/orders/${encodeURIComponent(id)}`),
  createOrder: (body, idempotencyKey = newIdempotencyKey()) =>
    request("/api/orders", {
      method: "POST",
      headers: { "Idempotency-Key": idempotencyKey },
      body: JSON.stringify(body),
    }),
  createAgentOrder: (body, idempotencyKey = newIdempotencyKey()) =>
    request("/api/agent/orders", {
      method: "POST",
      headers: { "Idempotency-Key": idempotencyKey },
      body: JSON.stringify(body),
      timeoutMs: 60_000,
    }),
  confirmAgentOrder: (body, idempotencyKey = newIdempotencyKey()) =>
    request("/api/agent/orders/confirm", {
      method: "POST",
      headers: { "Idempotency-Key": idempotencyKey },
      body: JSON.stringify(body),
      timeoutMs: 30_000,
    }),
  decideApproval: (orderId, body) =>
    request(`/api/approvals/${encodeURIComponent(orderId)}/decision`, {
      method: "POST",
      body: JSON.stringify(body),
    }),
  listBudgets: (department) =>
    request(department ? `/api/budgets?department=${encodeURIComponent(department)}` : "/api/budgets"),
  listInventory: () => request("/api/inventory"),
  listCatalog: (q) => request(q ? `/api/catalog?q=${encodeURIComponent(q)}` : "/api/catalog"),
  listSuppliers: (params = {}) => {
    const qs = new URLSearchParams();
    if (params.q) qs.set("q", params.q);
    if (params.status) qs.set("status", params.status);
    const suffix = qs.toString();
    return request(suffix ? `/api/suppliers?${suffix}` : "/api/suppliers");
  },
  createSupplier: (body) =>
    request("/api/suppliers", {
      method: "POST",
      body: JSON.stringify(body),
    }),
  updateSupplier: (id, body) =>
    request(`/api/suppliers/${encodeURIComponent(id)}`, {
      method: "PATCH",
      body: JSON.stringify(body),
    }),
  createCatalogItem: (body) =>
    request("/api/catalog", {
      method: "POST",
      body: JSON.stringify(body),
    }),
  listCatalogInclusionRequests: (status) =>
    request(
      status
        ? `/api/catalog/inclusion-requests?status=${encodeURIComponent(status)}`
        : "/api/catalog/inclusion-requests",
    ),
  createCatalogInclusionRequest: (body) =>
    request("/api/catalog/inclusion-requests", {
      method: "POST",
      body: JSON.stringify(body),
    }),
  triageCatalogInclusionRequest: (id, body) =>
    request(`/api/catalog/inclusion-requests/${encodeURIComponent(id)}/triage`, {
      method: "POST",
      body: JSON.stringify(body),
    }),
  listSupplierQuotes: (supplierId) => request(`/api/suppliers/${encodeURIComponent(supplierId)}/quotes`),
  createSupplierQuote: (supplierId, body) =>
    request(`/api/suppliers/${encodeURIComponent(supplierId)}/quotes`, {
      method: "POST",
      body: JSON.stringify(body),
    }),
  updateSupplierQuote: (supplierId, quoteId, body) =>
    request(`/api/suppliers/${encodeURIComponent(supplierId)}/quotes/${encodeURIComponent(quoteId)}`, {
      method: "PATCH",
      body: JSON.stringify(body),
    }),
  listAudit: () => request("/api/audit"),
  listOrderAudit: (orderId) => request(`/api/audit/orders/${encodeURIComponent(orderId)}`),
};
