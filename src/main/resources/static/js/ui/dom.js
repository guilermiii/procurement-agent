import { describeAuditActor, describeOrderStatus, describeRuleTriggered } from "../domain.js";

export const BRL_FORMATTER = new Intl.NumberFormat("pt-BR", { style: "currency", currency: "BRL" });
export const INT_FORMATTER = new Intl.NumberFormat("pt-BR");
export const DT_FORMATTER = new Intl.DateTimeFormat("pt-BR", { dateStyle: "short", timeStyle: "medium" });

export function el(tag, attrs = {}, children = []) {
  const node = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (k === "class") node.className = v;
    else if (k === "text") node.textContent = String(v ?? "");
    else if (k.startsWith("on") && typeof v === "function") node.addEventListener(k.slice(2), v);
    else if (v !== undefined && v !== null) node.setAttribute(k, String(v));
  }
  for (const child of children) {
    if (child !== null && child !== undefined) {
      node.append(child instanceof Node ? child : document.createTextNode(String(child)));
    }
  }
  return node;
}

export function formatInt(val) {
  if (val === null || val === undefined || Number.isNaN(Number(val))) return "-";
  return INT_FORMATTER.format(Number(val));
}

export function formatMoney(val) {
  if (val === null || val === undefined || Number.isNaN(Number(val))) return "-";
  return BRL_FORMATTER.format(Number(val));
}

export function formatUsd(val) {
  if (val === null || val === undefined || Number.isNaN(Number(val))) return "-";
  return `$${Number(val).toFixed(6)}`;
}

export function formatDateTime(val) {
  if (!val) return "-";
  const ms = Date.parse(val);
  if (Number.isNaN(ms)) return "-";
  return DT_FORMATTER.format(new Date(ms));
}

export function notificationTypeForStatus(status) {
  const code = String(status || "").toUpperCase();
  if (code === "REJECTED" || code === "DENIED" || code === "APPROVAL_DENIED") return "error";
  if (code === "NEEDS_CLARIFICATION") return "warn";
  return "ok";
}

export function sessionIdentityNote(session) {
  if (session?.validFormat && session.sub !== "-") {
    const dept = session.departmentId && session.departmentId !== "-" ? session.departmentId : "padrão do token";
    return el("p", {
      class: "session-derived-note",
      text: `Identidade (derivada do JWT): ${session.sub} · Depto: ${dept}`,
    });
  }
  return el("p", {
    class: "session-derived-note",
    text: "Solicitante e departamento são definidos automaticamente pela sessão JWT no servidor.",
  });
}

export function statusBadge(status) {
  const desc = describeOrderStatus(status);
  let cls = "badge";
  let dotCls = "status-dot";
  if (desc.tone === "ok") {
    cls += " badge-ok";
    dotCls += " status-dot--ok";
  } else if (desc.tone === "warn") {
    cls += " badge-warn";
    dotCls += " status-dot--warn";
  } else if (desc.tone === "danger") {
    cls += " badge-danger";
    dotCls += " status-dot--danger";
  }
  return el("span", { class: cls, title: desc.code || undefined }, [
    el("span", { class: dotCls, "aria-hidden": "true" }),
    document.createTextNode(desc.label),
  ]);
}

export function ruleCell(code) {
  if (!code) return el("td", { class: "muted", text: "-" });
  const desc = describeRuleTriggered(code);
  return el("td", { title: desc.code }, [
    el("span", { text: desc.label }),
    el("span", { class: "code-hint", text: desc.code }),
  ]);
}

export function labelWithCode(desc) {
  if (!desc?.code) return el("span", { class: "muted", text: "-" });
  const label = String(desc.label || "");
  const code = String(desc.code);
  const alreadyContainsCode = label.includes(`(${code})`);
  if (alreadyContainsCode) {
    return el("span", { title: code }, [el("span", { text: label })]);
  }
  return el("span", { title: code }, [el("span", { text: label }), el("span", { class: "code-hint", text: code })]);
}

export function skeletonLoader() {
  return el("div", { class: "skeleton-list", "aria-busy": "true" }, [
    el("div", { class: "skeleton" }),
    el("div", { class: "skeleton skeleton--short" }),
    el("div", { class: "skeleton" }),
  ]);
}

const LOGIN_NEXT_ALLOWLIST = new Set(["assistant", "orders", "approvals", "resources", "suppliers", "audit"]);
const LEADING_HASH_RE = /^#/;

function resolveLoginHref(nextView) {
  const raw =
    nextView ||
    String(location.hash || "")
      .replace(LEADING_HASH_RE, "")
      .split("?")[0]
      .split("/")[0]
      .trim()
      .toLowerCase();
  if (LOGIN_NEXT_ALLOWLIST.has(raw) && raw !== "assistant") {
    return `#login?next=${raw}`;
  }
  return "#login";
}

export function unauthorizedEmptyState(err, onOpenSession, options = {}) {
  const actionButtons = [];
  if (typeof onOpenSession === "function") {
    actionButtons.push(
      el("button", { type: "button", class: "btn btn-primary", text: "Conectar sessão", onclick: onOpenSession }),
    );
  }
  actionButtons.push(
    el("a", { href: resolveLoginHref(options.nextView), class: "btn btn-secondary btn-link", text: "Ir para login" }),
  );
  return el("div", { class: "empty-state" }, [
    el("h3", { text: "Sessão necessária (401)" }),
    el("p", {
      text: err?.message || "Conecte um token Bearer JWT válido para visualizar e operar estes dados.",
    }),
    el("div", { class: "empty-state-actions" }, actionButtons),
  ]);
}

export function errorOrAuthBlock(err, onOpenSession) {
  if (err?.status === 401) {
    return unauthorizedEmptyState(err, onOpenSession);
  }
  return el("p", { class: "muted", text: `Erro ao carregar: ${err.message}` });
}

export function buildTable(headers, rows) {
  const thead = el("thead", {}, [
    el(
      "tr",
      {},
      headers.map((h) => el("th", { scope: "col", text: h })),
    ),
  ]);
  const tbody = el("tbody", {}, rows);
  return el("div", { class: "table-wrap" }, [el("table", {}, [thead, tbody])]);
}

export function emptyRow(colspan, text) {
  return el("tr", {}, [el("td", { colspan, class: "muted", text })]);
}

export function buildActorBadge(log) {
  const actor = describeAuditActor(log);
  return el("span", { class: `actor-badge actor-badge--${actor.tone}`, text: actor.label });
}

export function buildJustificationCell(text) {
  const clean = String(text || "").trim();
  if (!clean) {
    return el("td", { class: "muted", text: "-" });
  }
  return el("td", {}, [
    el("details", { class: "justification-details" }, [
      el("summary", { text: "Ver justificativa" }),
      el("div", { class: "justification-body", text: clean }),
    ]),
  ]);
}

export function buildOrderStepper(status, approvedBy = null) {
  const code = String(status || "").toUpperCase();
  const isApproved = code === "APPROVED" || code === "AUTO_APPROVED";
  const isRejected = code === "REJECTED" || code === "DENIED" || code === "APPROVAL_DENIED";
  const isExpired = code === "EXPIRED";
  const isPending = code.includes("PENDING") || code === "NEEDS_CLARIFICATION";
  const isDirectPolicyRejection = isRejected && !approvedBy;

  let step2Label = "2. Aguardando aprovação";
  let step2Class = isPending ? "step step--active" : "step step--done";
  if (isDirectPolicyRejection) {
    step2Label = "2. Análise de política";
    step2Class = "step";
  }

  let step3Label = "3. Decisão";
  let step3Class = "step";
  if (isApproved) {
    step3Label = "3. Aprovado";
    step3Class = "step step--done";
  } else if (isRejected) {
    step3Label = "3. Rejeitado";
    step3Class = "step step--danger";
  } else if (isExpired) {
    step3Label = "3. Expirado";
    step3Class = "step step--active";
  }

  return el("div", { class: "stepper", "aria-label": "Etapas do pedido" }, [
    el("span", { class: "step step--done", text: "1. Criado" }),
    el("span", { class: "step-sep", "aria-hidden": "true", text: "→" }),
    el("span", { class: step2Class, text: step2Label }),
    el("span", { class: "step-sep", "aria-hidden": "true", text: "→" }),
    el("span", { class: step3Class, text: step3Label }),
  ]);
}
