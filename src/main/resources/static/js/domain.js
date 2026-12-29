const ORDER_STATUS_LABELS = {
  APPROVED: { label: "Aprovado", tone: "ok" },
  AUTO_APPROVED: { label: "Aprovado automaticamente", tone: "ok" },
  PENDING_APPROVAL: { label: "Aguardando aprovação", tone: "warn" },
  PENDING_TRIAGE: { label: "Em triagem", tone: "warn" },
  PENDING_FINANCE_APPROVAL: { label: "Aguardando Financeiro", tone: "warn" },
  PENDING_DIRECTOR_APPROVAL: { label: "Aguardando Diretoria", tone: "warn" },
  NEEDS_CLARIFICATION: { label: "Aguardando esclarecimento", tone: "warn" },
  REJECTED: { label: "Rejeitado", tone: "danger" },
  DENIED: { label: "Negado", tone: "danger" },
  APPROVAL_DENIED: { label: "Aprovação negada", tone: "danger" },
  CANCELLED: { label: "Cancelado", tone: "neutral" },
  EXPIRED: { label: "Expirado", tone: "warn" },
  QUERY: { label: "Consulta", tone: "neutral" },
  CONFIRMATION_REQUIRED: { label: "Confirmação necessária", tone: "warn" },
  AGENT_TELEMETRY: { label: "Telemetria do agente", tone: "neutral" },
  DRAFT: { label: "Rascunho", tone: "neutral" },
};

const BUDGET_STATE_LABELS = {
  NONE: { label: "Sem reserva", tone: "neutral" },
  RESERVED: { label: "Reservado", tone: "warn" },
  DEBITED: { label: "Debitado", tone: "ok" },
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
  IT_MANAGER: { label: "Gestor de TI", tone: "neutral" },
  FINANCE: { label: "Financeiro", tone: "neutral" },
  DIRECTOR: { label: "Diretoria", tone: "neutral" },
  IT_DIRECTOR: { label: "Diretor de TI", tone: "neutral" },
  PROCUREMENT: { label: "Compras", tone: "neutral" },
  ADMIN: { label: "Administrador", tone: "neutral" },
};

const INVENTORY_TYPE_LABELS = {
  LICENSE: { label: "Licença", tone: "neutral" },
  HARDWARE: { label: "Hardware", tone: "neutral" },
  HARDWARE_STOCK: { label: "Estoque de Hardware", tone: "neutral" },
  SAAS_LICENSE_POOL: { label: "Pool de Licenças SaaS", tone: "neutral" },
  CONSUMABLE: { label: "Consumível", tone: "neutral" },
  INTERNAL_STOCK: { label: "Estoque interno", tone: "neutral" },
};

const SUPPLIER_STATUS_LABELS = {
  ACTIVE: { label: "Homologado", tone: "ok" },
  BLOCKED: { label: "Bloqueado", tone: "danger" },
};

const ITEM_CATEGORY_LABELS = {
  HARDWARE: { label: "Hardware", tone: "neutral" },
  PERIPHERAL: { label: "Periférico", tone: "neutral" },
  SAAS: { label: "SaaS", tone: "neutral" },
  CLOUD: { label: "Cloud", tone: "neutral" },
  SERVICE: { label: "Serviço", tone: "neutral" },
};

const BILLING_CYCLE_LABELS = {
  ONE_TIME: { label: "Único", tone: "neutral" },
  MONTHLY: { label: "Mensal", tone: "neutral" },
  ANNUAL: { label: "Anual", tone: "neutral" },
};

const DATA_CLASSIFICATION_LABELS = {
  PUBLIC: { label: "Público", tone: "ok" },
  INTERNAL: { label: "Interno", tone: "neutral" },
  CONFIDENTIAL: { label: "Confidencial", tone: "warn" },
  RESTRICTED_PII: { label: "Restrito (PII)", tone: "danger" },
};

const CATALOG_INCLUSION_STATUS_LABELS = {
  PENDING_TRIAGE: { label: "Em triagem", tone: "warn" },
  APPROVED: { label: "Homologado", tone: "ok" },
  REJECTED: { label: "Rejeitado", tone: "danger" },
};

const RULE_TRIGGERED_LABELS = {
  READ_ONLY_QUERY: "Consulta somente leitura",
  CONVERSATION_EXPIRED: "Conversa expirada",
  CONVERSATION_TURN_IN_PROGRESS: "Turno já em andamento nesta conversa",
  AUTO_APPROVAL_UP_TO_500: "Aprovação automática (até R$ 500)",
  AUTO_APPROVE_LOW_VALUE: "Aprovação automática por baixo valor",
  MANAGER_APPROVAL_UP_TO_5000: "Requer aprovação do Gestor (até R$ 5.000)",
  MANAGER_APPROVAL_REQUIRED: "Requer aprovação do Gestor",
  DIRECTOR_APPROVAL_UP_TO_25000: "Requer aprovação da Diretoria (até R$ 25.000)",
  DIRECTOR_APPROVAL_REQUIRED: "Requer aprovação da Diretoria",
  FINANCE_APPROVAL_REQUIRED: "Requer aprovação do Financeiro",
  EXCEEDS_MAX_LIMIT: "Excede limite máximo permitido",
  ANTI_SPLIT_24H_MAX_LIMIT_EXCEEDED: "Antifragmentação (24h): limite máximo excedido",
  ANTI_SPLIT_24H_DIRECTOR_THRESHOLD_EXCEEDED: "Antifragmentação (24h): alçada de Diretoria exigida",
  ANTI_SPLIT_24H_THRESHOLD_EXCEEDED: "Antifragmentação (24h): alçada de aprovação exigida",
  MULTIPLE_UNITS_REQUIRE_APPROVAL: "Múltiplas unidades exigem aprovação",
  SHADOW_IT_UNSANCTIONED_TOOL: "Shadow IT: ferramenta não homologada",
  DEPARTMENT_NOT_ALLOWED: "Departamento não autorizado",
  CATALOG_ITEM_NOT_FOUND: "Item não encontrado no catálogo",
  CATALOG_INCLUSION_REQUESTED: "Solicitação de inclusão no catálogo aberta",
  CATALOG_INCLUSION_APPROVED: "Inclusão homologada (exige 3 cotações ACTIVE para compra)",
  CATALOG_INCLUSION_REJECTED: "Solicitação de inclusão rejeitada na triagem",
  CATALOG_ITEM_ALREADY_EXISTS: "Item já existe no catálogo homologado",
  BUDGET_EXCEEDED: "Orçamento insuficiente",
  INSUFFICIENT_BUDGET: "Orçamento insuficiente",
  BUDGET_HOLD_EXPIRED: "Reserva de orçamento expirada",
  HUMAN_APPROVED: "Aprovado manualmente",
  HUMAN_REJECTED: "Rejeitado manualmente",
  APPROVAL_DENIED: "Aprovação negada",
  AGENT_EXECUTION: "Decisão processada pelo agente",
  AGENT_REJECTED: "Rejeitado pelo agente",
  NEEDS_CLARIFICATION: "Esclarecimento necessário",
  CONFIRMATION_REQUIRED: "Confirmação explícita necessária antes do envio",
  PREVIEW_PRICE_CHANGED: "Preço alterado após geração do preview",
  PREVIEW_SUPPLIER_CHANGED: "Fornecedor alterado após geração do preview",
  PREVIEW_EXPENSE_TYPE_CHANGED: "Tipo de despesa alterado após geração do preview",
  PREVIEW_DELIVERY_CHANGED: "Prazo de entrega alterado após geração do preview",
  PREVIEW_STATUS_CHANGED: "Status previsto alterado após geração do preview",
  PREVIEW_APPROVER_CHANGED: "Alçada de aprovação alterada após geração do preview",
  STALE_CONFIRMATION_PREVIEW: "Prévia de confirmação substituída por turno mais recente",
  LLM_TIMEOUT: "Tempo limite do assistente de IA excedido",
  LLM_UNAVAILABLE: "Serviço de IA temporariamente indisponível",
  IDEMPOTENT_REPLAY: "Requisição idempotente reutilizada",
  SOD_VIOLATION: "Violação de segregação de funções (SoD)",
  SELF_APPROVAL_FORBIDDEN: "Autoaprovação não permitida",
  INSUFFICIENT_APPROVER_ROLE: "Alçada de aprovação insuficiente",
  INTERNAL_STOCK_AVAILABLE: "Disponível em estoque interno",
  INTERNAL_STOCK_OR_LICENSE_AVAILABLE: "Disponível em estoque ou pool de licenças",
  SUPPLIER_NOT_APPROVED: "Fornecedor não homologado",
  SUPPLIER_BLOCKED: "Fornecedor bloqueado",
  QUOTE_NOT_FOUND_FOR_SUPPLIER: "Cotação não encontrada para o fornecedor",
  MINIMUM_THREE_QUOTES_REQUIRED: "Mínimo de 3 cotações obrigatório",
  THREE_QUOTES_REQUIRED: "Exige 3 cotações",
  INFOSEC_COMPLIANCE_FAILED: "Falha de conformidade de Segurança da Informação",
  SLA_DELIVERY_EXCEEDED: "Prazo de entrega acima do SLA",
  SLA_NOT_MET: "Prazo de entrega fora do SLA",
  SUBOPTIMAL_QUOTE_SELECTED: "Cotação selecionada não é a mais vantajosa",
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

const AGENT_RESPONSE_MODE_LABELS = {
  QUERY: { label: "Consulta", tone: "neutral" },
  TRANSACTION: { label: "Pedido", tone: "ok" },
  CLARIFICATION: { label: "Esclarecimento", tone: "warn" },
};

export function describeAgentResponseMode(mode) {
  return lookup(AGENT_RESPONSE_MODE_LABELS, mode);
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

export function describeSupplierStatus(status) {
  return lookup(SUPPLIER_STATUS_LABELS, status);
}

export function describeItemCategory(category) {
  return lookup(ITEM_CATEGORY_LABELS, category);
}

export function describeBillingCycle(cycle) {
  return lookup(BILLING_CYCLE_LABELS, cycle);
}

export function describeDataClassification(classification) {
  return lookup(DATA_CLASSIFICATION_LABELS, classification);
}

export function describeCatalogInclusionStatus(status) {
  return lookup(CATALOG_INCLUSION_STATUS_LABELS, status);
}

/**
 * UX-only hint to show/hide admin buttons; backend enforces RBAC strictly.
 */
export function isMasterDataAdminSession(session) {
  if (!session?.validFormat || session.isExpired) return false;
  const roles = Array.isArray(session.roles) ? session.roles : [];
  return roles.includes("IT_DIRECTOR") || roles.includes("ADMIN");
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

export function describeAuditActor(log) {
  const decision = String(log?.decision || "").toUpperCase();
  const rule = String(log?.ruleTriggered || "").toUpperCase();

  if (decision === "EXPIRED" || rule === "BUDGET_HOLD_EXPIRED") {
    return { key: "EXPIRED", label: "Expirado", tone: "expired" };
  }
  if (
    rule === "HUMAN_APPROVED" ||
    rule === "HUMAN_REJECTED" ||
    rule === "CATALOG_INCLUSION_APPROVED" ||
    rule === "CATALOG_INCLUSION_REJECTED"
  ) {
    return { key: "HUMAN", label: "Humano", tone: "human" };
  }
  if (decision === "NEEDS_CLARIFICATION" || rule === "NEEDS_CLARIFICATION") {
    return { key: "CLARIFY", label: "Esclarecimento", tone: "clarify" };
  }
  if (
    decision === "APPROVAL_DENIED" ||
    decision === "DENIED" ||
    decision === "REJECTED" ||
    rule === "APPROVAL_DENIED" ||
    rule === "SOD_VIOLATION" ||
    rule === "SELF_APPROVAL_FORBIDDEN"
  ) {
    return { key: "DENIED", label: "Negado", tone: "denied" };
  }
  return { key: "AUTO", label: "Automático", tone: "auto" };
}

export function computeBudgetSegments(budget) {
  const total = Math.max(0, Number(budget?.totalBudget) || 0);
  const spent = Math.max(0, Number(budget?.spentBudget) || 0);
  const reserved = Math.max(0, Number(budget?.reservedBudget) || 0);
  const available = Math.max(0, Number(budget?.availableBudget) || 0);

  if (total <= 0) {
    return {
      total,
      spent,
      reserved,
      available,
      spentPct: 0,
      reservedPct: 0,
      availablePct: 0,
      usedPct: 0,
      healthLabel: "Sem orçamento",
      healthTone: "ok",
    };
  }

  const spentPct = Math.min(100, (spent / total) * 100);
  const reservedPct = Math.min(100 - spentPct, (reserved / total) * 100);
  const availablePct = Math.max(0, Math.min(100 - spentPct - reservedPct, (available / total) * 100));
  const rawUsedPct = Math.min(100, ((spent + reserved) / total) * 100);
  const usedPct = Math.round(rawUsedPct);

  let healthLabel = "Saudável";
  let healthTone = "ok";
  if (rawUsedPct > 90) {
    healthLabel = "Crítico";
    healthTone = "danger";
  } else if (rawUsedPct >= 75) {
    healthLabel = "Atenção";
    healthTone = "warn";
  }

  return {
    total,
    spent,
    reserved,
    available,
    spentPct,
    reservedPct,
    availablePct,
    usedPct,
    healthLabel,
    healthTone,
  };
}

function decodeBase64Url(segment) {
  const padded = segment
    .replaceAll("-", "+")
    .replaceAll("_", "/")
    .padEnd(Math.ceil(segment.length / 4) * 4, "=");
  const binary = atob(padded);
  const bytes = Uint8Array.from(binary, (ch) => ch.charCodeAt(0));
  return new TextDecoder("utf-8").decode(bytes);
}

const ROLE_SEPARATOR_RE = /[\s,]+/;

function addNormalizedRoles(raw, target) {
  if (!raw) return;
  const values = Array.isArray(raw) ? raw : String(raw).split(ROLE_SEPARATOR_RE);
  for (const item of values) {
    if (item === null || item === undefined) continue;
    let role = String(item).trim().toUpperCase();
    if (!role) continue;
    if (role.startsWith("ROLE_")) {
      role = role.slice(5);
    }
    if (role) target.add(role);
  }
}

function extractRoles(payload) {
  const roles = new Set();
  addNormalizedRoles(payload?.roles, roles);
  addNormalizedRoles(payload?.scope, roles);
  addNormalizedRoles(payload?.scp, roles);
  return Array.from(roles);
}

function resolvePrimaryRole(roles) {
  if (roles.includes("IT_DIRECTOR")) return "IT_DIRECTOR";
  if (roles.includes("IT_MANAGER")) return "IT_MANAGER";
  return roles[0] || "-";
}

/**
 * Decodes JWT payload strictly for UX display (session chip, role label, expiry hint).
 * Never used for authorization or security decisions — the backend enforces all checks.
 */
export function decodeJwtSession(token) {
  const clean = String(token || "").trim();
  if (!clean) return null;
  const parts = clean.split(".");
  if (parts.length !== 3 || parts.some((segment) => !segment)) {
    return { validFormat: false, sub: "-", role: "-", roles: [], departmentId: "-", exp: null, isExpired: false };
  }
  try {
    const payload = JSON.parse(decodeBase64Url(parts[1]));
    if (!payload || typeof payload !== "object" || Array.isArray(payload)) {
      return { validFormat: false, sub: "-", role: "-", roles: [], departmentId: "-", exp: null, isExpired: false };
    }
    const expSeconds = typeof payload.exp === "number" && Number.isFinite(payload.exp) ? payload.exp : null;
    const isExpired = expSeconds !== null ? expSeconds * 1000 <= Date.now() : false;
    const roles = extractRoles(payload);
    const sub = typeof payload.sub === "string" && payload.sub.trim() ? payload.sub.trim() : "-";
    const departmentId =
      typeof payload.department_id === "string" && payload.department_id.trim() ? payload.department_id.trim() : "-";
    return {
      validFormat: true,
      sub,
      role: resolvePrimaryRole(roles),
      roles,
      departmentId,
      exp: expSeconds,
      isExpired,
    };
  } catch {
    return { validFormat: false, sub: "-", role: "-", roles: [], departmentId: "-", exp: null, isExpired: false };
  }
}
