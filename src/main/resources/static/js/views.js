import { api, getToken, newIdempotencyKey } from "./api.js";
import {
  decodeJwtSession,
  describeApproverRole,
  describeBudgetState,
  describeExpenseType,
  describeInventoryType,
  describeOrderStatus,
  describeRuleTriggered,
} from "./domain.js";

function el(tag, attrs = {}, children = []) {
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

function formatMoney(val) {
  if (val === null || val === undefined || Number.isNaN(Number(val))) return "-";
  return Number(val).toLocaleString("pt-BR", { style: "currency", currency: "BRL" });
}

function formatUsd(val) {
  if (val === null || val === undefined || Number.isNaN(Number(val))) return "-";
  return `$${Number(val).toFixed(6)}`;
}

function formatDateTime(val) {
  if (!val) return "-";
  const ms = Date.parse(val);
  if (Number.isNaN(ms)) return "-";
  return new Date(ms).toLocaleString("pt-BR");
}

function notificationTypeForStatus(status) {
  const code = String(status || "").toUpperCase();
  if (code === "REJECTED" || code === "DENIED" || code === "APPROVAL_DENIED") return "error";
  if (code === "NEEDS_CLARIFICATION") return "warn";
  return "ok";
}

function sessionIdentityNote(session) {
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

function statusBadge(status) {
  const desc = describeOrderStatus(status);
  let cls = "badge";
  if (desc.tone === "ok") cls += " badge-ok";
  else if (desc.tone === "warn") cls += " badge-warn";
  else if (desc.tone === "danger") cls += " badge-danger";
  return el("span", { class: cls, title: desc.code || undefined, text: desc.label });
}

function ruleCell(code) {
  if (!code) return el("td", { class: "muted", text: "-" });
  const desc = describeRuleTriggered(code);
  return el("td", { title: desc.code }, [
    el("span", { text: desc.label }),
    el("span", { class: "code-hint", text: desc.code }),
  ]);
}

function labelWithCode(desc) {
  if (!desc.code) return el("span", { class: "muted", text: "-" });
  return el("span", { title: desc.code }, [
    el("span", { text: desc.label }),
    el("span", { class: "code-hint", text: desc.code }),
  ]);
}

function skeletonLoader() {
  return el("div", { class: "skeleton-list", "aria-busy": "true" }, [
    el("div", { class: "skeleton" }),
    el("div", { class: "skeleton skeleton--short" }),
    el("div", { class: "skeleton" }),
  ]);
}

function unauthorizedEmptyState(err, onOpenSession) {
  const nodes = [
    el("h3", { text: "Sessão necessária (401)" }),
    el("p", {
      text: err?.message || "Conecte um token Bearer JWT válido para visualizar e operar estes dados.",
    }),
  ];
  if (typeof onOpenSession === "function") {
    nodes.push(
      el("button", { type: "button", class: "btn btn-primary", text: "Conectar sessão", onclick: onOpenSession }),
    );
  }
  return el("div", { class: "empty-state" }, nodes);
}

function errorOrAuthBlock(err, onOpenSession) {
  if (err?.status === 401) {
    return unauthorizedEmptyState(err, onOpenSession);
  }
  return el("p", { class: "muted", text: `Erro ao carregar: ${err.message}` });
}

function buildTable(headers, rows) {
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

function emptyRow(colspan, text) {
  return el("tr", {}, [el("td", { colspan, class: "muted", text })]);
}

export async function renderOrdersView(root, notify, onOpenSession, options = {}) {
  const isActive = options.isActive || (() => true);
  root.replaceChildren();
  const session = decodeJwtSession(getToken());
  const derivedRequester = session?.validFormat && session.sub !== "-" ? session.sub : null;
  const derivedDepartment = session?.validFormat && session.departmentId !== "-" ? session.departmentId : null;
  const resultBox = el("div", { class: "card hidden" });
  const detailBox = el("div", { class: "card hidden order-detail-panel" });

  // Direct order form
  const directForm = el("form", {}, [
    sessionIdentityNote(session),
    el("div", { class: "field" }, [
      el("label", { for: "direct-item", text: "Item" }),
      el("input", { id: "direct-item", name: "itemName", required: true, placeholder: "ex: Notebook Dell" }),
    ]),
    el("div", { class: "grid-2" }, [
      el("div", { class: "field" }, [
        el("label", { for: "direct-quantity", text: "Quantidade" }),
        el("input", {
          id: "direct-quantity",
          name: "quantity",
          type: "number",
          min: 1,
          max: 10000,
          value: 1,
          required: true,
        }),
      ]),
      el("div", { class: "field" }, [
        el("label", { for: "direct-supplier", text: "ID Fornecedor (opcional)" }),
        el("input", { id: "direct-supplier", name: "supplierId", type: "number", min: 1 }),
      ]),
    ]),
    el("div", { class: "field" }, [
      el("label", { for: "direct-sla", text: "Prazo máx. entrega (dias, opcional)" }),
      el("input", { id: "direct-sla", name: "maxDeliveryDays", type: "number", min: 1 }),
    ]),
    el("button", { type: "submit", class: "btn btn-primary", text: "Criar pedido direto" }),
  ]);

  let directKey = newIdempotencyKey();
  directForm.addEventListener("input", () => {
    directKey = newIdempotencyKey();
  });
  directForm.addEventListener("submit", async (e) => {
    e.preventDefault();
    const btn = directForm.querySelector("button[type=submit]");
    const originalText = btn.textContent;
    btn.disabled = true;
    btn.textContent = "Enviando...";
    try {
      const fd = new FormData(directForm);
      const body = {
        requester: derivedRequester,
        department: derivedDepartment,
        itemName: String(fd.get("itemName") || "").trim(),
        quantity: Number(fd.get("quantity")),
        supplierId: fd.get("supplierId") ? Number(fd.get("supplierId")) : null,
        maxDeliveryDays: fd.get("maxDeliveryDays") ? Number(fd.get("maxDeliveryDays")) : null,
      };
      const order = await api.createOrder(body, directKey);
      if (!isActive()) return;
      const statusDesc = describeOrderStatus(order.status);
      const ruleDesc = describeRuleTriggered(order.ruleTriggered);
      const bannerType = notificationTypeForStatus(order.status);
      notify(
        order.status === "REJECTED" && order.rejectionReason
          ? `Pedido #${order.id} rejeitado: ${order.rejectionReason}`
          : `Pedido #${order.id} processado (${statusDesc.label}).`,
        bannerType,
        order.status === "REJECTED" ? { ruleTriggered: order.ruleTriggered } : {},
      );
      resultBox.classList.remove("hidden");
      resultBox.replaceChildren(
        el("h2", { text: `Resultado do pedido #${order.id}` }),
        el("p", {}, [
          "Status: ",
          statusBadge(order.status),
          el("span", { class: "num", text: ` · Total: ${formatMoney(order.totalAmount)}` }),
          ` · Regra: ${ruleDesc.label}`,
        ]),
        ruleDesc.code ? el("p", { class: "code-hint", text: `Código: ${ruleDesc.code}` }) : null,
        order.rejectionReason ? el("p", { class: "muted", text: `Motivo: ${order.rejectionReason}` }) : null,
      );
      if (order.status !== "REJECTED") {
        directForm.reset();
      }
      directKey = newIdempotencyKey();
      await loadOrdersTable({ isPostSubmitReload: true });
    } catch (err) {
      if (isActive()) {
        notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
      }
    } finally {
      btn.disabled = false;
      btn.textContent = originalText;
    }
  });

  // Agent order form
  const agentForm = el("form", {}, [
    sessionIdentityNote(session),
    el("div", { class: "field" }, [
      el("label", { for: "agent-message", text: "Pedido em linguagem natural" }),
      el("textarea", {
        id: "agent-message",
        name: "message",
        required: true,
        placeholder: "Ex: Preciso comprar 2 monitores 27 polegadas para o time de engenharia.",
      }),
    ]),
    el("button", { type: "submit", class: "btn btn-primary", text: "Enviar ao agente IA" }),
  ]);

  let agentKey = newIdempotencyKey();
  agentForm.addEventListener("input", () => {
    agentKey = newIdempotencyKey();
  });
  agentForm.addEventListener("submit", async (e) => {
    e.preventDefault();
    const btn = agentForm.querySelector("button[type=submit]");
    const originalText = btn.textContent;
    btn.disabled = true;
    btn.textContent = "Enviando...";
    try {
      const fd = new FormData(agentForm);
      const resp = await api.createAgentOrder(
        {
          requester: derivedRequester,
          message: String(fd.get("message") || "").trim(),
        },
        agentKey,
      );
      if (!isActive()) return;
      const statusDesc = describeOrderStatus(resp.status);
      const ruleDesc = describeRuleTriggered(resp.ruleTriggered);
      const bannerType = notificationTypeForStatus(resp.status);
      notify(
        `Agente respondeu: ${statusDesc.label}.`,
        bannerType,
        bannerType === "error" ? { ruleTriggered: resp.ruleTriggered } : {},
      );
      const titleText =
        resp.purchaseOrderId != null
          ? `Resposta do agente (Pedido #${resp.purchaseOrderId})`
          : "Resposta do agente (Sem pedido gerado)";
      resultBox.classList.remove("hidden");
      resultBox.replaceChildren(
        el("h2", { text: titleText }),
        el("p", {}, [
          "Status: ",
          statusBadge(resp.status),
          el("span", {
            class: "num",
            text: ` · Total: ${formatMoney(resp.totalAmount)} · Tokens: ${(resp.promptTokens || 0) + (resp.completionTokens || 0)} · Custo: ${formatUsd(resp.estimatedCostUsd)}`,
          }),
        ]),
        ruleDesc.code ? el("p", { class: "code-hint", text: `Regra: ${ruleDesc.label} (${ruleDesc.code})` }) : null,
        el("p", { class: "muted", text: resp.justification || "" }),
      );
      if (resp.status !== "REJECTED" && resp.status !== "NEEDS_CLARIFICATION") {
        agentForm.reset();
      }
      agentKey = newIdempotencyKey();
      await loadOrdersTable({ isPostSubmitReload: true });
    } catch (err) {
      if (isActive()) {
        notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
      }
    } finally {
      btn.disabled = false;
      btn.textContent = originalText;
    }
  });

  const formsGrid = el("div", { class: "grid-2" }, [
    el("div", { class: "card" }, [el("h2", { text: "Novo pedido (formulário direto)" }), directForm]),
    el("div", { class: "card" }, [el("h2", { text: "Novo pedido (agente IA)" }), agentForm]),
  ]);

  const listContainer = el("div", { class: "card" });
  let detailSeq = 0;
  let tableSeq = 0;

  function makeDetailCloseBtn() {
    return el("button", {
      type: "button",
      class: "btn-icon",
      "aria-label": "Fechar detalhe do pedido",
      text: "×",
      onclick: () => {
        detailSeq += 1;
        detailBox.classList.add("hidden");
      },
    });
  }

  async function openOrderDetail(orderId) {
    const seq = ++detailSeq;
    const closeBtn = makeDetailCloseBtn();
    detailBox.classList.remove("hidden");
    detailBox.replaceChildren(
      el("div", { class: "card-header" }, [el("h2", { text: `Detalhe do pedido #${orderId}` }), closeBtn]),
      skeletonLoader(),
    );
    closeBtn.focus();
    try {
      const order = await api.getOrder(orderId);
      if (!isActive() || seq !== detailSeq) return;
      const ruleDesc = describeRuleTriggered(order.ruleTriggered);
      const expenseDesc = describeExpenseType(order.expenseType);
      const budgetDesc = describeBudgetState(order.budgetState);
      const reqRoleDesc = describeApproverRole(order.requiredApproverRole);
      const appRoleDesc = describeApproverRole(order.approvedRole);

      const gridItems = [
        ["Solicitante", order.requester || "-"],
        ["Departamento", order.department || "-"],
        ["Item", order.itemName || "-"],
        ["Quantidade", `${order.quantity ?? "-"}`],
        ["Preço unitário", formatMoney(order.unitPrice)],
        ["Valor total", formatMoney(order.totalAmount)],
        ["Classificação", expenseDesc.code ? `${expenseDesc.label} (${expenseDesc.code})` : "-"],
        ["Orçamento", budgetDesc.code ? `${budgetDesc.label} (${budgetDesc.code})` : "-"],
        ["Fornecedor ID", order.supplierId != null ? `#${order.supplierId}` : "-"],
        ["Alçada exigida", reqRoleDesc.code ? `${reqRoleDesc.label} (${reqRoleDesc.code})` : "-"],
        ["Decidido por", order.approvedBy || "-"],
        ["Papel decisor", appRoleDesc.code ? `${appRoleDesc.label} (${appRoleDesc.code})` : "-"],
        ["Regra", ruleDesc.code ? `${ruleDesc.label} (${ruleDesc.code})` : "-"],
        ["Hold expira em", formatDateTime(order.holdExpiresAt)],
        ["Criado em", formatDateTime(order.createdAt)],
        ["Atualizado em", formatDateTime(order.updatedAt)],
      ];

      const loadedCloseBtn = makeDetailCloseBtn();
      detailBox.replaceChildren(
        el("div", { class: "card-header" }, [
          el("div", { class: "order-detail-title-row" }, [
            el("h2", { text: `Detalhe do pedido #${order.id}` }),
            statusBadge(order.status),
          ]),
          loadedCloseBtn,
        ]),
        el(
          "div",
          { class: "detail-grid" },
          gridItems.map(([label, value]) =>
            el("div", {}, [
              el("div", { class: "detail-field-label", text: label }),
              el("div", { class: "detail-field-value num", text: value }),
            ]),
          ),
        ),
        order.rejectionReason
          ? el("p", { class: "muted", text: `Motivo / Observação: ${order.rejectionReason}` })
          : null,
      );
      loadedCloseBtn.focus();
    } catch (err) {
      if (!isActive() || seq !== detailSeq) return;
      const errCloseBtn = makeDetailCloseBtn();
      detailBox.replaceChildren(
        el("div", { class: "card-header" }, [el("h2", { text: `Detalhe do pedido #${orderId}` }), errCloseBtn]),
        errorOrAuthBlock(err, onOpenSession),
      );
      errCloseBtn.focus();
    }
  }

  async function loadOrdersTable({ isPostSubmitReload = false } = {}) {
    const seq = ++tableSeq;
    listContainer.replaceChildren(
      el("div", { class: "card-header" }, [
        el("h2", { text: "Pedidos" }),
        el("button", {
          type: "button",
          class: "btn btn-secondary",
          text: "Atualizar",
          onclick: () => loadOrdersTable(),
        }),
      ]),
      skeletonLoader(),
    );
    try {
      const orders = await api.listOrders();
      if (!isActive() || seq !== tableSeq) return;
      if (typeof options.onPendingCountChange === "function") {
        const pendingCount = orders.filter((o) => String(o.status || "").includes("PENDING")).length;
        options.onPendingCountChange(pendingCount);
      }
      const rows = orders.length
        ? orders.map((o) =>
            el("tr", {}, [
              el("td", { class: "mono num", text: `#${o.id}` }),
              el("td", { text: o.itemName || "-" }),
              el("td", { class: "num", text: `${o.quantity ?? "-"}` }),
              el("td", { class: "num", text: formatMoney(o.totalAmount) }),
              el("td", { text: o.department || "-" }),
              el("td", {}, [statusBadge(o.status)]),
              ruleCell(o.ruleTriggered),
              el("td", {}, [
                el("button", {
                  type: "button",
                  class: "btn btn-secondary",
                  text: "Ver detalhe",
                  onclick: () => openOrderDetail(o.id),
                }),
              ]),
            ]),
          )
        : [emptyRow(8, "Nenhum pedido encontrado.")];
      listContainer.replaceChildren(
        el("div", { class: "card-header" }, [
          el("h2", { text: `Pedidos (${orders.length})` }),
          el("button", {
            type: "button",
            class: "btn btn-secondary",
            text: "Atualizar",
            onclick: () => loadOrdersTable(),
          }),
        ]),
        buildTable(["ID", "Item", "Qtd", "Total", "Depto", "Status", "Regra", "Ações"], rows),
      );
    } catch (err) {
      if (!isActive() || seq !== tableSeq) return;
      if (typeof options.onPendingCountChange === "function") {
        options.onPendingCountChange(0);
      }
      if (isPostSubmitReload) {
        notify(`Pedido processado, mas falhou ao atualizar a lista: ${err.message}`, "warn");
      }
      listContainer.replaceChildren(
        el("div", { class: "card-header" }, [
          el("h2", { text: "Pedidos" }),
          el("button", {
            type: "button",
            class: "btn btn-secondary",
            text: "Atualizar",
            onclick: () => loadOrdersTable(),
          }),
        ]),
        errorOrAuthBlock(err, onOpenSession),
      );
    }
  }

  root.append(formsGrid, resultBox, detailBox, listContainer);
  await loadOrdersTable();
}

const REJECTION_QUICK_CHIPS = ["Fora do orçamento", "Usar alternativa homologada", "Falta justificativa"];

const APPROVER_ROLE_RANK_UX = {
  IT_MANAGER: 1,
  IT_DIRECTOR: 2,
};

function isSameUser(a, b) {
  const left = String(a || "").trim();
  const right = String(b || "").trim();
  if (!left || !right || left === "-" || right === "-") return false;
  return left.toLowerCase() === right.toLowerCase();
}

function formatHoldCountdown(holdExpiresAt) {
  if (!holdExpiresAt) return null;
  const expiresMs = Date.parse(holdExpiresAt);
  if (Number.isNaN(expiresMs)) return null;
  const absoluteLabel = new Date(expiresMs).toLocaleString("pt-BR");
  const diffMs = expiresMs - Date.now();
  if (diffMs <= 0) {
    return { label: "Reserva expirada", tone: "danger", expired: true, absoluteLabel };
  }
  const totalMinutes = Math.floor(diffMs / 60000);
  const days = Math.floor(totalMinutes / (60 * 24));
  const hours = Math.floor((totalMinutes % (60 * 24)) / 60);
  const minutes = totalMinutes % 60;
  if (days >= 1) {
    return { label: `Hold expira em ${days}d ${hours}h`, tone: "ok", expired: false, absoluteLabel };
  }
  if (hours >= 6) {
    return { label: `Hold expira em ${hours}h ${minutes}m`, tone: "warn", expired: false, absoluteLabel };
  }
  return { label: `Hold expira em ${hours}h ${minutes}m`, tone: "danger", expired: false, absoluteLabel };
}

function getApprovalWarnings(order, session) {
  const warnings = [];
  const countdown = formatHoldCountdown(order.holdExpiresAt);
  if (countdown?.expired) {
    warnings.push({
      tone: "danger",
      text: "Reserva expirada: confirmar aprovação ou rejeição retornará erro 409 até a liberação automática do orçamento.",
    });
  }
  if (!session?.validFormat) return warnings;
  if (isSameUser(session.sub, order.requester)) {
    warnings.push({
      tone: "danger",
      text: "Aviso prévio de SoD: você é o solicitante deste pedido (autoaprovação bloqueada no servidor).",
    });
  }
  const reqRole = order.requiredApproverRole;
  const userRole = session.role;
  const reqRank = reqRole ? APPROVER_ROLE_RANK_UX[reqRole] : undefined;
  if (reqRank !== undefined && userRole && userRole !== "-") {
    const userRank = APPROVER_ROLE_RANK_UX[userRole] ?? 0;
    if (reqRank > userRank) {
      warnings.push({
        tone: "warn",
        text: `Aviso prévio de alçada: este pedido exige ${describeApproverRole(reqRole).label} (${reqRole}) e sua sessão exibe ${describeApproverRole(userRole).label} (${userRole}).`,
      });
    }
  }
  return warnings;
}

let activeApprovalsKeyHandler = null;
let activeApprovalsTimer = null;

export function cleanupApprovalsListeners() {
  if (activeApprovalsKeyHandler) {
    document.removeEventListener("keydown", activeApprovalsKeyHandler);
    activeApprovalsKeyHandler = null;
  }
  if (activeApprovalsTimer) {
    clearInterval(activeApprovalsTimer);
    activeApprovalsTimer = null;
  }
}

export async function renderApprovalsView(root, notify, onOpenSession, options = {}) {
  const isActive = options.isActive || (() => true);
  cleanupApprovalsListeners();

  root.replaceChildren();
  const wrapper = el("div", { id: "approvals-inbox" });
  root.append(wrapper);

  let pending = [];
  let selectedId = null;
  let decisionMode = null; // null | "approve" | "reject"
  let reasonDraft = "";
  let inlineError = "";
  let submitting = false;

  function notifyPendingCount(count) {
    if (typeof options.onPendingCountChange === "function") {
      options.onPendingCountChange(count);
    }
  }

  function getSelectedIndex() {
    if (!pending.length) return -1;
    const idx = pending.findIndex((o) => o.id === selectedId);
    return Math.max(idx, 0);
  }

  function getSelectedOrder() {
    const idx = getSelectedIndex();
    return idx >= 0 ? pending[idx] : null;
  }

  function selectOrder(orderId, { scrollIntoView = false } = {}) {
    if (selectedId === orderId) return;
    selectedId = orderId;
    decisionMode = null;
    reasonDraft = "";
    inlineError = "";
    renderInbox();
    if (scrollIntoView) {
      const target = wrapper.querySelector(`[data-order-id="${orderId}"]`);
      if (target && typeof target.scrollIntoView === "function") {
        target.scrollIntoView({ block: "nearest" });
      }
    }
  }

  function openDecision(mode) {
    if (!getSelectedOrder() || submitting) return;
    decisionMode = mode;
    reasonDraft = "";
    inlineError = "";
    renderInbox();
    const input = wrapper.querySelector(mode === "reject" ? "#inline-reject-reason" : "#inline-approve-reason");
    if (input) input.focus();
  }

  function cancelDecision() {
    decisionMode = null;
    reasonDraft = "";
    inlineError = "";
    renderInbox();
  }

  function refreshCountdowns() {
    if (!document.body.contains(wrapper)) {
      cleanupApprovalsListeners();
      return;
    }
    const nodes = wrapper.querySelectorAll("[data-hold-expires-at]");
    for (const node of nodes) {
      const countdown = formatHoldCountdown(node.getAttribute("data-hold-expires-at"));
      if (!countdown) continue;
      node.textContent = countdown.label;
      node.className = `badge badge-${countdown.tone}`;
      node.title = `Expira em ${countdown.absoluteLabel}`;
    }
  }

  async function submitDecision(approved) {
    const order = getSelectedOrder();
    if (!order || submitting) return;
    const cleanReason = reasonDraft.trim();
    if (!approved && !cleanReason) {
      inlineError = "Informe ou selecione um motivo para rejeitar o pedido.";
      renderInbox();
      const input = wrapper.querySelector("#inline-reject-reason");
      if (input) input.focus();
      return;
    }
    submitting = true;
    inlineError = "";
    renderInbox();
    let succeeded = false;
    try {
      const updated = await api.decideApproval(order.id, { approved, reason: cleanReason });
      if (!isActive()) return;
      const statusDesc = describeOrderStatus(updated.status);
      notify(`Pedido #${order.id} atualizado para ${statusDesc.label}.`, "ok");
      decisionMode = null;
      reasonDraft = "";
      submitting = false;
      succeeded = true;
      await load();
    } catch (err) {
      if (!isActive()) return;
      notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
    } finally {
      if (!succeeded && isActive()) {
        submitting = false;
        renderInbox();
        const activeInput = wrapper.querySelector(
          decisionMode === "reject" ? "#inline-reject-reason" : "#inline-approve-reason",
        );
        if (activeInput) activeInput.focus();
      }
    }
  }

  function buildListPane(session) {
    const items = pending.map((o) => {
      const isSelected = o.id === selectedId;
      const countdown = formatHoldCountdown(o.holdExpiresAt);
      const isSod = session?.validFormat && isSameUser(session.sub, o.requester);
      const badges = [];
      if (countdown) {
        badges.push(
          el("span", {
            class: `badge badge-${countdown.tone}`,
            "data-hold-expires-at": o.holdExpiresAt,
            title: `Expira em ${countdown.absoluteLabel}`,
            text: countdown.label,
          }),
        );
      }
      if (isSod) {
        badges.push(el("span", { class: "badge badge-danger", text: "SoD" }));
      }
      if (o.expenseType) {
        badges.push(el("span", { class: "badge", text: describeExpenseType(o.expenseType).code }));
      }
      return el(
        "button",
        {
          type: "button",
          id: `approval-option-${o.id}`,
          class: "approval-item",
          role: "option",
          "data-order-id": o.id,
          "aria-selected": isSelected ? "true" : "false",
          onclick: () => selectOrder(o.id),
        },
        [
          el("div", { class: "approval-item-top" }, [
            el("span", { class: "mono muted", text: `#${o.id}` }),
            el("span", { class: "num", text: formatMoney(o.totalAmount) }),
          ]),
          el("div", { class: "approval-item-title", text: o.itemName || "-" }),
          el("div", { class: "approval-item-meta" }, [
            el("span", { text: o.requester || "-" }),
            el("span", { text: describeApproverRole(o.requiredApproverRole).label }),
          ]),
          badges.length ? el("div", { class: "approval-item-badges" }, badges) : null,
        ],
      );
    });
    return el("div", { class: "approvals-list", role: "listbox", "aria-label": "Fila de aprovações pendentes" }, items);
  }

  function buildDetailPane(order, session) {
    const countdown = formatHoldCountdown(order.holdExpiresAt);
    const warnings = getApprovalWarnings(order, session);
    const ruleDesc = describeRuleTriggered(order.ruleTriggered);
    const expenseDesc = describeExpenseType(order.expenseType);
    const roleDesc = describeApproverRole(order.requiredApproverRole);

    const headerBadges = [statusBadge(order.status)];
    if (order.expenseType) {
      headerBadges.push(el("span", { class: "badge", title: expenseDesc.code, text: expenseDesc.label }));
    }
    if (countdown) {
      headerBadges.push(
        el("span", {
          class: `badge badge-${countdown.tone}`,
          "data-hold-expires-at": order.holdExpiresAt,
          title: `Expira em ${countdown.absoluteLabel}`,
          text: countdown.label,
        }),
      );
    }

    const stepper = el("div", { class: "stepper", "aria-label": "Etapas do pedido" }, [
      el("span", { class: "step step--done", text: "1. Criado" }),
      el("span", { class: "step-sep", "aria-hidden": "true", text: "→" }),
      el("span", { class: "step step--active", text: "2. Aguardando aprovação" }),
      el("span", { class: "step-sep", "aria-hidden": "true", text: "→" }),
      el("span", { class: "step", text: "3. Decisão" }),
    ]);

    const summaryFields = [
      el("div", {}, [
        el("div", { class: "detail-field-label", text: "Valor total" }),
        el("div", { class: "detail-field-value num", text: formatMoney(order.totalAmount) }),
      ]),
      el("div", {}, [
        el("div", { class: "detail-field-label", text: "Solicitante" }),
        el("div", { class: "detail-field-value", text: order.requester || "-" }),
      ]),
      el("div", {}, [
        el("div", { class: "detail-field-label", text: "Departamento" }),
        el("div", { class: "detail-field-value", text: order.department || "-" }),
      ]),
      el("div", {}, [
        el("div", { class: "detail-field-label", text: "Alçada exigida" }),
        el("div", { class: "detail-field-value" }, [labelWithCode(roleDesc)]),
      ]),
      el("div", {}, [
        el("div", { class: "detail-field-label", text: "Regra acionada" }),
        el("div", { class: "detail-field-value" }, [
          el("span", { text: ruleDesc.label }),
          ruleDesc.code ? el("span", { class: "code-hint", text: ruleDesc.code }) : null,
        ]),
      ]),
      el("div", {}, [
        el("div", { class: "detail-field-label", text: "Quantidade" }),
        el("div", { class: "detail-field-value num", text: `${order.quantity ?? "-"}` }),
      ]),
    ];
    if (countdown) {
      summaryFields.push(
        el("div", {}, [
          el("div", { class: "detail-field-label", text: "Expira em" }),
          el("div", { class: "detail-field-value num", text: countdown.absoluteLabel }),
        ]),
      );
    }
    const summaryGrid = el("div", { class: "detail-grid" }, summaryFields);

    const warningNodes = warnings.map((w) => el("div", { class: `callout callout--${w.tone}`, text: w.text }));

    let actionArea;
    if (decisionMode === "approve") {
      const input = el("textarea", {
        id: "inline-approve-reason",
        rows: 2,
        placeholder: "Justificativa opcional para aprovação...",
      });
      input.value = reasonDraft;
      input.addEventListener("input", (e) => {
        reasonDraft = e.target.value;
      });
      actionArea = el("div", { class: "inline-decision-box" }, [
        el("h3", { text: "Confirmar aprovação inline" }),
        el("div", { class: "field" }, [
          el("label", { for: "inline-approve-reason", text: "Justificativa (opcional)" }),
          input,
        ]),
        el("div", { class: "actions" }, [
          el("button", {
            type: "button",
            class: "btn btn-ok",
            disabled: submitting ? "disabled" : null,
            text: submitting ? "Enviando..." : "Confirmar aprovação",
            onclick: () => submitDecision(true),
          }),
          el("button", {
            type: "button",
            class: "btn btn-secondary",
            disabled: submitting ? "disabled" : null,
            text: "Cancelar",
            onclick: cancelDecision,
          }),
        ]),
      ]);
    } else if (decisionMode === "reject") {
      const textarea = el("textarea", {
        id: "inline-reject-reason",
        rows: 2,
        placeholder: "Descreva o motivo da rejeição...",
      });
      textarea.value = reasonDraft;
      textarea.addEventListener("input", (e) => {
        reasonDraft = e.target.value;
        const chipNodes = wrapper.querySelectorAll(".chip-btn");
        for (const btn of chipNodes) {
          btn.classList.toggle("active", btn.textContent === reasonDraft);
        }
        if (inlineError && reasonDraft.trim()) {
          inlineError = "";
          const errNode = wrapper.querySelector(".inline-error");
          if (errNode) errNode.remove();
        }
      });

      const chips = el(
        "div",
        { class: "chip-row", "aria-label": "Motivos rápidos de rejeição" },
        REJECTION_QUICK_CHIPS.map((chipText) =>
          el("button", {
            type: "button",
            class: `chip-btn${reasonDraft === chipText ? " active" : ""}`,
            text: chipText,
            onclick: () => {
              reasonDraft = chipText;
              textarea.value = chipText;
              const chipNodes = wrapper.querySelectorAll(".chip-btn");
              for (const btn of chipNodes) {
                btn.classList.toggle("active", btn.textContent === chipText);
              }
              if (inlineError) {
                inlineError = "";
                const errNode = wrapper.querySelector(".inline-error");
                if (errNode) errNode.remove();
              }
              textarea.focus();
            },
          }),
        ),
      );

      actionArea = el("div", { class: "inline-decision-box" }, [
        el("h3", { text: "Rejeitar pedido" }),
        chips,
        el("div", { class: "field" }, [
          el("label", { for: "inline-reject-reason", text: "Motivo da rejeição" }),
          textarea,
        ]),
        inlineError ? el("p", { class: "inline-error", role: "alert", text: inlineError }) : null,
        el("div", { class: "actions" }, [
          el("button", {
            type: "button",
            class: "btn btn-danger",
            disabled: submitting ? "disabled" : null,
            text: submitting ? "Enviando..." : "Confirmar rejeição",
            onclick: () => submitDecision(false),
          }),
          el("button", {
            type: "button",
            class: "btn btn-secondary",
            disabled: submitting ? "disabled" : null,
            text: "Cancelar",
            onclick: cancelDecision,
          }),
        ]),
      ]);
    } else {
      actionArea = el("div", { class: "actions" }, [
        el("button", {
          type: "button",
          class: "btn btn-ok",
          text: "Aprovar",
          onclick: () => openDecision("approve"),
        }),
        el("button", {
          type: "button",
          class: "btn btn-danger",
          text: "Rejeitar",
          onclick: () => openDecision("reject"),
        }),
      ]);
    }

    const shortcuts = el("div", { class: "shortcuts-hint" }, [
      el("span", {}, [el("kbd", { text: "J" }), " / ", el("kbd", { text: "K" }), " ou ↑/↓ navegar"]),
      el("span", {}, [el("kbd", { text: "A" }), " aprovar"]),
      el("span", {}, [el("kbd", { text: "R" }), " rejeitar"]),
      el("span", {}, [el("kbd", { text: "Esc" }), " cancelar"]),
    ]);

    return el("div", { class: "approvals-detail" }, [
      el("div", { class: "detail-header" }, [
        el("div", {}, [
          el("div", { class: "mono muted", text: `Pedido #${order.id}` }),
          el("h3", { class: "detail-title", text: order.itemName || "-" }),
        ]),
        el("div", { class: "detail-badges" }, headerBadges),
      ]),
      stepper,
      ...warningNodes,
      summaryGrid,
      actionArea,
      shortcuts,
    ]);
  }

  function renderInbox() {
    const session = decodeJwtSession(getToken());
    const header = el("div", { class: "card-header" }, [
      el("h2", { text: `Aprovações pendentes (${pending.length})` }),
      el("button", { type: "button", class: "btn btn-secondary", text: "Atualizar", onclick: load }),
    ]);

    if (!pending.length) {
      wrapper.replaceChildren(
        el("div", { class: "card" }, [
          header,
          el("div", { class: "empty-state" }, [
            el("h3", { text: "Fila limpa" }),
            el("p", { text: "Nenhum pedido aguardando aprovação humana." }),
          ]),
        ]),
      );
      return;
    }

    const current = getSelectedOrder();
    selectedId = current.id;

    wrapper.replaceChildren(
      el("div", { class: "card" }, [header]),
      el("div", { class: "approvals-shell" }, [buildListPane(session), buildDetailPane(current, session)]),
    );
  }

  async function load() {
    wrapper.replaceChildren(
      el("div", { class: "card" }, [el("h2", { text: "Aprovações pendentes" }), skeletonLoader()]),
    );
    try {
      const orders = await api.listOrders();
      if (!isActive()) return;
      pending = orders.filter((o) => String(o.status || "").includes("PENDING"));
      notifyPendingCount(pending.length);
      if (!pending.some((o) => o.id === selectedId)) {
        selectedId = pending.length ? pending[0].id : null;
      }
      renderInbox();
    } catch (err) {
      if (!isActive()) return;
      notifyPendingCount(0);
      wrapper.replaceChildren(
        el("div", { class: "card" }, [
          el("div", { class: "card-header" }, [
            el("h2", { text: "Aprovações pendentes" }),
            el("button", { type: "button", class: "btn btn-secondary", text: "Atualizar", onclick: load }),
          ]),
          errorOrAuthBlock(err, onOpenSession),
        ]),
      );
    }
  }

  activeApprovalsKeyHandler = (event) => {
    if (!document.body.contains(wrapper)) {
      cleanupApprovalsListeners();
      return;
    }
    const dialog = document.getElementById("session-dialog");
    if (dialog?.open) return;
    if (event.ctrlKey || event.metaKey || event.altKey) return;

    const tag = event.target?.tagName;
    if (tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT" || event.target?.isContentEditable) {
      if (event.key === "Escape" && decisionMode) {
        event.preventDefault();
        cancelDecision();
      }
      return;
    }
    if (!pending.length) return;
    const key = event.key.toLowerCase();
    if (key === "j" || event.key === "ArrowDown") {
      event.preventDefault();
      const idx = getSelectedIndex();
      const next = pending[(idx + 1) % pending.length];
      selectOrder(next.id, { scrollIntoView: true });
    } else if (key === "k" || event.key === "ArrowUp") {
      event.preventDefault();
      const idx = getSelectedIndex();
      const prev = pending[(idx - 1 + pending.length) % pending.length];
      selectOrder(prev.id, { scrollIntoView: true });
    } else if (key === "a") {
      event.preventDefault();
      openDecision("approve");
    } else if (key === "r") {
      event.preventDefault();
      openDecision("reject");
    } else if (event.key === "Escape" && decisionMode) {
      event.preventDefault();
      cancelDecision();
    }
  };
  document.addEventListener("keydown", activeApprovalsKeyHandler);
  activeApprovalsTimer = setInterval(refreshCountdowns, 30_000);

  await load();
}

export async function renderResourcesView(root, _notify, onOpenSession, options = {}) {
  const isActive = options.isActive || (() => true);
  root.replaceChildren();
  const budgetsCard = el("div", { class: "card" });
  const inventoryCard = el("div", { class: "card" });
  root.append(budgetsCard, inventoryCard);
  let resourcesSeq = 0;

  async function loadAll() {
    const seq = ++resourcesSeq;
    const session = decodeJwtSession(getToken());
    const department = session?.validFormat && session.departmentId !== "-" ? session.departmentId : undefined;
    budgetsCard.replaceChildren(
      el("div", { class: "card-header" }, [
        el("h2", { text: "Orçamento" }),
        el("button", { type: "button", class: "btn btn-secondary", text: "Atualizar", onclick: loadAll }),
      ]),
      skeletonLoader(),
    );
    inventoryCard.replaceChildren(
      el("div", { class: "card-header" }, [
        el("h2", { text: "Estoque interno" }),
        el("button", { type: "button", class: "btn btn-secondary", text: "Atualizar", onclick: loadAll }),
      ]),
      skeletonLoader(),
    );

    const [budgetsRes, invRes] = await Promise.allSettled([api.listBudgets(department), api.listInventory()]);
    if (!isActive() || seq !== resourcesSeq) return;

    if (budgetsRes.status === "fulfilled") {
      const items = budgetsRes.value;
      const rows = items.length
        ? items.map((b) =>
            el("tr", {}, [
              el("td", { text: b.department }),
              el("td", {}, [labelWithCode(describeExpenseType(b.expenseType))]),
              el("td", { class: "num", text: formatMoney(b.totalBudget) }),
              el("td", { class: "num", text: formatMoney(b.reservedBudget) }),
              el("td", { class: "num", text: formatMoney(b.spentBudget) }),
              el("td", { class: "num", text: formatMoney(b.availableBudget) }),
            ]),
          )
        : [emptyRow(6, "Nenhum orçamento cadastrado.")];
      budgetsCard.replaceChildren(
        el("div", { class: "card-header" }, [
          el("h2", { text: `Orçamento (${items.length})` }),
          el("button", { type: "button", class: "btn btn-secondary", text: "Atualizar", onclick: loadAll }),
        ]),
        buildTable(["Departamento", "Tipo", "Total", "Reservado", "Gasto", "Disponível"], rows),
      );
    } else {
      budgetsCard.replaceChildren(
        el("div", { class: "card-header" }, [
          el("h2", { text: "Orçamento" }),
          el("button", { type: "button", class: "btn btn-secondary", text: "Atualizar", onclick: loadAll }),
        ]),
        errorOrAuthBlock(budgetsRes.reason, onOpenSession),
      );
    }

    if (invRes.status === "fulfilled") {
      const items = invRes.value;
      const rows = items.length
        ? items.map((i) =>
            el("tr", {}, [
              el("td", { class: "mono num", text: `#${i.id}` }),
              el("td", { text: i.capabilityKey || "-" }),
              el("td", {}, [labelWithCode(describeInventoryType(i.inventoryType))]),
              el("td", { class: "num", text: `${i.availableQuantity ?? 0}` }),
              el("td", { class: "muted", text: i.sourceReference || "-" }),
            ]),
          )
        : [emptyRow(5, "Nenhum item em estoque interno.")];
      inventoryCard.replaceChildren(
        el("div", { class: "card-header" }, [
          el("h2", { text: `Estoque interno (${items.length})` }),
          el("button", { type: "button", class: "btn btn-secondary", text: "Atualizar", onclick: loadAll }),
        ]),
        buildTable(["ID", "Chave", "Tipo", "Qtd disponível", "Origem"], rows),
      );
    } else {
      inventoryCard.replaceChildren(
        el("div", { class: "card-header" }, [
          el("h2", { text: "Estoque interno" }),
          el("button", { type: "button", class: "btn btn-secondary", text: "Atualizar", onclick: loadAll }),
        ]),
        errorOrAuthBlock(invRes.reason, onOpenSession),
      );
    }
  }

  await loadAll();
}

export async function renderAuditView(root, notify, onOpenSession, options = {}) {
  const isActive = options.isActive || (() => true);
  root.replaceChildren();

  let currentOrderId = "";
  let auditSeq = 0;
  const titleEl = el("h2", { text: "Trilha de auditoria" });
  const filterInput = el("input", {
    type: "number",
    min: 1,
    step: 1,
    class: "audit-filter-input",
    placeholder: "Filtrar por ID do pedido",
    "aria-label": "Filtrar por ID do pedido",
  });
  const filterForm = el("form", { class: "audit-filter-form" }, [
    filterInput,
    el("button", { type: "submit", class: "btn btn-secondary", text: "Filtrar" }),
    el("button", {
      type: "button",
      class: "btn btn-secondary",
      text: "Limpar",
      onclick: () => {
        filterInput.value = "";
        currentOrderId = "";
        load("");
      },
    }),
    el("button", {
      type: "button",
      class: "btn btn-secondary",
      text: "Atualizar",
      onclick: () => load(currentOrderId),
    }),
  ]);
  filterForm.addEventListener("submit", (e) => {
    e.preventDefault();
    const raw = filterInput.value.trim();
    if (!raw) {
      currentOrderId = "";
      load("");
      return;
    }
    if (!/^[1-9]\d*$/.test(raw)) {
      notify("Informe um ID de pedido inteiro positivo.", "error");
      filterInput.focus();
      return;
    }
    currentOrderId = raw;
    load(currentOrderId);
  });

  const bodyContainer = el("div", {});
  const card = el("div", { class: "card" }, [
    el("div", { class: "card-header" }, [titleEl, filterForm]),
    bodyContainer,
  ]);
  root.append(card);

  async function load(orderId = "") {
    const seq = ++auditSeq;
    titleEl.textContent = "Trilha de auditoria";
    bodyContainer.replaceChildren(skeletonLoader());
    try {
      const logs = orderId ? await api.listOrderAudit(orderId) : await api.listAudit();
      if (!isActive() || seq !== auditSeq) return;
      titleEl.textContent = `Trilha de auditoria (${logs.length})`;
      const rows = logs.length
        ? logs.map((l) =>
            el("tr", {}, [
              el("td", { class: "mono num", text: `#${l.id}` }),
              el("td", { class: "mono num", text: l.purchaseOrderId ? `#${l.purchaseOrderId}` : "-" }),
              el("td", { class: "num", text: formatDateTime(l.createdAt) }),
              el("td", { text: l.requester || "-" }),
              el("td", {}, [statusBadge(l.decision)]),
              ruleCell(l.ruleTriggered),
              el("td", { class: "muted", text: l.agentJustification || "-" }),
              el("td", { class: "num", text: `${(l.promptTokens || 0) + (l.completionTokens || 0)}` }),
              el("td", { class: "mono num", text: l.estimatedCostUsd != null ? formatUsd(l.estimatedCostUsd) : "-" }),
            ]),
          )
        : [emptyRow(9, "Nenhum registro de auditoria encontrado.")];
      bodyContainer.replaceChildren(
        buildTable(
          ["ID", "Pedido", "Data/Hora", "Solicitante", "Decisão", "Regra", "Justificativa", "Tokens", "Custo (USD)"],
          rows,
        ),
      );
    } catch (err) {
      if (!isActive() || seq !== auditSeq) return;
      if (err?.status !== 401) {
        notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
      }
      bodyContainer.replaceChildren(errorOrAuthBlock(err, onOpenSession));
    }
  }

  await load();
}
