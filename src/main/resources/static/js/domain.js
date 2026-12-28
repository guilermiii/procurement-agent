const ORDER_STATUS_LABELS = {
  APPROVED: { label: "Aprovado", tone: "ok" },
  AUTO_APPROVED: { label: "Aprovado automaticamente", tone: "ok" },
  PENDING_APPROVAL: { label: "Aguardando aprovação", tone: "warn" },
  PENDING_FINANCE_APPROVAL: { label: "Aguardando Financeiro", tone: "warn" },
  PENDING_DIRECTOR_APPROVAL: { label: "Aguardando Diretoria", tone: "warn" },
  REJECTED: { label: "Rejeitado", tone: "danger" },
  DENIED: { label: "Negado", tone: "danger" },
  CANCELLED: { label: "Cancelado", tone: "neutral" },
  EXPIRED: { label: "Expirado", tone: "neutral" },
  DRAFT: { label: "Rascunho", tone: "neutral" },
};

const BUDGET_STATE_LABELS = {
  ACTIVE: { label: "Ativo", tone: "ok" },
  RESERVED: { label: "Reservado", tone: "warn" },
  EXHAUSTED: { label: "Esgotado", tone: "danger" },
  EXPIRED: { label: "Expirado", tone: "neutral" },
  RELEASED: { label: "Liberado", tone: "ok" },
};

const EXPENSE_TYPE_LABELS = {
  OPEX: { label: "Custeio (OPEX)", tone: "neutral" },
  CAPEX: { label: "Investimento (CAPEX)", tone: "neutral" },
  SOFTWARE: { label: "Software / SaaS", tone: "neutral" },
  HARDWARE: { label: "Hardware", tone: "neutral" },
};

const APPROVER_ROLE_LABELS = {
  REQUESTER: { label: "Solicitante", tone: "neutral" },
  MANAGER: { label: "Gestor", tone: "neutral" },
  FINANCE: { label: "Financeiro", tone: "neutral" },
  DIRECTOR: { label: "Diretoria", tone: "neutral" },
  PROCUREMENT: { label: "Compras", tone: "neutral" },
  ADMIN: { label: "Administrador", tone: "neutral" },
};

const INVENTORY_TYPE_LABELS = {
  LICENSE: { label: "Licença", tone: "neutral" },
  HARDWARE: { label: "Hardware", tone: "neutral" },
  CONSUMABLE: { label: "Consumível", tone: "neutral" },
  INTERNAL_STOCK: { label: "Estoque interno", tone: "neutral" },
};

const RULE_TRIGGERED_LABELS = {
  AUTO_APPROVAL_UP_TO_500: "Aprovação automática (até R$ 500)",
  AUTO_APPROVE_LOW_VALUE: "Aprovação automática por baixo valor",
  MANAGER_APPROVAL_REQUIRED: "Requer aprovação do Gestor",
  FINANCE_APPROVAL_REQUIRED: "Requer aprovação do Financeiro",
  DIRECTOR_APPROVAL_REQUIRED: "Requer aprovação da Diretoria",
  SHADOW_IT_UNSANCTIONED_TOOL: "Shadow IT: ferramenta não homologada",
  BUDGET_EXCEEDED: "Orçamento insuficiente",
  INSUFFICIENT_BUDGET: "Orçamento insuficiente",
  SOD_VIOLATION: "Violação de segregação de funções (SoD)",
  SELF_APPROVAL_FORBIDDEN: "Autoaprovação não permitida",
  INTERNAL_STOCK_AVAILABLE: "Disponível em estoque interno",
  SUPPLIER_NOT_APPROVED: "Fornecedor não homologado",
  SLA_NOT_MET: "Prazo de entrega fora do SLA",
  THREE_QUOTES_REQUIRED: "Exige 3 cotações",
};

function lookup(map, raw) {
  if (!raw) return { label: "-", code: "", tone: "neutral" };
  const code = String(raw).trim();
  const entry = map[code];
  if (entry) {
    return { label: entry.label, code, tone: entry.tone };
  }
  const readable = code
    .toLowerCase()
    .replaceAll("_", " ")
    .replace(/\b\w/g, (ch) => ch.toUpperCase());
  return { label: readable, code, tone: "neutral" };
}

export function describeOrderStatus(status) {
  const result = lookup(ORDER_STATUS_LABELS, status);
  if (result.tone === "neutral" && result.code) {
    if (result.code.includes("APPROVED")) result.tone = "ok";
    else if (result.code.includes("PENDING")) result.tone = "warn";
    else if (result.code.includes("REJECTED") || result.code.includes("DENIED")) result.tone = "danger";
  }
  return result;
}

export function describeBudgetState(state) {
  return lookup(BUDGET_STATE_LABELS, state);
}

export function describeExpenseType(type) {
  return lookup(EXPENSE_TYPE_LABELS, type);
}

export function describeApproverRole(role) {
  return lookup(APPROVER_ROLE_LABELS, role);
}

export function describeInventoryType(type) {
  return lookup(INVENTORY_TYPE_LABELS, type);
}

export function describeRuleTriggered(code) {
  if (!code) return { label: "-", code: "" };
  const clean = String(code).trim();
  const mapped = RULE_TRIGGERED_LABELS[clean];
  if (mapped) return { label: mapped, code: clean };
  const readable = clean
    .toLowerCase()
    .replaceAll("_", " ")
    .replace(/\b\w/g, (ch) => ch.toUpperCase());
  return { label: readable, code: clean };
}

function decodeBase64Url(segment) {
  const padded = segment
    .replaceAll("-", "+")
    .replaceAll("_", "/")
    .padEnd(Math.ceil(segment.length / 4) * 4, "=");
  return atob(padded);
}

/**
 * Decodes JWT payload strictly for UX display (session chip, role label, expiry hint).
 * Never used for authorization or security decisions — the backend enforces all checks.
 */
export function decodeJwtSession(token) {
  const clean = String(token || "").trim();
  if (!clean) return null;
  const parts = clean.split(".");
  if (parts.length < 2) {
    return { validFormat: false, sub: "-", role: "-", departmentId: "-", exp: null, isExpired: false };
  }
  try {
    const payload = JSON.parse(decodeBase64Url(parts[1]));
    const expSeconds = typeof payload.exp === "number" ? payload.exp : null;
    const isExpired = expSeconds !== null ? expSeconds * 1000 <= Date.now() : false;
    return {
      validFormat: true,
      sub: payload.sub || "-",
      role: payload.role || "-",
      departmentId: payload.department_id || payload.department || "-",
      exp: expSeconds,
      isExpired,
    };
  } catch {
    return { validFormat: false, sub: "-", role: "-", departmentId: "-", exp: null, isExpired: false };
  }
}
