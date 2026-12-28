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
  return `req-${Date.now()}-${Math.random().toString(16).slice(2)}`;
}

async function request(path, options = {}) {
  const headers = new Headers(options.headers || {});
  const token = getToken();
  if (token) {
    headers.set("Authorization", `Bearer ${token}`);
  }
  if (options.body !== undefined && !headers.has("Content-Type")) {
    headers.set("Content-Type", "application/json");
  }

  const res = await fetch(path, { ...options, headers });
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
    }),
  decideApproval: (orderId, body) =>
    request(`/api/approvals/${encodeURIComponent(orderId)}/decision`, {
      method: "POST",
      body: JSON.stringify(body),
    }),
  listBudgets: () => request("/api/budgets"),
  listInventory: () => request("/api/inventory"),
  listAudit: () => request("/api/audit"),
  listOrderAudit: (orderId) => request(`/api/audit/orders/${encodeURIComponent(orderId)}`),
};
