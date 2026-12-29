import { api, getToken } from "../api.js";
import {
  decodeJwtSession,
  describeApproverRole,
  describeExpenseType,
  describeOrderStatus,
  describeRuleTriggered,
} from "../domain.js";
import {
  DT_FORMATTER,
  el,
  errorOrAuthBlock,
  formatMoney,
  labelWithCode,
  skeletonLoader,
  statusBadge,
} from "../ui/dom.js";

const PENDING_APPROVALS_LIMIT = 200;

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
  const absoluteLabel = DT_FORMATTER.format(new Date(expiresMs));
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
  let truncated = false;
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

    const stepper = el("div", { class: "approval-stepper", "aria-label": "Etapas do pedido" }, [
      el("span", { class: "approval-step approval-step--done" }, [
        el("span", { class: "approval-step-dot", "aria-hidden": "true", text: "✓" }),
        document.createTextNode("Criado"),
      ]),
      el("span", { class: "approval-step-line approval-step-line--done", "aria-hidden": "true" }),
      el("span", { class: "approval-step approval-step--active" }, [
        el("span", { class: "approval-step-dot", "aria-hidden": "true", text: "2" }),
        document.createTextNode("Aguardando aprovação"),
      ]),
      el("span", { class: "approval-step-line", "aria-hidden": "true" }),
      el("span", { class: "approval-step" }, [
        el("span", { class: "approval-step-dot", "aria-hidden": "true", text: "3" }),
        document.createTextNode("Decisão"),
      ]),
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

    const warningNodes = warnings.map((w) =>
      el("div", { class: `notice-bar notice-bar--${w.tone}`, role: "note", text: w.text }),
    );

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
      actionArea = el("div", { class: "inbox-sticky-bar" }, [
        el("div", { class: "shortcuts-hint" }, [
          el("span", {}, [el("kbd", { text: "J" }), "/", el("kbd", { text: "K" }), " navegar"]),
          el("span", {}, [el("kbd", { text: "A" }), " aprovar"]),
          el("span", {}, [el("kbd", { text: "R" }), " rejeitar"]),
          el("span", {}, [el("kbd", { text: "Esc" }), " cancelar"]),
        ]),
        el("div", { class: "actions" }, [
          el("button", {
            type: "button",
            class: "btn btn-danger-outline",
            text: "Rejeitar",
            onclick: () => openDecision("reject"),
          }),
          el("button", {
            type: "button",
            class: "btn btn-primary",
            text: "Aprovar solicitação",
            onclick: () => openDecision("approve"),
          }),
        ]),
      ]);
    }

    return el("div", { class: "approvals-detail" }, [
      el("div", { class: "approvals-detail-body" }, [
        el("div", { class: "detail-header" }, [
          el("div", { class: "detail-header-main" }, [
            el("div", { class: "detail-header-meta" }, [
              el("span", { class: "mono muted tabular-nums", text: `Pedido #${order.id}` }),
              ...headerBadges,
            ]),
            el("h3", { class: "detail-title", text: order.itemName || "-" }),
          ]),
          el("div", { class: "detail-hero-total tabular-nums", text: formatMoney(order.totalAmount) }),
        ]),
        stepper,
        ...warningNodes,
        summaryGrid,
        decisionMode ? actionArea : null,
      ]),
      decisionMode ? null : actionArea,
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

    const truncationNotice = truncated
      ? el("p", {
          class: "muted",
          role: "status",
          text: `Exibindo os ${PENDING_APPROVALS_LIMIT} pedidos pendentes mais recentes. Há mais pendências na fila.`,
        })
      : null;

    wrapper.replaceChildren(
      el("div", { class: "card" }, [header, truncationNotice]),
      el("div", { class: "approvals-shell" }, [buildListPane(session), buildDetailPane(current, session)]),
    );
  }

  async function load() {
    wrapper.replaceChildren(
      el("div", { class: "card" }, [el("h2", { text: "Aprovações pendentes" }), skeletonLoader()]),
    );
    try {
      const orders = await api.listOrders({
        status: "PENDING_APPROVAL",
        limit: PENDING_APPROVALS_LIMIT,
      });
      if (!isActive()) return;
      const rawRows = Array.isArray(orders) ? orders : [];
      truncated = rawRows.length >= PENDING_APPROVALS_LIMIT;
      pending = rawRows.filter((o) => String(o.status || "").includes("PENDING"));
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
    if (document.querySelector("dialog[open]")) return;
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
