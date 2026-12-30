export const AGENT_CONVERSATION_STORAGE_KEY = "procurement_agent_conversation_id";

let currentSession = null;

function normalizeServerSession(payload) {
  if (!payload?.authenticated || !payload.sub) {
    return null;
  }
  const roles = Array.isArray(payload.roles)
    ? payload.roles.map((r) => String(r).trim().toUpperCase()).filter(Boolean)
    : [];
  const expSeconds = payload.expiresAt ? Math.floor(Date.parse(payload.expiresAt) / 1000) : null;
  const validExp = expSeconds !== null && Number.isFinite(expSeconds) ? expSeconds : null;
  const isExpired = validExp !== null ? validExp * 1000 <= Date.now() : false;
  return {
    validFormat: true,
    authenticated: true,
    sub: String(payload.sub).trim(),
    displayName: payload.displayName ? String(payload.displayName).trim() : String(payload.sub).trim(),
    email: payload.email ? String(payload.email).trim() : "",
    provider: payload.provider ? String(payload.provider).trim().toUpperCase() : "JWT",
    role: payload.primaryRole ? String(payload.primaryRole).trim().toUpperCase() : roles[0] || "-",
    roles,
    departmentId: payload.departmentId ? String(payload.departmentId).trim() : "-",
    exp: validExp,
    isExpired,
  };
}

export function getCurrentSession() {
  return currentSession;
}

export function hasActiveSession() {
  return Boolean(currentSession?.authenticated && !currentSession.isExpired);
}

export function setCurrentSession(payload) {
  currentSession = normalizeServerSession(payload);
  return currentSession;
}

export function clearSession() {
  currentSession = null;
}

export function clearConversationStorageForSubject(sub) {
  const cleanSub = sub ? String(sub).trim().toLowerCase() : "";
  if (!cleanSub) return;
  const key = `${AGENT_CONVERSATION_STORAGE_KEY}:${cleanSub}`;
  sessionStorage.removeItem(key);
  try {
    localStorage.removeItem(key);
  } catch {
    // Ignore storage errors.
  }
}

export async function refreshSession() {
  try {
    const payload = await request("/api/auth/me", { timeoutMs: 10_000 });
    return setCurrentSession(payload);
  } catch (err) {
    if (err?.status === 401 || err?.status === 403) {
      clearSession();
      return null;
    }
    return currentSession;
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
  const { timeoutMs = 30_000, signal: externalSignal, ...fetchOptions } = options;
  const headers = new Headers(fetchOptions.headers || {});
  if (fetchOptions.body !== undefined && !headers.has("Content-Type")) {
    headers.set("Content-Type", "application/json");
  }

  const controller = new AbortController();
  let timedOut = false;
  const onExternalAbort = () => controller.abort();
  if (externalSignal) {
    if (externalSignal.aborted) {
      const cancelErr = new Error("Solicitação cancelada pelo usuário.");
      cancelErr.code = "USER_ABORT";
      cancelErr.aborted = true;
      cancelErr.status = 0;
      cancelErr.payload = null;
      cancelErr.ruleTriggered = null;
      throw cancelErr;
    }
    externalSignal.addEventListener("abort", onExternalAbort, { once: true });
  }
  const timer =
    timeoutMs > 0
      ? setTimeout(() => {
          timedOut = true;
          controller.abort();
        }, timeoutMs)
      : null;
  let res;
  try {
    res = await fetch(path, { ...fetchOptions, credentials: "same-origin", headers, signal: controller.signal });
  } catch (err) {
    if (err?.name === "AbortError") {
      const abortErr = new Error(
        timedOut ? "Tempo limite da requisição excedido." : "Solicitação cancelada pelo usuário.",
      );
      abortErr.status = timedOut ? 408 : 0;
      abortErr.code = timedOut ? "TIMEOUT" : "USER_ABORT";
      abortErr.aborted = true;
      abortErr.payload = null;
      abortErr.ruleTriggered = null;
      throw abortErr;
    }
    throw err;
  } finally {
    if (timer) clearTimeout(timer);
    if (externalSignal) externalSignal.removeEventListener("abort", onExternalAbort);
  }

  if (res.status === 204) {
    return null;
  }

  const contentType = res.headers.get("content-type") || "";
  const isJson = contentType.includes("json");
  const payload = isJson ? await res.json().catch(() => null) : await res.text().catch(() => "");

  if (!res.ok) {
    throw buildHttpError(res.status, payload);
  }
  return payload;
}

function buildHttpError(status, payload, fallbackMessage) {
  const detail =
    payload?.detail ||
    payload?.message ||
    (typeof payload === "string" && payload) ||
    fallbackMessage ||
    `Erro HTTP ${status}`;
  const err = new Error(detail);
  err.status = status;
  err.payload = payload;
  err.ruleTriggered = payload?.ruleTriggered || null;
  return err;
}

function parseSseBlock(rawBlock) {
  const lines = rawBlock.replace(/\r/g, "").split("\n");
  let eventName = "message";
  const dataLines = [];
  for (const line of lines) {
    if (!line || line.startsWith(":")) {
      continue;
    }
    const colonIdx = line.indexOf(":");
    const field = colonIdx === -1 ? line : line.slice(0, colonIdx);
    let value = colonIdx === -1 ? "" : line.slice(colonIdx + 1);
    if (value.startsWith(" ")) {
      value = value.slice(1);
    }
    if (field === "event") {
      eventName = value.trim() || "message";
    } else if (field === "data") {
      dataLines.push(value);
    }
  }
  if (dataLines.length === 0) {
    return null;
  }
  return { event: eventName, data: dataLines.join("\n") };
}

function shouldFallbackFromStreamStatus(status) {
  return status === 404 || status === 405 || status === 501;
}

async function streamAgentOrderRequest(body, options = {}) {
  const { idempotencyKey = newIdempotencyKey(), onStep, signal, timeoutMs = 60_000 } = options;
  const headers = new Headers({
    "Content-Type": "application/json",
    Accept: "text/event-stream",
    "Idempotency-Key": idempotencyKey,
  });

  const controller = new AbortController();
  let timedOut = false;
  const onExternalAbort = () => controller.abort();
  if (signal) {
    if (signal.aborted) {
      const cancelErr = new Error("Solicitação cancelada pelo usuário.");
      cancelErr.code = "USER_ABORT";
      cancelErr.aborted = true;
      throw cancelErr;
    }
    signal.addEventListener("abort", onExternalAbort, { once: true });
  }
  const timer =
    timeoutMs > 0
      ? setTimeout(() => {
          timedOut = true;
          controller.abort();
        }, timeoutMs)
      : null;

  let receivedAnyEvent = false;
  let reader = null;
  try {
    let res;
    try {
      res = await fetch("/api/agent/orders/stream", {
        method: "POST",
        credentials: "same-origin",
        headers,
        body: JSON.stringify(body),
        signal: controller.signal,
      });
    } catch (err) {
      if (err?.name === "AbortError") {
        const abortErr = new Error(
          timedOut ? "Tempo limite da requisição excedido." : "Solicitação cancelada pelo usuário.",
        );
        abortErr.status = timedOut ? 408 : 0;
        abortErr.code = timedOut ? "TIMEOUT" : "USER_ABORT";
        abortErr.aborted = true;
        abortErr.payload = null;
        abortErr.ruleTriggered = null;
        throw abortErr;
      }
      // Graceful fallback when stream endpoint is unreachable before any SSE event.
      return await api.createAgentOrder(body, idempotencyKey, { signal: controller.signal });
    }

    if (!res.ok) {
      const contentType = res.headers.get("content-type") || "";
      const isJson = contentType.includes("json");
      const payload = isJson ? await res.json().catch(() => null) : await res.text().catch(() => "");
      if (shouldFallbackFromStreamStatus(res.status)) {
        return await api.createAgentOrder(body, idempotencyKey, { signal: controller.signal });
      }
      throw buildHttpError(res.status, payload);
    }

    const contentType = res.headers.get("content-type") || "";
    if (!contentType.includes("text/event-stream") || !res.body) {
      if (contentType.includes("json")) {
        return await res.json();
      }
      throw buildHttpError(
        res.status,
        null,
        "Resposta inesperada do servidor de streaming (esperado text/event-stream).",
      );
    }

    reader = res.body.getReader();
    const decoder = new TextDecoder("utf-8");
    let buffer = "";
    let pendingCr = false;
    let finalResult = null;

    const appendNormalized = (chunkText) => {
      if (!chunkText) return;
      const combined = (pendingCr ? "\r" : "") + chunkText;
      if (combined.endsWith("\r")) {
        pendingCr = true;
        buffer += combined.slice(0, -1).replace(/\r\n/g, "\n").replace(/\r/g, "\n");
      } else {
        pendingCr = false;
        buffer += combined.replace(/\r\n/g, "\n").replace(/\r/g, "\n");
      }
    };

    const drainFrames = () => {
      let boundaryIdx = buffer.indexOf("\n\n");
      while (boundaryIdx !== -1) {
        const rawBlock = buffer.slice(0, boundaryIdx);
        buffer = buffer.slice(boundaryIdx + 2);
        handleFrame(parseSseBlock(rawBlock));
        if (finalResult !== null) {
          return true;
        }
        boundaryIdx = buffer.indexOf("\n\n");
      }
      return false;
    };

    const handleFrame = (frame) => {
      if (!frame) return;
      receivedAnyEvent = true;
      let parsed;
      try {
        parsed = JSON.parse(frame.data);
      } catch {
        throw new Error("Resposta de streaming inválida recebida do servidor.");
      }

      if (frame.event === "step") {
        if (typeof onStep === "function" && parsed && typeof parsed === "object") {
          onStep(parsed);
        }
      } else if (frame.event === "result") {
        finalResult = parsed;
      } else if (frame.event === "error") {
        const status = Number.isInteger(parsed?.status) ? parsed.status : 500;
        const err = buildHttpError(status, parsed, parsed?.message || "Erro ao processar solicitação.");
        err.traceId = parsed?.traceId || null;
        err.spanId = parsed?.spanId || null;
        throw err;
      }
    };

    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      appendNormalized(decoder.decode(value, { stream: true }));
      if (drainFrames()) {
        return finalResult;
      }
    }

    appendNormalized(decoder.decode());
    if (pendingCr) {
      buffer += "\n";
      pendingCr = false;
    }
    if (drainFrames()) {
      return finalResult;
    }
    const trailing = buffer.trim();
    if (trailing) {
      handleFrame(parseSseBlock(trailing));
    }

    if (finalResult !== null) {
      return finalResult;
    }
    if (!receivedAnyEvent) {
      throw new Error("Conexão de streaming encerrada sem eventos do servidor.");
    }
    throw new Error("Conexão de streaming encerrada antes da resposta final.");
  } catch (err) {
    if (err?.name === "AbortError" || (timedOut && err?.code === "USER_ABORT")) {
      const abortErr = new Error(
        timedOut ? "Tempo limite da requisição excedido." : "Solicitação cancelada pelo usuário.",
      );
      abortErr.status = timedOut ? 408 : 0;
      abortErr.code = timedOut ? "TIMEOUT" : "USER_ABORT";
      abortErr.aborted = true;
      abortErr.payload = null;
      abortErr.ruleTriggered = null;
      throw abortErr;
    }
    throw err;
  } finally {
    if (timer) clearTimeout(timer);
    if (signal) signal.removeEventListener("abort", onExternalAbort);
    if (reader) {
      reader.cancel().catch(() => {});
    }
  }
}

export const api = {
  getAuthProviders: () => request("/api/auth/providers", { timeoutMs: 10_000 }),
  getMe: () => request("/api/auth/me", { timeoutMs: 10_000 }),
  logout: () => request("/api/auth/logout", { method: "POST", timeoutMs: 10_000 }),
  listOrders: (params = {}) => {
    const qs = new URLSearchParams();
    if (params.status) qs.set("status", params.status);
    if (params.limit !== undefined && params.limit !== null) qs.set("limit", String(params.limit));
    if (params.page !== undefined && params.page !== null) qs.set("page", String(params.page));
    const suffix = qs.toString();
    return request(suffix ? `/api/orders?${suffix}` : "/api/orders");
  },
  getOrder: (id) => request(`/api/orders/${encodeURIComponent(id)}`),
  createOrder: (body, idempotencyKey = newIdempotencyKey()) =>
    request("/api/orders", {
      method: "POST",
      headers: { "Idempotency-Key": idempotencyKey },
      body: JSON.stringify(body),
    }),
  createAgentOrder: (body, idempotencyKey = newIdempotencyKey(), extraOptions = {}) =>
    request("/api/agent/orders", {
      method: "POST",
      headers: { "Idempotency-Key": idempotencyKey },
      body: JSON.stringify(body),
      timeoutMs: 60_000,
      ...extraOptions,
    }),
  streamAgentOrder: (body, options = {}) => streamAgentOrderRequest(body, options),
  confirmAgentOrder: (body, idempotencyKey = newIdempotencyKey(), extraOptions = {}) =>
    request("/api/agent/orders/confirm", {
      method: "POST",
      headers: { "Idempotency-Key": idempotencyKey },
      body: JSON.stringify(body),
      timeoutMs: 30_000,
      ...extraOptions,
    }),
  listConversations: ({ limit = 20, page = 0 } = {}) => {
    const qs = new URLSearchParams();
    qs.set("limit", String(limit));
    qs.set("page", String(page));
    return request(`/api/agent/conversations?${qs.toString()}`);
  },
  getConversation: (conversationId) => request(`/api/agent/conversations/${encodeURIComponent(conversationId)}`),
  deleteConversation: (conversationId) =>
    request(`/api/agent/conversations/${encodeURIComponent(conversationId)}`, {
      method: "DELETE",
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
