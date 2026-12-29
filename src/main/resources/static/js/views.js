import { AGENT_CONVERSATION_STORAGE_KEY, api, getToken, newIdempotencyKey } from "./api.js";
import {
  computeBudgetSegments,
  decodeJwtSession,
  describeAgentResponseMode,
  describeApproverRole,
  describeAuditActor,
  describeBillingCycle,
  describeBudgetState,
  describeCatalogInclusionStatus,
  describeDataClassification,
  describeExpenseType,
  describeInventoryType,
  describeItemCategory,
  describeOrderStatus,
  describeRuleTriggered,
  describeSupplierStatus,
  isMasterDataAdminSession,
} from "./domain.js";

const ORDERS_DEFAULT_LIMIT = 100;
const PENDING_APPROVALS_LIMIT = 200;
const SEARCH_DEBOUNCE_MS = 150;
const BRL_FORMATTER = new Intl.NumberFormat("pt-BR", { style: "currency", currency: "BRL" });
const DT_FORMATTER = new Intl.DateTimeFormat("pt-BR", { dateStyle: "short", timeStyle: "medium" });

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
  return BRL_FORMATTER.format(Number(val));
}

function formatUsd(val) {
  if (val === null || val === undefined || Number.isNaN(Number(val))) return "-";
  return `$${Number(val).toFixed(6)}`;
}

function formatDateTime(val) {
  if (!val) return "-";
  const ms = Date.parse(val);
  if (Number.isNaN(ms)) return "-";
  return DT_FORMATTER.format(new Date(ms));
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

function buildActorBadge(log) {
  const actor = describeAuditActor(log);
  return el("span", { class: `actor-badge actor-badge--${actor.tone}`, text: actor.label });
}

function buildJustificationCell(text) {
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

function buildOrderStepper(status, approvedBy = null) {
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

const AGENT_EXAMPLE_CHIPS = [
  {
    label: "Estoque interno",
    prompt: "Preciso de 1 Monitor 27 polegadas para o time de TI (verificar estoque interno antes de comprar).",
  },
  {
    label: "Shadow IT",
    prompt: "Quero contratar Trello pago para o squad de projetos.",
  },
  {
    label: "3 cotações",
    prompt: "Preciso comprar 1 Notebook Dell corporativo comparando as 3 melhores cotações.",
  },
  {
    label: "InfoSec",
    prompt: "Solicito 1 licença anual de ferramenta SaaS com dados confidenciais validando InfoSec e DPA.",
  },
];

const STALE_PREVIEW_RULES = new Set([
  "PREVIEW_PRICE_CHANGED",
  "PREVIEW_SUPPLIER_CHANGED",
  "PREVIEW_EXPENSE_TYPE_CHANGED",
  "PREVIEW_DELIVERY_CHANGED",
  "PREVIEW_STATUS_CHANGED",
  "PREVIEW_APPROVER_CHANGED",
  "STALE_CONFIRMATION_PREVIEW",
]);

let activeOrdersKeyHandler = null;
let activeOrdersStreamAbort = null;
let activeOrdersSearchTimer = null;
let activeSuppliersSearchTimer = null;

export function cleanupOrdersListeners() {
  if (activeOrdersSearchTimer) {
    clearTimeout(activeOrdersSearchTimer);
    activeOrdersSearchTimer = null;
  }
  if (activeOrdersKeyHandler) {
    document.removeEventListener("keydown", activeOrdersKeyHandler);
    activeOrdersKeyHandler = null;
  }
  if (activeOrdersStreamAbort) {
    activeOrdersStreamAbort();
    activeOrdersStreamAbort = null;
  }
}

export function cleanupSuppliersListeners() {
  if (activeSuppliersSearchTimer) {
    clearTimeout(activeSuppliersSearchTimer);
    activeSuppliersSearchTimer = null;
  }
}

export async function renderOrdersView(root, notify, onOpenSession, options = {}) {
  const isActive = options.isActive || (() => true);
  cleanupOrdersListeners();
  root.replaceChildren();

  const session = decodeJwtSession(getToken());
  const derivedRequester = session?.validFormat && session.sub !== "-" ? session.sub : null;
  const derivedDepartment = session?.validFormat && session.departmentId !== "-" ? session.departmentId : null;
  const requesterDisplay = derivedRequester || "";
  const departmentDisplay = derivedDepartment || "";

  let allOrders = [];
  let catalogItems = [];
  let suppliers = [];
  let searchQuery = "";
  let statusFilter = "";
  let expenseFilter = "";
  let detailSeq = 0;
  let tableSeq = 0;
  let lookupSeq = 0;
  let lastTriggerEl = null;

  const resultBox = el("div", { class: "card result-card hidden", "aria-live": "polite" });
  const drawer = el("dialog", {
    id: "order-drawer",
    class: "drawer",
    "aria-labelledby": "order-drawer-title",
  });

  function renderUnifiedResult(data) {
    const {
      orderId,
      title,
      status,
      expenseType,
      budgetState,
      requiredApproverRole,
      totalAmount,
      ruleTriggered,
      reason,
      tokens,
      estimatedCostUsd,
    } = data;

    const ruleDesc = describeRuleTriggered(ruleTriggered);
    const expenseDesc = describeExpenseType(expenseType);
    const budgetDesc = describeBudgetState(budgetState);
    const roleDesc = describeApproverRole(requiredApproverRole);
    const tone = notificationTypeForStatus(status);
    const toneClass =
      tone === "error" ? "result-card--danger" : tone === "warn" ? "result-card--warn" : "result-card--ok";

    const metaItems = [
      ["Status", statusBadge(status)],
      ["Classificação", labelWithCode(expenseDesc)],
      ["Orçamento", budgetState ? labelWithCode(budgetDesc) : el("span", { class: "muted", text: "-" })],
      ["Alçada exigida", requiredApproverRole ? labelWithCode(roleDesc) : el("span", { class: "muted", text: "-" })],
      ["Valor total", el("span", { class: "num", text: formatMoney(totalAmount) })],
      [
        "Regra",
        ruleDesc.code
          ? el("span", {}, [
              el("span", { text: ruleDesc.label }),
              el("span", { class: "code-hint", text: ruleDesc.code }),
            ])
          : el("span", { class: "muted", text: "-" }),
      ],
    ];
    if (data.beneficiaryTeam) {
      metaItems.push(["Time beneficiário", el("span", { text: String(data.beneficiaryTeam) })]);
    }
    if (tokens !== null && tokens !== undefined) {
      metaItems.push(["Tokens", el("span", { class: "num", text: String(tokens) })]);
    }
    if (estimatedCostUsd !== null && estimatedCostUsd !== undefined) {
      metaItems.push(["Custo estimado (USD)", el("span", { class: "mono num", text: formatUsd(estimatedCostUsd) })]);
    }

    resultBox.className = `card result-card ${toneClass}`;
    resultBox.replaceChildren(
      el("div", { class: "card-header" }, [
        el("h2", { text: title }),
        orderId != null
          ? el("a", {
              class: "btn btn-secondary btn-link",
              href: `#audit?orderId=${encodeURIComponent(orderId)}`,
              text: "Ver trilha de auditoria",
            })
          : null,
      ]),
      el(
        "div",
        { class: "result-meta-grid" },
        metaItems.map(([label, valueNode]) =>
          el("div", {}, [
            el("div", { class: "detail-field-label", text: label }),
            el("div", { class: "detail-field-value" }, [valueNode]),
          ]),
        ),
      ),
      reason ? el("p", { class: "result-reason", text: reason }) : null,
    );
  }

  function buildReadOnlyIdentityRow(prefix) {
    return el("div", { class: "grid-2" }, [
      el("div", { class: "field" }, [
        el("label", { for: `${prefix}-requester`, text: "Solicitante (JWT)" }),
        el("input", {
          id: `${prefix}-requester`,
          name: "requester",
          type: "text",
          readonly: "",
          value: requesterDisplay,
          placeholder: "Derivado da sessão JWT",
        }),
      ]),
      el("div", { class: "field" }, [
        el("label", { for: `${prefix}-department`, text: "Departamento (JWT)" }),
        el("input", {
          id: `${prefix}-department`,
          name: "department",
          type: "text",
          readonly: "",
          value: departmentDisplay,
          placeholder: "Derivado da sessão JWT",
        }),
      ]),
    ]);
  }

  // Tab 1: AI Assistant (Guided Chat UI - PROCU-33 + Cross-session History & LGPD - PROCU-38)
  const HISTORY_PAGE_SIZE = 20;

  function conversationStorageKey() {
    const sub = session?.sub ? String(session.sub).trim().toLowerCase() : "";
    return sub ? `${AGENT_CONVERSATION_STORAGE_KEY}:${sub}` : null;
  }

  function readStoredConversationId() {
    const key = conversationStorageKey();
    if (!key) return null;
    try {
      return localStorage.getItem(key) || sessionStorage.getItem(key) || null;
    } catch {
      return sessionStorage.getItem(key) || null;
    }
  }

  function writeStoredConversationId(nextId) {
    const key = conversationStorageKey();
    if (!key) return;
    if (nextId) {
      sessionStorage.setItem(key, nextId);
      try {
        localStorage.setItem(key, nextId);
      } catch {
        // Ignore storage quota / privacy mode errors.
      }
    } else {
      sessionStorage.removeItem(key);
      try {
        localStorage.removeItem(key);
      } catch {
        // Ignore storage errors.
      }
    }
  }

  function isConversationExpired(conv) {
    if (!conv) return false;
    if (String(conv.status || "").toUpperCase() === "EXPIRED") {
      return true;
    }
    if (conv.expiresAt) {
      const expiresMs = Date.parse(conv.expiresAt);
      if (Number.isFinite(expiresMs) && expiresMs <= Date.now()) {
        return true;
      }
    }
    return false;
  }

  function describeConversationStatus(conv) {
    if (isConversationExpired(conv)) {
      return { label: "Expirada", badgeClass: "badge badge-warn" };
    }
    const raw = String(conv?.status || "ACTIVE").toUpperCase();
    if (raw === "COMPLETED") {
      return { label: "Concluída", badgeClass: "badge badge-ok" };
    }
    return { label: "Ativa", badgeClass: "badge badge-neutral" };
  }

  function formatShortDate(val) {
    if (!val) return "—";
    const parsed = new Date(val);
    if (Number.isNaN(parsed.getTime())) return String(val);
    return parsed.toLocaleDateString("pt-BR");
  }

  let activeConversationId = readStoredConversationId();
  let activeConversationMeta = null;
  let agentSending = false;
  let activeStreamController = null;
  let conversationResetGeneration = 0;
  let agentKey = newIdempotencyKey();
  let historyItems = [];
  let historyPage = 0;
  let historyHasMore = false;
  let historyLoading = false;
  let historySeq = 0;
  let openConversationSeq = 0;
  let deletingConversation = false;

  function setActiveConversationId(nextId, meta = null) {
    activeConversationId = nextId ? String(nextId).trim() : null;
    activeConversationMeta = activeConversationId ? meta : null;
    writeStoredConversationId(activeConversationId);
    updateConversationBadge();
    updateLgpdAndExpiryState();
    renderHistoryList();
  }

  const agentConvBadge = el("span", { class: "badge badge-neutral mono", text: "Nova conversa" });
  const agentConvStatusBadge = el("span", { class: "badge badge-neutral hidden" });

  function updateConversationBadge() {
    if (activeConversationId) {
      agentConvBadge.textContent = `Conversa ${activeConversationId.slice(0, 8)}`;
    } else {
      agentConvBadge.textContent = "Nova conversa";
    }
  }

  const agentHistoryRefreshBtn = el("button", {
    id: "agent-history-refresh-btn",
    type: "button",
    class: "btn btn-secondary btn-sm",
    text: "Atualizar",
    onclick: () => {
      loadConversationsHistory({ reset: true, restoreActive: false });
    },
  });

  const agentHistoryList = el("ul", {
    id: "agent-history-list",
    class: "agent-history-list",
    role: "list",
    "aria-label": "Conversas salvas",
  });

  const agentHistoryLoadMoreBtn = el("button", {
    id: "agent-history-load-more-btn",
    type: "button",
    class: "btn btn-secondary btn-sm agent-history-load-more hidden",
    text: "Carregar mais",
    onclick: () => {
      if (!historyLoading && historyHasMore) {
        loadConversationsHistory({ reset: false, restoreActive: false });
      }
    },
  });

  const agentHistoryPanel = el(
    "aside",
    {
      id: "agent-history-panel",
      class: "agent-history-panel",
      "aria-label": "Histórico de conversas",
    },
    [
      el("div", { class: "agent-history-header" }, [
        el("h3", { class: "agent-history-title", text: "Histórico" }),
        agentHistoryRefreshBtn,
      ]),
      agentHistoryList,
      agentHistoryLoadMoreBtn,
    ],
  );

  const agentDeleteConvBtn = el("button", {
    id: "agent-delete-conversation-btn",
    type: "button",
    class: "btn btn-secondary btn-sm hidden",
    text: "Excluir conversa",
    onclick: () => {
      if (!activeConversationId) return;
      agentDeleteConfirmBox.classList.remove("hidden");
      agentDeleteConfirmBtn.focus();
    },
  });

  const agentDeleteCancelBtn = el("button", {
    id: "agent-delete-cancel-btn",
    type: "button",
    class: "btn btn-secondary btn-sm",
    text: "Cancelar",
    onclick: () => {
      agentDeleteConfirmBox.classList.add("hidden");
      agentDeleteConvBtn.focus();
    },
  });

  const agentDeleteConfirmBtn = el("button", {
    id: "agent-delete-confirm-btn",
    type: "button",
    class: "btn btn-danger btn-sm",
    text: "Confirmar exclusão",
    onclick: async () => {
      await handleDeleteActiveConversation();
    },
  });

  const agentDeleteConfirmBox = el(
    "div",
    {
      id: "agent-delete-confirm",
      class: "agent-delete-confirm hidden",
      role: "alertdialog",
      "aria-label": "Confirmar exclusão de conversa",
      onkeydown: (e) => {
        if (e.key === "Escape") {
          e.preventDefault();
          agentDeleteConfirmBox.classList.add("hidden");
          agentDeleteConvBtn.focus();
        }
      },
    },
    [
      el("p", {
        class: "agent-delete-confirm-text",
        text: "Excluir esta conversa permanentemente? Os registros fiscais de pedidos e auditoria (audit_logs) serão preservados para compliance.",
      }),
      el("div", { class: "agent-delete-confirm-actions" }, [agentDeleteConfirmBtn, agentDeleteCancelBtn]),
    ],
  );

  const agentLgpdText = el("p", {
    id: "agent-lgpd-retention-text",
    class: "agent-lgpd-text",
    text: "Política LGPD: conversas ficam disponíveis por até 30 dias (até a data de expiração) e podem ser excluídas voluntariamente a qualquer momento. Registros fiscais em audit_logs permanecem imutáveis.",
  });

  const agentExpiredHint = el("p", {
    id: "agent-expired-hint",
    class: "agent-expired-hint hidden",
    text: "Esta conversa expirou e está em modo somente leitura (arquivada). Inicie uma nova conversa para enviar novas mensagens.",
  });

  const agentLgpdNotice = el(
    "div",
    { class: "agent-lgpd-notice", role: "note", "aria-label": "Política de retenção LGPD" },
    [agentLgpdText, agentExpiredHint],
  );

  function updateLgpdAndExpiryState() {
    const expired = isConversationExpired(activeConversationMeta);
    if (activeConversationId) {
      agentDeleteConvBtn.classList.remove("hidden");
    } else {
      agentDeleteConvBtn.classList.add("hidden");
      agentDeleteConfirmBox.classList.add("hidden");
    }

    if (activeConversationMeta) {
      const statusDesc = describeConversationStatus(activeConversationMeta);
      agentConvStatusBadge.className = statusDesc.badgeClass;
      agentConvStatusBadge.textContent = statusDesc.label;
      agentConvStatusBadge.classList.remove("hidden");
      const expiryLabel = formatShortDate(activeConversationMeta.expiresAt);
      agentLgpdText.textContent = `Política LGPD: retenção até ${expiryLabel} (padrão 30 dias). Você pode excluir esta conversa voluntariamente; registros fiscais em audit_logs permanecem imutáveis.`;
    } else {
      agentConvStatusBadge.className = "badge badge-neutral hidden";
      agentConvStatusBadge.textContent = "";
      agentLgpdText.textContent =
        "Política LGPD: conversas ficam disponíveis por até 30 dias (até a data de expiração) e podem ser excluídas voluntariamente a qualquer momento. Registros fiscais em audit_logs permanecem imutáveis.";
    }

    if (expired) {
      agentExpiredHint.classList.remove("hidden");
      agentTextarea.disabled = true;
      agentSubmitBtn.disabled = true;
      for (const btn of agentThread.querySelectorAll(".quick-reply-btn, .confirmation-preview-actions button")) {
        btn.disabled = true;
      }
    } else {
      agentExpiredHint.classList.add("hidden");
      agentTextarea.disabled = false;
      if (!agentSending) {
        agentSubmitBtn.disabled = false;
      }
    }
  }

  function renderHistoryList(errorMessage = null) {
    agentHistoryList.replaceChildren();
    if (errorMessage) {
      agentHistoryList.append(el("li", { class: "agent-history-empty", text: errorMessage }));
      agentHistoryLoadMoreBtn.classList.add("hidden");
      return;
    }
    if (!historyItems.length) {
      agentHistoryList.append(
        el("li", {
          class: "agent-history-empty",
          text: historyLoading ? "Carregando histórico..." : "Nenhuma conversa anterior encontrada.",
        }),
      );
      agentHistoryLoadMoreBtn.classList.add("hidden");
      return;
    }

    for (const item of historyItems) {
      const isSelected = activeConversationId && item.conversationId === activeConversationId;
      const statusDesc = describeConversationStatus(item);
      const itemBtn = el(
        "button",
        {
          type: "button",
          class: isSelected ? "agent-history-item is-active" : "agent-history-item",
          "aria-current": isSelected ? "true" : null,
          "data-conversation-id": item.conversationId,
          onclick: () => {
            openConversation(item.conversationId);
          },
        },
        [
          el("div", { class: "agent-history-item-top" }, [
            el("span", {
              class: "mono agent-history-item-id",
              text: `#${String(item.conversationId || "").slice(0, 8)}`,
            }),
            el("span", { class: statusDesc.badgeClass, text: statusDesc.label }),
          ]),
          el("div", { class: "agent-history-item-meta" }, [
            el("span", { text: item.department || "TI" }),
            el("span", { class: "tabular-nums", text: `Expira: ${formatShortDate(item.expiresAt)}` }),
          ]),
        ],
      );
      agentHistoryList.append(el("li", { class: "agent-history-list-row" }, [itemBtn]));
    }

    if (historyHasMore) {
      agentHistoryLoadMoreBtn.classList.remove("hidden");
      agentHistoryLoadMoreBtn.disabled = historyLoading;
      agentHistoryLoadMoreBtn.textContent = historyLoading ? "Carregando..." : "Carregar mais";
    } else {
      agentHistoryLoadMoreBtn.classList.add("hidden");
    }
  }

  function renderHistoricalMessages(detail) {
    agentThread.replaceChildren();
    resultBox.className = "card result-card hidden";
    resultBox.replaceChildren();
    const messages = Array.isArray(detail?.messages) ? detail.messages : [];
    for (const msg of messages) {
      const role = String(msg?.role || "").toUpperCase();
      if (role === "USER") {
        appendUserBubble(msg.content || "");
      } else {
        let parsedPayload = null;
        if (typeof msg?.structuredPayload === "string" && msg.structuredPayload.trim()) {
          try {
            parsedPayload = JSON.parse(msg.structuredPayload);
          } catch {
            parsedPayload = null;
          }
        } else if (msg?.structuredPayload && typeof msg.structuredPayload === "object") {
          parsedPayload = msg.structuredPayload;
        }
        appendAssistantBubble({
          conversationId: detail.conversationId,
          responseMode: msg.responseMode || parsedPayload?.responseMode || "TRANSACTION",
          status: parsedPayload?.status || null,
          ruleTriggered: parsedPayload?.ruleTriggered || null,
          beneficiaryTeam: parsedPayload?.beneficiaryTeam || null,
          justification: msg.content || parsedPayload?.justification || "Resposta recebida.",
          catalogOptions: parsedPayload?.catalogOptions || null,
          budgetSummaries: parsedPayload?.budgetSummaries || null,
          orderSummaries: parsedPayload?.orderSummaries || null,
          quickReplies: parsedPayload?.quickReplies || null,
          catalogInclusion: parsedPayload?.catalogInclusion || null,
          confirmationPreview: parsedPayload?.confirmationPreview || null,
        });
      }
    }
  }

  async function openConversation(conversationId, { silentMissing = false } = {}) {
    const cleanId = conversationId ? String(conversationId).trim() : "";
    if (!cleanId) return;
    const seq = ++openConversationSeq;
    conversationResetGeneration += 1;
    if (activeStreamController) {
      activeStreamController.abort();
    }
    agentDeleteConfirmBox.classList.add("hidden");
    try {
      const detail = await api.getConversation(cleanId);
      if (!isActive() || seq !== openConversationSeq) return;
      const meta = {
        conversationId: detail.conversationId,
        department: detail.department,
        status: detail.status,
        expiresAt: detail.expiresAt,
        createdAt: detail.createdAt,
        updatedAt: detail.updatedAt,
      };
      setActiveConversationId(detail.conversationId, meta);
      renderHistoricalMessages(detail);
      updateLgpdAndExpiryState();
      agentKey = newIdempotencyKey();
    } catch (err) {
      if (!isActive() || seq !== openConversationSeq) return;
      if (err?.status === 404) {
        if (activeConversationId === cleanId) {
          setActiveConversationId(null, null);
        }
        historyItems = historyItems.filter((item) => item.conversationId !== cleanId);
        renderHistoryList();
        if (!silentMissing) {
          notify("Conversa não encontrada ou já excluída.", "warn");
        }
        return;
      }
      if (!silentMissing) {
        notify(`Falha ao abrir conversa: ${err.message}`, "error");
      }
    }
  }

  async function loadConversationsHistory({ reset = true, restoreActive = false } = {}) {
    if (!getToken()) {
      historyItems = [];
      historyHasMore = false;
      renderHistoryList("Conecte uma sessão para ver seu histórico.");
      return;
    }
    const seq = ++historySeq;
    const nextPage = reset ? 0 : historyPage + 1;
    historyLoading = true;
    if (reset && !historyItems.length) {
      renderHistoryList();
    }
    try {
      const rows = await api.listConversations({ limit: HISTORY_PAGE_SIZE, page: nextPage });
      if (!isActive() || seq !== historySeq) return;
      const pageRows = Array.isArray(rows) ? rows : [];
      historyPage = nextPage;
      historyHasMore = pageRows.length >= HISTORY_PAGE_SIZE;
      if (reset) {
        historyItems = pageRows;
      } else {
        const seen = new Set(historyItems.map((item) => item.conversationId));
        for (const row of pageRows) {
          if (row?.conversationId && !seen.has(row.conversationId)) {
            historyItems.push(row);
            seen.add(row.conversationId);
          }
        }
      }
      if (activeConversationId) {
        const matchingMeta = historyItems.find((item) => item.conversationId === activeConversationId);
        if (matchingMeta) {
          activeConversationMeta = matchingMeta;
          updateLgpdAndExpiryState();
        }
      }
      historyLoading = false;
      renderHistoryList();
      if (restoreActive && activeConversationId) {
        await openConversation(activeConversationId, { silentMissing: true });
      }
    } catch (err) {
      if (!isActive() || seq !== historySeq) return;
      historyLoading = false;
      if (err?.status === 401) {
        historyItems = [];
        historyHasMore = false;
        renderHistoryList("Conecte uma sessão para ver seu histórico.");
        return;
      }
      if (!historyItems.length) {
        renderHistoryList("Histórico temporariamente indisponível.");
      } else {
        renderHistoryList();
      }
    }
  }

  async function handleDeleteActiveConversation() {
    if (!activeConversationId || deletingConversation) return;
    const targetId = activeConversationId;
    deletingConversation = true;
    agentDeleteConfirmBtn.disabled = true;
    agentDeleteCancelBtn.disabled = true;
    try {
      await api.deleteConversation(targetId);
      if (!isActive()) return;
      historyItems = historyItems.filter((item) => item.conversationId !== targetId);
      agentDeleteConfirmBox.classList.add("hidden");
      if (activeConversationId === targetId) {
        conversationResetGeneration += 1;
        if (activeStreamController) {
          activeStreamController.abort();
        }
        setActiveConversationId(null, null);
        agentThread.replaceChildren();
        resultBox.className = "card result-card hidden";
        resultBox.replaceChildren();
        agentTextarea.value = "";
        agentKey = newIdempotencyKey();
      } else {
        renderHistoryList();
      }
      if (historyHasMore && historyItems.length < HISTORY_PAGE_SIZE) {
        loadConversationsHistory({ reset: true, restoreActive: false });
      }
      notify("Conversa excluída. Registros fiscais em auditoria foram preservados.", "info");
    } catch (err) {
      if (!isActive()) return;
      agentDeleteConfirmBox.classList.add("hidden");
      notify(err.message || "Falha ao excluir conversa.", "error", { ruleTriggered: err.ruleTriggered });
    } finally {
      deletingConversation = false;
      agentDeleteConfirmBtn.disabled = false;
      agentDeleteCancelBtn.disabled = false;
    }
  }

  const agentThread = el("div", {
    id: "agent-chat-thread",
    class: "agent-chat-thread",
    role: "log",
    "aria-live": "polite",
    "aria-label": "Histórico da conversa com o Assistente IA",
  });

  const agentNewConvBtn = el("button", {
    id: "agent-new-conversation-btn",
    type: "button",
    class: "btn btn-secondary btn-sm",
    text: "Nova conversa",
    onclick: () => {
      conversationResetGeneration += 1;
      openConversationSeq += 1;
      if (activeStreamController) {
        activeStreamController.abort();
      }
      setActiveConversationId(null, null);
      agentThread.replaceChildren();
      resultBox.className = "card result-card hidden";
      resultBox.replaceChildren();
      agentTextarea.value = "";
      agentKey = newIdempotencyKey();
      agentTextarea.focus();
    },
  });

  const agentChatHeader = el("div", { class: "agent-chat-header" }, [
    el("div", { class: "agent-chat-meta" }, [
      el("span", { text: "Sessão de conversa:" }),
      agentConvBadge,
      agentConvStatusBadge,
    ]),
    el("div", { class: "agent-chat-header-actions" }, [agentDeleteConvBtn, agentNewConvBtn]),
  ]);

  const agentTextarea = el("textarea", {
    id: "agent-message",
    name: "message",
    required: true,
    rows: 3,
    placeholder: "Ex: Preciso comprar 2 monitores 27 polegadas para o time de engenharia.",
  });

  const exampleChips = el("div", { class: "example-chips", "aria-label": "Exemplos rápidos" }, [
    el("span", { class: "example-chips-label", text: "Exemplos:" }),
    ...AGENT_EXAMPLE_CHIPS.map((chip) =>
      el("button", {
        type: "button",
        class: "chip-btn",
        text: chip.label,
        onclick: () => {
          agentTextarea.value = chip.prompt;
          agentKey = newIdempotencyKey();
          agentTextarea.focus();
        },
      }),
    ),
  ]);

  const agentSubmitBtn = el("button", {
    type: "submit",
    class: "btn btn-primary",
    text: "Enviar ao agente IA",
  });

  const agentCancelBtn = el("button", {
    id: "agent-cancel-stream-btn",
    type: "button",
    class: "btn btn-secondary hidden",
    text: "Cancelar",
    onclick: () => {
      if (activeStreamController) {
        activeStreamController.abort();
      }
    },
  });

  updateConversationBadge();
  updateLgpdAndExpiryState();

  const agentForm = el("form", { id: "agent-order-form", class: "agent-composer-form" }, [
    exampleChips,
    el("div", { class: "field" }, [
      el("label", { for: "agent-message", text: "Descreva sua solicitação em linguagem natural" }),
      agentTextarea,
    ]),
    el("div", { class: "agent-form-actions" }, [agentSubmitBtn, agentCancelBtn]),
  ]);

  const agentChatMain = el("div", { class: "agent-chat-main" }, [
    agentChatHeader,
    agentDeleteConfirmBox,
    agentLgpdNotice,
    agentThread,
    agentForm,
  ]);

  const agentWorkspace = el("div", { class: "agent-workspace" }, [agentHistoryPanel, agentChatMain]);

  function scrollThreadToBottom() {
    agentThread.scrollTop = agentThread.scrollHeight;
  }

  function disablePreviousQuickReplies() {
    for (const btn of agentThread.querySelectorAll(".quick-reply-btn")) {
      btn.disabled = true;
    }
  }

  function disableSupersededConfirmationPreviews({ keepLatest = false } = {}) {
    const assistantBubbles = Array.from(agentThread.querySelectorAll(".chat-bubble--assistant"));
    const latestAssistantBubble = keepLatest && assistantBubbles.length > 0 ? assistantBubbles.at(-1) : null;
    const newlySuperseded = [];
    for (const card of agentThread.querySelectorAll(".confirmation-preview-card")) {
      const actions = card.querySelector(".confirmation-preview-actions");
      if (!actions) continue;
      if (latestAssistantBubble?.contains(card)) continue;
      const alreadySuperseded = card.dataset.superseded === "true";
      const enabledButtons = [];
      card.dataset.superseded = "true";
      card.classList.add("confirmation-preview-card--superseded");
      for (const btn of actions.querySelectorAll("button")) {
        if (!btn.disabled) {
          enabledButtons.push(btn);
          btn.disabled = true;
        }
      }
      if (!card.querySelector(".confirmation-preview-superseded-label")) {
        const header = card.querySelector(".chat-struct-card-header");
        if (header) {
          header.append(
            el("span", {
              class: "badge badge-neutral confirmation-preview-superseded-label",
              text: "Prévia substituída",
            }),
          );
        }
      }
      if (!alreadySuperseded) {
        newlySuperseded.push({ card, enabledButtons });
      }
    }
    return newlySuperseded;
  }

  function restoreSupersededConfirmationPreviews(entries) {
    if (!Array.isArray(entries) || !entries.length) return;
    for (const entry of entries) {
      const card = entry?.card;
      if (!card || !agentThread.contains(card)) continue;
      delete card.dataset.superseded;
      card.classList.remove("confirmation-preview-card--superseded");
      card.querySelector(".confirmation-preview-superseded-label")?.remove();
      for (const btn of entry.enabledButtons || []) {
        if (card.contains(btn)) {
          btn.disabled = false;
        }
      }
    }
  }

  function appendUserBubble(text) {
    const bubble = el("div", { class: "chat-bubble chat-bubble--user" }, [
      el("div", { class: "chat-bubble-meta" }, [el("strong", { text: derivedRequester || "Você" })]),
      el("p", { class: "chat-bubble-text", text }),
    ]);
    agentThread.append(bubble);
    scrollThreadToBottom();
  }

  function appendErrorBubble(message, ruleTriggered, allowReset = false) {
    const ruleDesc = ruleTriggered ? describeRuleTriggered(ruleTriggered) : null;
    const bubble = el("div", { class: "chat-bubble chat-bubble--error", role: "alert" }, [
      el("div", { class: "chat-bubble-meta" }, [
        el("strong", { text: "Erro na conversa" }),
        ruleDesc?.code ? el("span", { class: "code-hint", text: `${ruleDesc.label} (${ruleDesc.code})` }) : null,
      ]),
      el("p", { class: "chat-bubble-text", text: message }),
      allowReset
        ? el("div", { class: "quick-replies" }, [
            el("button", {
              type: "button",
              class: "chip-btn quick-reply-btn",
              text: "Iniciar nova conversa",
              onclick: () => agentNewConvBtn.click(),
            }),
          ])
        : null,
    ]);
    agentThread.append(bubble);
    scrollThreadToBottom();
  }

  function renderCatalogCards(options) {
    if (!Array.isArray(options) || options.length === 0) return null;
    return el("div", { class: "chat-cards-section" }, [
      el("div", { class: "chat-cards-title", text: "Opções de catálogo" }),
      el(
        "div",
        { class: "chat-cards-grid" },
        options.map((opt) => {
          const catDesc = describeItemCategory(opt.category);
          return el("div", { class: "chat-struct-card" }, [
            el("div", { class: "chat-struct-card-header" }, [
              el("strong", { text: String(opt.itemName || "-") }),
              el("span", {
                class: `badge ${opt.sanctioned ? "badge-ok" : "badge-danger"}`,
                text: opt.sanctioned ? "Homologado" : "Shadow IT",
              }),
            ]),
            el("div", { class: "chat-struct-card-row" }, [
              el("span", { text: catDesc.label }),
              el("span", { class: "num", text: formatMoney(opt.referenceUnitPrice) }),
            ]),
            el("div", { class: "chat-struct-card-row" }, [
              el("span", { class: "num", text: `Estoque: ${opt.availableInternalQuantity ?? 0}` }),
              el("span", { class: "num", text: `Cotações ativas: ${opt.activeQuotesCount ?? 0}` }),
            ]),
          ]);
        }),
      ),
    ]);
  }

  function renderBudgetCards(summaries) {
    if (!Array.isArray(summaries) || summaries.length === 0) return null;
    return el("div", { class: "chat-cards-section" }, [
      el("div", { class: "chat-cards-title", text: "Resumo orçamentário" }),
      el(
        "div",
        { class: "chat-cards-grid" },
        summaries.map((b) =>
          el("div", { class: "chat-struct-card" }, [
            el("div", { class: "chat-struct-card-header" }, [
              el("strong", { text: `${b.department || "-"} · ${b.expenseType || "-"}` }),
            ]),
            el("div", { class: "chat-struct-card-row" }, [
              el("span", { text: "Disponível" }),
              el("strong", { class: "num", text: formatMoney(b.availableBudget) }),
            ]),
            el("div", { class: "chat-struct-card-row" }, [
              el("span", { text: "Reservado" }),
              el("span", { class: "num", text: formatMoney(b.reservedBudget) }),
            ]),
            el("div", { class: "chat-struct-card-row" }, [
              el("span", { text: "Gasto" }),
              el("span", { class: "num", text: formatMoney(b.spentBudget) }),
            ]),
          ]),
        ),
      ),
    ]);
  }

  function renderOrderCards(summaries) {
    if (!Array.isArray(summaries) || summaries.length === 0) return null;
    return el("div", { class: "chat-cards-section" }, [
      el("div", { class: "chat-cards-title", text: "Pedidos encontrados" }),
      el(
        "div",
        { class: "chat-cards-grid" },
        summaries.map((o) =>
          el("div", { class: "chat-struct-card" }, [
            el("div", { class: "chat-struct-card-header" }, [
              o.id != null
                ? el("a", {
                    class: "mono num",
                    href: `#audit?orderId=${encodeURIComponent(o.id)}`,
                    text: `#${o.id}`,
                  })
                : el("span", { text: "-" }),
              statusBadge(o.status),
            ]),
            el("div", { text: String(o.itemName || "-") }),
            el("div", { class: "chat-struct-card-row" }, [
              el("span", { class: "num", text: `Qtd: ${o.quantity ?? "-"}` }),
              el("strong", { class: "num", text: formatMoney(o.totalAmount) }),
            ]),
          ]),
        ),
      ),
    ]);
  }

  let inclusionCardSeq = 0;

  function renderCatalogInclusionCard(resp) {
    if (resp?.ruleTriggered !== "CATALOG_ITEM_NOT_FOUND") return null;

    const uid = `incl-chat-${++inclusionCardSeq}`;
    const itemInput = el("input", {
      id: `${uid}-item`,
      type: "text",
      class: "inclusion-item-input",
      placeholder: "Ex.: windows-server",
      required: true,
      maxlength: 200,
    });
    const editionInput = el("input", {
      id: `${uid}-edition`,
      type: "text",
      class: "inclusion-edition-input",
      placeholder: "Ex.: 2022 Standard / Datacenter",
      maxlength: 120,
    });
    const qtyInput = el("input", {
      id: `${uid}-qty`,
      type: "number",
      class: "inclusion-qty-input",
      min: "1",
      step: "1",
      value: "1",
      required: true,
    });
    const teamInput = el("input", {
      id: `${uid}-team`,
      type: "text",
      class: "inclusion-team-input",
      placeholder: "Ex.: engenharia",
      maxlength: 100,
      value: resp.beneficiaryTeam ? String(resp.beneficiaryTeam) : "",
    });
    const justInput = el("textarea", {
      id: `${uid}-just`,
      class: "inclusion-just-input",
      rows: "2",
      required: true,
      maxlength: 1000,
      placeholder: "Justifique a necessidade técnica/negócio...",
    });
    const feedbackHost = el("div", { class: "inclusion-feedback", role: "alert" });
    const submitBtn = el("button", {
      type: "submit",
      class: "btn btn-primary btn-sm",
      text: "Solicitar inclusão no catálogo",
    });

    const form = el(
      "form",
      {
        class: "chat-struct-card inclusion-card-form",
        onsubmit: async (ev) => {
          ev.preventDefault();
          const itemName = itemInput.value.trim();
          const justification = justInput.value.trim();
          const estimatedQuantity = Number(qtyInput.value);
          if (!itemName || !justification || !Number.isInteger(estimatedQuantity) || estimatedQuantity < 1) {
            feedbackHost.replaceChildren(
              el("div", {
                class: "callout callout--danger",
                text: "Preencha nome do item, quantidade (>= 1) e justificativa.",
              }),
            );
            return;
          }
          submitBtn.disabled = true;
          submitBtn.textContent = "Enviando...";
          feedbackHost.replaceChildren();
          try {
            const payload = {
              itemName,
              editionOrVersion: editionInput.value.trim() || null,
              estimatedQuantity,
              justification,
              beneficiaryTeam: teamInput.value.trim() || null,
              conversationId: resp.conversationId || activeConversationId || null,
            };
            const created = await api.createCatalogInclusionRequest(payload);
            const st = describeCatalogInclusionStatus(created?.status);
            form.replaceChildren(
              el("div", { class: "chat-struct-card-header" }, [
                el("strong", { text: `Solicitação #${created.id} registrada` }),
                el("span", { class: `badge badge-${st.tone}`, text: st.label }),
              ]),
              el("p", {
                class: "muted",
                text: `Item: ${created.itemName} (qtd: ${created.estimatedQuantity}). Encaminhado para triagem de TI/Compras. A compra exige homologação e 3 cotações ACTIVE.`,
              }),
            );
            notify(`Solicitação #${created.id} enviada para triagem.`, "ok");
          } catch (err) {
            submitBtn.disabled = false;
            submitBtn.textContent = "Solicitar inclusão no catálogo";
            feedbackHost.replaceChildren(
              el("div", {
                class: "callout callout--danger",
                text: err?.message || "Erro ao registrar solicitação de inclusão.",
              }),
            );
            notify(err?.message || "Erro ao registrar solicitação.", "error", {
              ruleTriggered: err?.ruleTriggered,
            });
          }
        },
      },
      [
        el("div", { class: "chat-struct-card-header" }, [
          el("strong", { text: "Solicitar inclusão no catálogo" }),
          el("span", { class: "badge badge-warn", text: "Fora do catálogo" }),
        ]),
        el("p", {
          class: "muted",
          text: "Item ainda não homologado. Abra uma solicitação estruturada para triagem de TI/Compras (não habilita compra sem 3 cotações ACTIVE).",
        }),
        el("div", { class: "form-grid" }, [
          el("div", { class: "field" }, [el("label", { for: `${uid}-item`, text: "Item desejado" }), itemInput]),
          el("div", { class: "field" }, [
            el("label", { for: `${uid}-edition`, text: "Edição / versão (opcional)" }),
            editionInput,
          ]),
          el("div", { class: "field" }, [el("label", { for: `${uid}-qty`, text: "Quantidade estimada" }), qtyInput]),
          el("div", { class: "field" }, [
            el("label", { for: `${uid}-team`, text: "Time beneficiário (opcional)" }),
            teamInput,
          ]),
        ]),
        el("div", { class: "field" }, [el("label", { for: `${uid}-just`, text: "Justificativa" }), justInput]),
        feedbackHost,
        el("div", { class: "actions" }, [submitBtn]),
      ],
    );

    return el("div", { class: "chat-cards-section" }, [form]);
  }

  function stripPlainMarkdown(text) {
    if (!text) return "";
    return String(text)
      .replace(/^#{1,6}\s+/gm, "")
      .replace(/^[ \t]*\|?(?:[ \t]*:?-+:?[ \t]*\|)+[ \t]*:?-+:?[ \t]*\|?[ \t]*$/gm, "")
      .replace(/\*\*([^*]+)\*\*/g, "$1")
      .replace(/__([^_]+)__/g, "$1")
      .replace(/`([^`]+)`/g, "$1")
      .replace(/^\s*\|\s*/gm, "")
      .replace(/\s*\|\s*$/gm, "")
      .replace(/\s*\|\s*/g, " · ")
      .replace(/\n{3,}/g, "\n\n")
      .trim();
  }

  function renderConfirmationPreviewCard(resp) {
    const preview = resp?.confirmationPreview;
    if (resp?.ruleTriggered !== "CONFIRMATION_REQUIRED" || !preview) {
      return null;
    }

    const pendingConfirmKey = newIdempotencyKey();
    const feedbackHost = el("div", { class: "confirmation-preview-feedback", role: "alert" });
    const confirmBtn = el("button", {
      type: "button",
      class: "btn btn-primary btn-sm",
      text: "Confirmar envio",
    });
    const adjustBtn = el("button", {
      type: "button",
      class: "btn btn-secondary btn-sm",
      text: "Ajustar",
    });

    const approverText = preview.expectedApproverRole
      ? `${describeApproverRole(preview.expectedApproverRole).label} (aprovação humana)`
      : "Aprovação automática";
    const statusLabel = preview.predictedStatus === "PENDING_APPROVAL" ? "Aguardará aprovação" : "Envio direto";

    const card = el("div", { class: "chat-struct-card confirmation-preview-card" }, [
      el("div", { class: "chat-struct-card-header" }, [
        el("strong", { text: "Confirmação de pedido" }),
        el("span", { class: "badge badge-warn", text: statusLabel }),
      ]),
      el("p", {
        class: "muted",
        text: "Revise os valores determinísticos calculados pelo backend antes de reservar ou criar o pedido.",
      }),
      el("div", { class: "confirmation-preview-grid" }, [
        el("div", { class: "confirmation-preview-item" }, [
          el("span", { class: "muted", text: "Item" }),
          el("strong", { text: String(preview.itemName || "") }),
        ]),
        el("div", { class: "confirmation-preview-item" }, [
          el("span", { class: "muted", text: "Quantidade" }),
          el("strong", { class: "tabular", text: String(preview.quantity ?? "") }),
        ]),
        el("div", { class: "confirmation-preview-item" }, [
          el("span", { class: "muted", text: "Fornecedor elegível" }),
          el("strong", { text: preview.supplierName || `ID ${preview.supplierId ?? "-"}` }),
        ]),
        el("div", { class: "confirmation-preview-item" }, [
          el("span", { class: "muted", text: "Tipo / Alçada" }),
          el("strong", {
            text: `${preview.expenseType || "-"} • ${approverText}`,
          }),
        ]),
        el("div", { class: "confirmation-preview-item" }, [
          el("span", { class: "muted", text: "Preço unitário" }),
          el("strong", { class: "tabular", text: formatMoney(preview.unitPrice) }),
        ]),
        el("div", { class: "confirmation-preview-item" }, [
          el("span", { class: "muted", text: "Valor total" }),
          el("strong", { class: "tabular", text: formatMoney(preview.totalAmount) }),
        ]),
      ]),
      feedbackHost,
      el("div", { class: "confirmation-preview-actions" }, [confirmBtn, adjustBtn]),
    ]);

    confirmBtn.addEventListener("click", async () => {
      if (confirmBtn.disabled || card.dataset.superseded === "true") return;
      const confirmGeneration = conversationResetGeneration;
      confirmBtn.disabled = true;
      adjustBtn.disabled = true;
      confirmBtn.textContent = "Confirmando...";
      feedbackHost.replaceChildren();
      try {
        const confirmed = await api.confirmAgentOrder(
          {
            conversationId: resp.conversationId || activeConversationId || null,
            itemName: preview.itemName,
            quantity: preview.quantity,
            supplierId: preview.supplierId ?? null,
            maxDeliveryDays: preview.maxDeliveryDays ?? null,
            expectedUnitPrice: preview.unitPrice,
            expectedTotalAmount: preview.totalAmount,
            beneficiaryTeam: preview.beneficiaryTeam || resp.beneficiaryTeam || null,
            justification: preview.justification || null,
            expectedExpenseType: preview.expenseType ?? null,
            expectedApproverRole: preview.expectedApproverRole ?? null,
            expectedPredictedStatus: preview.predictedStatus ?? null,
            expectedDeliveryDays: preview.deliveryDays ?? null,
          },
          pendingConfirmKey,
        );
        if (!isActive() || confirmGeneration !== conversationResetGeneration) return;
        if (confirmed.conversationId) {
          const nextMeta = confirmed.conversationId === activeConversationId ? activeConversationMeta : null;
          setActiveConversationId(confirmed.conversationId, nextMeta);
        }
        card.replaceChildren(
          el("div", { class: "chat-struct-card-header" }, [
            el("strong", { text: `Pedido #${confirmed.purchaseOrderId} confirmado` }),
            statusBadge(confirmed.status),
          ]),
          el("p", {
            class: "muted",
            text: `${preview.quantity}x ${preview.itemName} • Total ${formatMoney(confirmed.totalAmount)}`,
          }),
        );
        appendAssistantBubble(confirmed);
        const statusDesc = describeOrderStatus(confirmed.status);
        notify(
          `Pedido #${confirmed.purchaseOrderId} confirmado: ${statusDesc.label}.`,
          notificationTypeForStatus(confirmed.status),
        );
        renderUnifiedResult({
          orderId: confirmed.purchaseOrderId ?? null,
          title: `Resposta do agente (Pedido #${confirmed.purchaseOrderId})`,
          status: confirmed.status,
          expenseType: confirmed.expenseType,
          budgetState: confirmed.budgetState ?? null,
          requiredApproverRole: confirmed.requiredApproverRole,
          totalAmount: confirmed.totalAmount,
          ruleTriggered: confirmed.ruleTriggered,
          beneficiaryTeam: confirmed.beneficiaryTeam || null,
          reason: confirmed.justification || "",
          tokens: 0,
          estimatedCostUsd: 0,
        });
        await loadOrdersTable({ isPostSubmitReload: true });
      } catch (err) {
        if (!isActive() || confirmGeneration !== conversationResetGeneration) return;
        const isStalePreview = err?.status === 409 && STALE_PREVIEW_RULES.has(err?.ruleTriggered);
        adjustBtn.disabled = false;
        if (isStalePreview) {
          confirmBtn.disabled = true;
          confirmBtn.textContent = "Preview desatualizado";
          adjustBtn.textContent = "Solicitar novo preview";
        } else {
          confirmBtn.disabled = false;
          confirmBtn.textContent = "Confirmar envio";
        }
        const errText = err?.ruleTriggered
          ? `[${err.ruleTriggered}] ${err.message || "Falha na revalidação do pedido."}`
          : err?.message || "Erro ao confirmar pedido.";
        feedbackHost.replaceChildren(el("div", { class: "callout callout--danger", text: errText }));
        notify(err?.message || "Erro ao confirmar pedido.", "error", {
          ruleTriggered: err?.ruleTriggered,
        });
      }
    });

    adjustBtn.addEventListener("click", () => {
      if (adjustBtn.disabled || card.dataset.superseded === "true") return;
      confirmBtn.disabled = true;
      adjustBtn.disabled = true;
      card.replaceChildren(
        el("div", { class: "chat-struct-card-header" }, [
          el("strong", { text: "Preview cancelado para ajuste" }),
          el("span", { class: "badge badge-neutral", text: "Cancelado" }),
        ]),
        el("p", {
          class: "muted",
          text: "Nenhum pedido foi criado ou reservado. Edite a mensagem abaixo e envie novamente.",
        }),
      );
      if (!agentTextarea.value.trim()) {
        agentTextarea.value = `Quero ajustar o pedido de ${preview.quantity} ${preview.itemName}`;
      }
      agentTextarea.focus();
      notify("Preview cancelado. Ajuste os detalhes e envie novamente.", "info");
    });

    return el("div", { class: "chat-cards-section" }, [card]);
  }

  function appendAssistantBubble(resp) {
    const modeDesc = describeAgentResponseMode(resp.responseMode);
    const modeBadgeClass =
      modeDesc.tone === "ok" ? "badge badge-ok" : modeDesc.tone === "warn" ? "badge badge-warn" : "badge badge-neutral";

    const quickReplies = Array.isArray(resp.quickReplies) ? resp.quickReplies.slice(0, 4) : [];
    const quickRepliesRow =
      quickReplies.length > 0
        ? el(
            "div",
            { class: "quick-replies", "aria-label": "Respostas rápidas" },
            quickReplies.map((opt) =>
              el("button", {
                type: "button",
                class: "chip-btn quick-reply-btn",
                text: String(opt.label || ""),
                onclick: () => {
                  if (agentSending) return;
                  const nextMsg = String(opt.message || "").trim();
                  if (!nextMsg) return;
                  submitAgentTurn(nextMsg, newIdempotencyKey());
                },
              }),
            ),
          )
        : null;

    const bubble = el("div", { class: "chat-bubble chat-bubble--assistant" }, [
      el("div", { class: "chat-bubble-meta" }, [
        el("strong", { text: "Assistente IA" }),
        el("span", { class: modeBadgeClass, text: modeDesc.label }),
        resp.status ? statusBadge(resp.status) : null,
        resp.beneficiaryTeam
          ? el("span", { class: "badge badge-neutral", text: `Time: ${resp.beneficiaryTeam}` })
          : null,
      ]),
      el("p", {
        class: "chat-bubble-text",
        text: stripPlainMarkdown(resp.justification || "Resposta recebida."),
      }),
      renderCatalogCards(resp.catalogOptions),
      renderBudgetCards(resp.budgetSummaries),
      renderOrderCards(resp.orderSummaries),
      renderCatalogInclusionCard(resp),
      renderConfirmationPreviewCard(resp),
      quickRepliesRow,
    ]);

    agentThread.append(bubble);
    disableSupersededConfirmationPreviews({ keepLatest: true });
    scrollThreadToBottom();
  }

  function createProgressBubble() {
    const currentLabel = el("p", { class: "chat-bubble-text", text: "Iniciando processamento..." });
    const stepList = el("ul", { class: "agent-step-list", "aria-label": "Etapas executadas" });
    const stepRows = new Map();
    const bubble = el(
      "div",
      {
        class: "chat-bubble chat-bubble--progress",
        role: "status",
        "aria-live": "polite",
        "aria-label": "Progresso da execução do agente",
      },
      [
        el("div", { class: "chat-bubble-meta" }, [
          el("span", { class: "agent-step-dot", "aria-hidden": "true" }),
          el("strong", { text: "Processando solicitação..." }),
        ]),
        currentLabel,
        stepList,
      ],
    );
    agentThread.append(bubble);
    scrollThreadToBottom();

    return {
      updateStep(stepEvent) {
        const key = String(stepEvent?.step || stepEvent?.label || "").trim();
        const label = String(stepEvent?.label || key || "Processando etapa...");
        const status = String(stepEvent?.status || "IN_PROGRESS").toUpperCase();
        const isDone = status === "COMPLETED" || status === "DONE";
        currentLabel.textContent = label;

        if (!key) {
          scrollThreadToBottom();
          return;
        }
        let row = stepRows.get(key);
        if (!row) {
          row = el("li", { class: "agent-step-item", text: label });
          stepRows.set(key, row);
          stepList.append(row);
        } else {
          row.textContent = label;
        }
        row.className = isDone ? "agent-step-item agent-step-item--done" : "agent-step-item agent-step-item--active";
        scrollThreadToBottom();
      },
      remove() {
        bubble.remove();
      },
    };
  }

  function appendInfoBubble(title, message) {
    const bubble = el("div", { class: "chat-bubble chat-bubble--info", role: "status" }, [
      el("div", { class: "chat-bubble-meta" }, [el("strong", { text: title })]),
      el("p", { class: "chat-bubble-text", text: message }),
    ]);
    agentThread.append(bubble);
    scrollThreadToBottom();
  }

  async function submitAgentTurn(messageText, idempotencyKey) {
    const cleanMessage = String(messageText || "").trim();
    if (!cleanMessage || agentSending) return;

    agentSending = true;
    const streamController = new AbortController();
    activeStreamController = streamController;
    const abortStream = () => streamController.abort();
    activeOrdersStreamAbort = abortStream;
    const turnGeneration = conversationResetGeneration;
    const originalText = agentSubmitBtn.textContent;
    agentSubmitBtn.disabled = true;
    agentSubmitBtn.textContent = "Enviando...";
    agentCancelBtn.classList.remove("hidden");
    disablePreviousQuickReplies();
    const newlySupersededCards = disableSupersededConfirmationPreviews({ keepLatest: false });
    appendUserBubble(cleanMessage);
    const progress = createProgressBubble();

    try {
      const payload = {
        requester: derivedRequester,
        message: cleanMessage,
        requireConfirmationPreview: true,
      };
      if (activeConversationId) {
        payload.conversationId = activeConversationId;
      }

      const resp = await api.streamAgentOrder(payload, {
        idempotencyKey,
        signal: streamController.signal,
        onStep: (stepEvent) => {
          if (!isActive() || turnGeneration !== conversationResetGeneration) return;
          progress.updateStep(stepEvent);
        },
      });
      progress.remove();
      if (!isActive() || turnGeneration !== conversationResetGeneration) return;

      if (resp.conversationId) {
        const nextMeta = resp.conversationId === activeConversationId ? activeConversationMeta : null;
        setActiveConversationId(resp.conversationId, nextMeta);
        loadConversationsHistory({ reset: true, restoreActive: false });
      }

      appendAssistantBubble(resp);

      const isQuery = resp.responseMode === "QUERY";
      const isClarification = resp.responseMode === "CLARIFICATION";
      const hasOrderCard = !isQuery && !isClarification;

      if (isQuery) {
        resultBox.className = "card result-card hidden";
        resultBox.replaceChildren();
        notify("Consulta concluída.", "info");
        agentTextarea.value = "";
      } else if (isClarification) {
        resultBox.className = "card result-card hidden";
        resultBox.replaceChildren();
        notify("Esclarecimento necessário.", "warn");
        agentTextarea.value = "";
      } else {
        const statusDesc = describeOrderStatus(resp.status);
        const bannerType = notificationTypeForStatus(resp.status);
        notify(
          `Agente respondeu: ${statusDesc.label}.`,
          bannerType,
          bannerType === "error" ? { ruleTriggered: resp.ruleTriggered } : {},
        );
        renderUnifiedResult({
          orderId: resp.purchaseOrderId ?? null,
          title:
            resp.purchaseOrderId != null
              ? `Resposta do agente (Pedido #${resp.purchaseOrderId})`
              : "Resposta do agente (Sem pedido gerado)",
          status: resp.status,
          expenseType: resp.expenseType,
          budgetState: resp.budgetState ?? null,
          requiredApproverRole: resp.requiredApproverRole,
          totalAmount: resp.totalAmount,
          ruleTriggered: resp.ruleTriggered,
          beneficiaryTeam: resp.beneficiaryTeam || null,
          reason: resp.justification || "",
          tokens: (resp.promptTokens || 0) + (resp.completionTokens || 0),
          estimatedCostUsd: resp.estimatedCostUsd ?? 0,
        });
        if (resp.status !== "REJECTED" && resp.status !== "NEEDS_CLARIFICATION") {
          agentTextarea.value = "";
        }
      }

      agentKey = newIdempotencyKey();
      if (hasOrderCard) {
        await loadOrdersTable({ isPostSubmitReload: true });
      }
    } catch (err) {
      progress.remove();
      if (isActive() && turnGeneration === conversationResetGeneration) {
        if (err?.code === "USER_ABORT") {
          if (!isConversationExpired(activeConversationMeta)) {
            restoreSupersededConfirmationPreviews(newlySupersededCards);
          }
          notify("Solicitação cancelada.", "info");
          appendInfoBubble("Solicitação cancelada", "A execução em andamento foi cancelada pelo usuário.");
        } else {
          const isResettable = err.status === 404 || err.ruleTriggered === "CONVERSATION_EXPIRED";
          if (!isResettable && !isConversationExpired(activeConversationMeta)) {
            restoreSupersededConfirmationPreviews(newlySupersededCards);
          }
          notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
          appendErrorBubble(err.message, err.ruleTriggered, isResettable);
        }
      }
    } finally {
      if (activeOrdersStreamAbort === abortStream) {
        activeOrdersStreamAbort = null;
      }
      if (activeStreamController === streamController) {
        activeStreamController = null;
        agentSending = false;
        agentCancelBtn.classList.add("hidden");
        agentSubmitBtn.disabled = isConversationExpired(activeConversationMeta);
        agentSubmitBtn.textContent = originalText;
      }
    }
  }

  agentForm.addEventListener("input", () => {
    agentKey = newIdempotencyKey();
  });
  agentForm.addEventListener("submit", async (e) => {
    e.preventDefault();
    const fd = new FormData(agentForm);
    await submitAgentTurn(String(fd.get("message") || ""), agentKey);
  });

  // Tab 2: Structured Order with Progressive Disclosure
  const directItemInput = el("input", {
    id: "direct-item",
    name: "itemName",
    list: "direct-item-list",
    autocomplete: "off",
    "aria-describedby": "direct-item-hint",
    required: true,
    placeholder: "ex: Notebook Dell",
  });
  const directItemList = el("datalist", { id: "direct-item-list" });
  const directItemHint = el("div", { id: "direct-item-hint", class: "lookup-hint hidden", "aria-live": "polite" });

  const directSupplierSelect = el(
    "select",
    {
      id: "direct-supplier",
      name: "supplierId",
      "aria-describedby": "direct-supplier-hint",
    },
    [el("option", { value: "", text: "Seleção automática (melhor cotação)" })],
  );
  const directSupplierHint = el("div", {
    id: "direct-supplier-hint",
    class: "lookup-hint hidden",
    "aria-live": "polite",
  });

  function formatSupplierOptionLabel(s) {
    const statusDesc = describeSupplierStatus(s.status);
    const infosecLabel = s.infosecValid ? "InfoSec OK" : s.infosecCertified ? "InfoSec vencido" : "Sem InfoSec";
    const dpaLabel = s.dpaSigned ? "DPA OK" : "Sem DPA";
    return `${s.name} — ${statusDesc.label} · ${infosecLabel} · ${dpaLabel}`;
  }

  function updateItemLookupHint() {
    const needle = directItemInput.value.trim().toLowerCase();
    const match = needle
      ? catalogItems.find(
          (c) =>
            String(c.itemName || "")
              .trim()
              .toLowerCase() === needle,
        )
      : null;
    if (!match) {
      directItemHint.className = "lookup-hint hidden";
      directItemHint.replaceChildren();
      return;
    }

    const badges = [];
    if (match.expenseType) {
      badges.push(el("span", { class: "badge", text: String(match.expenseType) }));
    }
    if (match.availableInternalQuantity > 0) {
      badges.push(
        el("span", {
          class: "badge badge-warn",
          text: `Estoque interno: ${match.availableInternalQuantity}`,
        }),
      );
    } else {
      badges.push(el("span", { class: "badge", text: "Sem estoque interno" }));
    }
    if (match.referenceUnitPrice !== null && match.referenceUnitPrice !== undefined) {
      badges.push(
        el("span", {
          class: "badge badge-ok num",
          text: `Ref.: ${formatMoney(match.referenceUnitPrice)}`,
        }),
      );
    }
    if (!match.sanctioned) {
      badges.push(el("span", { class: "badge badge-danger", text: "Não homologado (Shadow IT)" }));
    }

    const noteText =
      match.referenceUnitPrice !== null && match.referenceUnitPrice !== undefined
        ? "Valor apenas informativo — preço final, elegibilidade e alçada são recalculados no servidor."
        : "Sem cotação ativa de referência — elegibilidade e alçada são validadas no servidor.";

    directItemHint.className = match.sanctioned ? "lookup-hint" : "lookup-hint lookup-hint--danger";
    directItemHint.replaceChildren(
      el("div", { class: "lookup-hint-badges" }, badges),
      el("span", { class: "muted", text: noteText }),
    );
  }

  function updateSupplierLookupHint() {
    const selectedId = directSupplierSelect.value;
    const match = selectedId ? suppliers.find((s) => String(s.id) === selectedId) : null;
    if (!match) {
      directSupplierHint.className = "lookup-hint hidden";
      directSupplierHint.replaceChildren();
      return;
    }

    const statusDesc = describeSupplierStatus(match.status);
    const statusCls = statusDesc.tone === "ok" ? "badge badge-ok" : "badge badge-danger";
    const infosecCls = match.infosecValid ? "badge badge-ok" : "badge badge-warn";
    const infosecText = match.infosecValid
      ? "InfoSec válido"
      : match.infosecCertified
        ? "InfoSec vencido"
        : "Sem InfoSec";
    const dpaCls = match.dpaSigned ? "badge badge-ok" : "badge badge-warn";
    const dpaText = match.dpaSigned ? "DPA assinado" : "Sem DPA";

    directSupplierHint.className = match.status === "BLOCKED" ? "lookup-hint lookup-hint--danger" : "lookup-hint";
    directSupplierHint.replaceChildren(
      el("div", { class: "lookup-hint-badges" }, [
        el("span", { class: statusCls, text: statusDesc.label }),
        el("span", { class: infosecCls, text: infosecText }),
        el("span", { class: dpaCls, text: dpaText }),
      ]),
    );
  }

  function renderLookupOptions() {
    directItemList.replaceChildren(
      ...catalogItems.map((item) => {
        const parts = [];
        if (item.expenseType) parts.push(item.expenseType);
        if (item.availableInternalQuantity > 0) parts.push(`Estoque: ${item.availableInternalQuantity}`);
        if (item.referenceUnitPrice !== null && item.referenceUnitPrice !== undefined) {
          parts.push(`Ref. ${formatMoney(item.referenceUnitPrice)}`);
        }
        if (!item.sanctioned) parts.push("Não homologado");
        const optionLabel = parts.length ? `${item.itemName} — ${parts.join(" · ")}` : item.itemName;
        return el("option", { value: item.itemName, label: optionLabel });
      }),
    );

    const previousSupplierId = directSupplierSelect.value;
    directSupplierSelect.replaceChildren(
      el("option", { value: "", text: "Seleção automática (melhor cotação)" }),
      ...suppliers.map((s) =>
        el("option", {
          value: String(s.id),
          text: formatSupplierOptionLabel(s),
        }),
      ),
    );
    if (previousSupplierId && suppliers.some((s) => String(s.id) === previousSupplierId)) {
      directSupplierSelect.value = previousSupplierId;
    }
    updateItemLookupHint();
    updateSupplierLookupHint();
  }

  async function loadLookups() {
    const seq = ++lookupSeq;
    const [catalogRes, suppliersRes] = await Promise.allSettled([api.listCatalog(), api.listSuppliers()]);
    if (!isActive() || seq !== lookupSeq) return;
    catalogItems = catalogRes.status === "fulfilled" && Array.isArray(catalogRes.value) ? catalogRes.value : [];
    suppliers = suppliersRes.status === "fulfilled" && Array.isArray(suppliersRes.value) ? suppliersRes.value : [];
    const lookupErrors = [];
    if (catalogRes.status === "rejected" && catalogRes.reason?.status !== 401) {
      lookupErrors.push(`catálogo (${catalogRes.reason?.message || "erro"})`);
    }
    if (suppliersRes.status === "rejected" && suppliersRes.reason?.status !== 401) {
      lookupErrors.push(`fornecedores (${suppliersRes.reason?.message || "erro"})`);
    }
    if (lookupErrors.length) {
      notify(`Não foi possível carregar dados auxiliares: ${lookupErrors.join(", ")}.`, "warn");
    }
    renderLookupOptions();
  }

  directItemInput.addEventListener("input", updateItemLookupHint);
  directSupplierSelect.addEventListener("change", updateSupplierLookupHint);

  const directForm = el("form", { id: "structured-order-form" }, [
    sessionIdentityNote(session),
    buildReadOnlyIdentityRow("direct"),
    el("div", { class: "grid-2" }, [
      el("div", { class: "field" }, [
        el("label", { for: "direct-item", text: "Item" }),
        directItemInput,
        directItemList,
      ]),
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
    ]),
    directItemHint,
    el("details", { class: "disclosure" }, [
      el("summary", { text: "Opções avançadas (Fornecedor e Prazo SLA)" }),
      el("div", { class: "disclosure-body grid-2" }, [
        el("div", { class: "field" }, [
          el("label", { for: "direct-supplier", text: "Fornecedor (opcional)" }),
          directSupplierSelect,
          directSupplierHint,
        ]),
        el("div", { class: "field" }, [
          el("label", { for: "direct-sla", text: "Prazo máx. entrega (dias, opcional)" }),
          el("input", { id: "direct-sla", name: "maxDeliveryDays", type: "number", min: 1 }),
        ]),
      ]),
    ]),
    el("button", { type: "submit", class: "btn btn-primary", text: "Criar pedido estruturado" }),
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
      const bannerType = notificationTypeForStatus(order.status);
      notify(
        order.status === "REJECTED" && order.rejectionReason
          ? `Pedido #${order.id} rejeitado: ${order.rejectionReason}`
          : `Pedido #${order.id} processado (${statusDesc.label}).`,
        bannerType,
        order.status === "REJECTED" ? { ruleTriggered: order.ruleTriggered } : {},
      );
      renderUnifiedResult({
        orderId: order.id,
        title: `Resultado do pedido #${order.id}`,
        status: order.status,
        expenseType: order.expenseType,
        budgetState: order.budgetState,
        requiredApproverRole: order.requiredApproverRole,
        totalAmount: order.totalAmount,
        ruleTriggered: order.ruleTriggered,
        reason: order.rejectionReason || "",
        tokens: null,
        estimatedCostUsd: null,
      });
      if (order.status !== "REJECTED") {
        directForm.querySelector('input[name="itemName"]').value = "";
        directForm.querySelector('input[name="quantity"]').value = "1";
        directSupplierSelect.value = "";
        directForm.querySelector('input[name="maxDeliveryDays"]').value = "";
        updateItemLookupHint();
        updateSupplierLookupHint();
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

  // Tabbed Single Front Door Card
  const tabAgent = el("button", {
    id: "tab-agent",
    type: "button",
    class: "tab-btn",
    role: "tab",
    "aria-selected": "true",
    "aria-controls": "panel-agent",
    text: "Assistente IA",
  });
  const tabStructured = el("button", {
    id: "tab-structured",
    type: "button",
    class: "tab-btn",
    role: "tab",
    "aria-selected": "false",
    "aria-controls": "panel-structured",
    tabindex: "-1",
    text: "Pedido Estruturado",
  });
  const panelAgent = el("div", { id: "panel-agent", role: "tabpanel", "aria-labelledby": "tab-agent" }, [
    sessionIdentityNote(session),
    buildReadOnlyIdentityRow("agent"),
    agentWorkspace,
  ]);
  const panelStructured = el(
    "div",
    { id: "panel-structured", role: "tabpanel", "aria-labelledby": "tab-structured", hidden: "" },
    [directForm],
  );

  function activateTab(which, moveFocus = false) {
    const isAgent = which === "agent";
    tabAgent.setAttribute("aria-selected", isAgent ? "true" : "false");
    tabAgent.setAttribute("tabindex", isAgent ? "0" : "-1");
    tabStructured.setAttribute("aria-selected", isAgent ? "false" : "true");
    tabStructured.setAttribute("tabindex", isAgent ? "-1" : "0");
    if (isAgent) {
      panelAgent.removeAttribute("hidden");
      panelStructured.setAttribute("hidden", "");
      if (moveFocus) tabAgent.focus();
    } else {
      panelStructured.removeAttribute("hidden");
      panelAgent.setAttribute("hidden", "");
      if (moveFocus) tabStructured.focus();
    }
  }

  tabAgent.addEventListener("click", () => activateTab("agent"));
  tabStructured.addEventListener("click", () => activateTab("structured"));
  const tablist = el("div", { class: "tabs", role: "tablist", "aria-label": "Tipo de solicitação" }, [
    tabAgent,
    tabStructured,
  ]);
  tablist.addEventListener("keydown", (e) => {
    if (e.key === "ArrowRight" || e.key === "ArrowLeft") {
      e.preventDefault();
      activateTab(tabAgent.getAttribute("aria-selected") === "true" ? "structured" : "agent", true);
    }
  });

  const intakeCard = el("div", { class: "card intake-card" }, [tablist, panelAgent, panelStructured]);

  // Lateral Order Detail Drawer (native modal <dialog> with focus trap and inert background)
  function isDrawerOpen() {
    return Boolean(drawer.open || drawer.hasAttribute("open"));
  }

  function restoreTriggerFocus() {
    const trigger = lastTriggerEl;
    lastTriggerEl = null;
    if (trigger && typeof trigger.focus === "function" && document.body.contains(trigger)) {
      trigger.focus();
    }
  }

  function closeDrawer() {
    detailSeq += 1;
    if (typeof drawer.close === "function" && drawer.open) {
      drawer.close();
    } else {
      drawer.removeAttribute("open");
      restoreTriggerFocus();
    }
  }

  drawer.addEventListener("close", () => {
    detailSeq += 1;
    restoreTriggerFocus();
  });

  drawer.addEventListener("click", (e) => {
    // Clicking the native ::backdrop hits the <dialog> element itself outside its content rect.
    if (e.target === drawer) {
      closeDrawer();
    }
  });

  function makeDrawerCloseBtn() {
    return el("button", {
      type: "button",
      class: "btn-icon",
      "aria-label": "Fechar detalhe do pedido",
      text: "×",
      onclick: closeDrawer,
    });
  }

  async function openOrderDrawer(orderId, triggerEl = null) {
    const seq = ++detailSeq;
    lastTriggerEl = triggerEl || document.activeElement;
    const loadingCloseBtn = makeDrawerCloseBtn();
    drawer.replaceChildren(
      el("div", { class: "drawer-header" }, [
        el("h2", { id: "order-drawer-title", text: `Detalhe do pedido #${orderId}` }),
        loadingCloseBtn,
      ]),
      el("div", { class: "drawer-body" }, [skeletonLoader()]),
    );
    if (!isDrawerOpen()) {
      if (typeof drawer.showModal === "function") {
        drawer.showModal();
      } else {
        drawer.setAttribute("open", "");
      }
    }
    loadingCloseBtn.focus();

    const [orderRes, auditRes] = await Promise.allSettled([api.getOrder(orderId), api.listOrderAudit(orderId)]);
    if (!isActive() || seq !== detailSeq) return;

    if (orderRes.status !== "fulfilled") {
      const errCloseBtn = makeDrawerCloseBtn();
      drawer.replaceChildren(
        el("div", { class: "drawer-header" }, [
          el("h2", { id: "order-drawer-title", text: `Detalhe do pedido #${orderId}` }),
          errCloseBtn,
        ]),
        el("div", { class: "drawer-body" }, [errorOrAuthBlock(orderRes.reason, onOpenSession)]),
      );
      errCloseBtn.focus();
      return;
    }

    const order = orderRes.value;
    const ruleDesc = describeRuleTriggered(order.ruleTriggered);
    const expenseDesc = describeExpenseType(order.expenseType);
    const budgetDesc = describeBudgetState(order.budgetState);
    const reqRoleDesc = describeApproverRole(order.requiredApproverRole);
    const appRoleDesc = describeApproverRole(order.approvedRole);

    const gridItems = [
      ["Solicitante", order.requester || "-"],
      ["Departamento", order.department || "-"],
      ["Time beneficiário", order.beneficiaryTeam || "-"],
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

    let auditSectionBody;
    if (auditRes.status === "fulfilled") {
      const logs = Array.isArray(auditRes.value) ? auditRes.value : [];
      if (!logs.length) {
        auditSectionBody = el("p", { class: "muted", text: "Nenhum registro de auditoria para este pedido." });
      } else {
        auditSectionBody = el(
          "div",
          { class: "drawer-audit-list" },
          logs.map((log) => {
            const logRule = describeRuleTriggered(log.ruleTriggered);
            const totalTokens = (log.promptTokens || 0) + (log.completionTokens || 0);
            return el("div", { class: "drawer-audit-item" }, [
              el("div", { class: "drawer-audit-top" }, [
                el("div", { class: "actions" }, [buildActorBadge(log), statusBadge(log.decision)]),
                el("span", { class: "muted num", text: formatDateTime(log.createdAt) }),
              ]),
              el("div", {}, [
                el("strong", { text: logRule.label }),
                logRule.code ? el("span", { class: "code-hint", text: logRule.code }) : null,
              ]),
              log.agentJustification
                ? el("details", { class: "justification-details" }, [
                    el("summary", { text: "Ver justificativa" }),
                    el("div", { class: "justification-body", text: String(log.agentJustification) }),
                  ])
                : null,
              el("div", {
                class: "muted num",
                text: `Tokens: ${totalTokens} · Custo: ${log.estimatedCostUsd != null ? formatUsd(log.estimatedCostUsd) : "-"}`,
              }),
            ]);
          }),
        );
      }
    } else {
      auditSectionBody = el("p", {
        class: "muted",
        text: `Não foi possível carregar o histórico de auditoria: ${auditRes.reason?.message || "erro"}`,
      });
    }

    const loadedCloseBtn = makeDrawerCloseBtn();
    drawer.replaceChildren(
      el("div", { class: "drawer-header" }, [
        el("div", { class: "drawer-title-row" }, [
          el("h2", { id: "order-drawer-title", text: `Detalhe do pedido #${order.id}` }),
          statusBadge(order.status),
        ]),
        loadedCloseBtn,
      ]),
      el("div", { class: "drawer-body" }, [
        buildOrderStepper(order.status, order.approvedBy),
        order.rejectionReason
          ? el("div", { class: "callout callout--danger", text: `Motivo / Observação: ${order.rejectionReason}` })
          : null,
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
        el("div", { class: "drawer-section" }, [
          el("div", { class: "card-header" }, [
            el("h3", { text: "Histórico de auditoria" }),
            el("a", {
              class: "btn btn-secondary btn-link",
              href: `#audit?orderId=${encodeURIComponent(order.id)}`,
              text: "Ver trilha de auditoria",
            }),
          ]),
          auditSectionBody,
        ]),
      ]),
    );
    loadedCloseBtn.focus();
  }

  activeOrdersKeyHandler = (event) => {
    if (!document.body.contains(drawer)) {
      cleanupOrdersListeners();
      return;
    }
    const dialog = document.getElementById("session-dialog");
    if (dialog?.open) return;
    if (event.key === "Escape" && isDrawerOpen()) {
      event.preventDefault();
      closeDrawer();
    }
  };
  document.addEventListener("keydown", activeOrdersKeyHandler);

  // Enriched Orders Table with Search and Filters
  const listTitleEl = el("h2", { text: "Pedidos" });
  const searchInput = el("input", {
    id: "orders-search",
    type: "search",
    class: "toolbar-search",
    placeholder: "Buscar por item, solicitante, ID ou regra...",
    "aria-label": "Buscar pedidos",
  });
  const statusSelect = el(
    "select",
    { id: "orders-status-filter", class: "toolbar-select", "aria-label": "Filtrar por status" },
    [
      el("option", { value: "", text: "Todos os status" }),
      el("option", { value: "APPROVED", text: "Aprovado" }),
      el("option", { value: "PENDING_APPROVAL", text: "Aguardando aprovação" }),
      el("option", { value: "REJECTED", text: "Rejeitado" }),
      el("option", { value: "EXPIRED", text: "Expirado" }),
      el("option", { value: "NEEDS_CLARIFICATION", text: "Aguardando esclarecimento" }),
    ],
  );
  const expenseSelect = el(
    "select",
    { id: "orders-expense-filter", class: "toolbar-select", "aria-label": "Filtrar por classificação" },
    [
      el("option", { value: "", text: "Todas classificações" }),
      el("option", { value: "OPEX", text: "Custeio (OPEX)" }),
      el("option", { value: "CAPEX", text: "Investimento (CAPEX)" }),
    ],
  );
  const clearFiltersBtn = el("button", {
    type: "button",
    class: "btn btn-secondary",
    text: "Limpar filtros",
    onclick: () => {
      if (activeOrdersSearchTimer) {
        clearTimeout(activeOrdersSearchTimer);
        activeOrdersSearchTimer = null;
      }
      searchQuery = "";
      statusFilter = "";
      expenseFilter = "";
      searchInput.value = "";
      statusSelect.value = "";
      expenseSelect.value = "";
      renderOrdersTable();
    },
  });

  searchInput.addEventListener("input", () => {
    if (activeOrdersSearchTimer) {
      clearTimeout(activeOrdersSearchTimer);
    }
    activeOrdersSearchTimer = setTimeout(() => {
      activeOrdersSearchTimer = null;
      if (!isActive() || !document.body.contains(searchInput)) return;
      searchQuery = searchInput.value.trim().toLowerCase();
      renderOrdersTable();
    }, SEARCH_DEBOUNCE_MS);
  });
  statusSelect.addEventListener("change", () => {
    statusFilter = statusSelect.value;
    renderOrdersTable();
  });
  expenseSelect.addEventListener("change", () => {
    expenseFilter = expenseSelect.value;
    renderOrdersTable();
  });

  const tableHost = el("div", {});
  const listContainer = el("div", { class: "card" }, [
    el("div", { class: "card-header" }, [
      listTitleEl,
      el("button", {
        type: "button",
        class: "btn btn-secondary",
        text: "Atualizar",
        onclick: () => loadOrdersTable(),
      }),
    ]),
    el("div", { class: "toolbar" }, [searchInput, statusSelect, expenseSelect, clearFiltersBtn]),
    tableHost,
  ]);

  function getFilteredOrders() {
    return allOrders.filter((o) => {
      if (statusFilter && String(o.status || "").toUpperCase() !== statusFilter) return false;
      if (expenseFilter && String(o.expenseType || "").toUpperCase() !== expenseFilter) return false;
      if (searchQuery) {
        const hay = [o.id, o.itemName, o.requester, o.department, o.ruleTriggered, o.approvedBy]
          .filter((v) => v !== null && v !== undefined)
          .join(" ")
          .toLowerCase();
        if (!hay.includes(searchQuery)) return false;
      }
      return true;
    });
  }

  function renderOrdersTable() {
    const filtered = getFilteredOrders();
    const isFiltered = Boolean(searchQuery || statusFilter || expenseFilter);
    listTitleEl.textContent = isFiltered
      ? `Pedidos (${filtered.length} de ${allOrders.length})`
      : `Pedidos (${allOrders.length})`;

    const rows = filtered.length
      ? filtered.map((o) => {
          const row = el(
            "tr",
            {
              class: "row-clickable",
              onclick: (e) => {
                if (e.target.closest("button, a")) return;
                openOrderDrawer(o.id, row.querySelector("button") || row);
              },
            },
            [
              el("td", { class: "mono num", text: `#${o.id}` }),
              el("td", {}, [
                el("span", { text: o.itemName || "-" }),
                o.quantity != null ? el("span", { class: "code-hint num", text: `Qtd: ${o.quantity}` }) : null,
              ]),
              el("td", { text: o.requester || "-" }),
              el("td", {}, [
                o.expenseType
                  ? el("span", {
                      class: "badge",
                      title: describeExpenseType(o.expenseType).label,
                      text: String(o.expenseType),
                    })
                  : el("span", { class: "muted", text: "-" }),
              ]),
              el("td", {}, [
                (() => {
                  if (!o.budgetState) return el("span", { class: "muted", text: "-" });
                  const desc = describeBudgetState(o.budgetState);
                  const cls = desc.tone === "neutral" ? "badge" : `badge badge-${desc.tone}`;
                  return el("span", { class: cls, title: String(o.budgetState), text: desc.label });
                })(),
              ]),
              el("td", { class: "num", text: formatMoney(o.unitPrice) }),
              el("td", { class: "num", text: formatMoney(o.totalAmount) }),
              el("td", {}, [statusBadge(o.status)]),
              el("td", { text: o.requiredApproverRole ? describeApproverRole(o.requiredApproverRole).label : "-" }),
              el("td", { text: o.approvedBy || "-" }),
              el("td", { class: "num", text: formatDateTime(o.createdAt) }),
              el("td", {}, [
                el("button", {
                  type: "button",
                  class: "btn btn-secondary",
                  text: "Ver detalhe",
                  onclick: (e) => openOrderDrawer(o.id, e.currentTarget),
                }),
              ]),
            ],
          );
          return row;
        })
      : [emptyRow(12, "Nenhum pedido encontrado.")];

    tableHost.replaceChildren(
      buildTable(
        [
          "ID",
          "Item",
          "Solicitante",
          "Classificação",
          "Orçamento",
          "Preço unit.",
          "Total",
          "Status",
          "Alçada",
          "Decidido por",
          "Criado em",
          "Ações",
        ],
        rows,
      ),
    );
  }

  async function loadOrdersTable({ isPostSubmitReload = false } = {}) {
    const seq = ++tableSeq;
    tableHost.replaceChildren(skeletonLoader());
    try {
      const orders = await api.listOrders();
      if (!isActive() || seq !== tableSeq) return;
      allOrders = Array.isArray(orders) ? orders : [];
      if (typeof options.onPendingCountChange === "function") {
        let pendingCount = allOrders.filter((o) => String(o.status || "").includes("PENDING")).length;
        if (allOrders.length >= ORDERS_DEFAULT_LIMIT) {
          try {
            const pendingRows = await api.listOrders({
              status: "PENDING_APPROVAL",
              limit: PENDING_APPROVALS_LIMIT,
            });
            if (!isActive() || seq !== tableSeq) return;
            pendingCount = (Array.isArray(pendingRows) ? pendingRows : []).filter((o) =>
              String(o.status || "").includes("PENDING"),
            ).length;
          } catch {
            // Keep count derived from loaded orders page if pending-status refresh fails.
          }
        }
        options.onPendingCountChange(pendingCount);
      }
      renderOrdersTable();
    } catch (err) {
      if (!isActive() || seq !== tableSeq) return;
      if (typeof options.onPendingCountChange === "function") {
        options.onPendingCountChange(0);
      }
      if (isPostSubmitReload) {
        notify(`Pedido processado, mas falhou ao atualizar a lista: ${err.message}`, "warn");
      }
      tableHost.replaceChildren(errorOrAuthBlock(err, onOpenSession));
    }
  }

  root.append(intakeCard, resultBox, listContainer, drawer);
  await Promise.all([loadOrdersTable(), loadLookups(), loadConversationsHistory({ reset: true, restoreActive: true })]);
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

  const kpiHost = el("div", { class: "kpi-grid" });
  const budgetsHost = el("div", {});
  const inventoryCard = el("div", { class: "card" });
  const header = el("div", { class: "page-header" }, [
    el("h2", { text: "Orçamento & Estoque" }),
    el("button", { type: "button", class: "btn btn-secondary", text: "Atualizar", onclick: loadAll }),
  ]);
  const rn03Note = el("div", { class: "callout callout--info" }, [
    el("strong", { text: "Regra de Estoque Interno (RN-03): " }),
    "Antes de aprovar qualquer compra externa ou debitar o orçamento, a política verifica o pool interno (",
    el("span", { class: "mono", text: "HARDWARE_STOCK" }),
    " e ",
    el("span", { class: "mono", text: "SAAS_LICENSE_POOL" }),
    "). Se houver saldo suficiente, o pedido é rejeitado com ",
    el("span", { class: "mono", text: "INTERNAL_STOCK_OR_LICENSE_AVAILABLE" }),
    " indicando a origem disponível.",
  ]);

  root.append(header, kpiHost, budgetsHost, rn03Note, inventoryCard);
  let resourcesSeq = 0;

  function renderKpiCard(label, value, sub, dataKey) {
    return el("div", { class: "kpi-card" }, [
      el("div", { class: "kpi-label", text: label }),
      el("div", { class: "kpi-value num", "data-kpi": dataKey, text: value }),
      sub ? el("div", { class: "kpi-sub", text: sub }) : null,
    ]);
  }

  function renderBudgetCard(budget) {
    const seg = computeBudgetSegments(budget);
    const expenseDesc = describeExpenseType(budget.expenseType);
    const badgeClass =
      seg.healthTone === "danger"
        ? "badge badge-danger"
        : seg.healthTone === "warn"
          ? "badge badge-warn"
          : "badge badge-ok";
    const utilClass = `util--${seg.healthTone}`;
    const barLabel = `${expenseDesc.label}: ${seg.usedPct}% utilizado (Gasto ${formatMoney(seg.spent)}, Reservado ${formatMoney(seg.reserved)}, Disponível ${formatMoney(seg.available)})`;

    return el("div", { class: "budget-card", "data-expense-type": String(budget.expenseType || "") }, [
      el("div", { class: "budget-card-header" }, [
        el("div", {}, [
          el("h3", { class: "budget-card-title", text: expenseDesc.label }),
          el("span", { class: "code-hint", text: `Depto: ${budget.department || "-"} · ${expenseDesc.code || "-"}` }),
        ]),
        el("span", { class: badgeClass, text: `${seg.healthLabel} · ${seg.usedPct}%` }),
      ]),
      el("div", { class: "seg-bar", role: "img", "aria-label": barLabel }, [
        el("div", {
          class: `seg-spent ${utilClass}`,
          style: `width: ${seg.spentPct.toFixed(2)}%`,
          title: `Gasto: ${formatMoney(seg.spent)}`,
        }),
        el("div", {
          class: "seg-reserved",
          style: `width: ${seg.reservedPct.toFixed(2)}%`,
          title: `Reservado (Hold): ${formatMoney(seg.reserved)}`,
        }),
        el("div", {
          class: "seg-available",
          style: `width: ${seg.availablePct.toFixed(2)}%`,
          title: `Disponível: ${formatMoney(seg.available)}`,
        }),
      ]),
      el("div", { class: "bar-legend" }, [
        el("span", {}, [el("span", { class: `legend-dot legend-dot--${seg.healthTone}` }), "Gasto"]),
        el("span", {}, [el("span", { class: "legend-dot legend-dot--reserved" }), "Reservado (Hold)"]),
        el("span", {}, [el("span", { class: "legend-dot legend-dot--available" }), "Disponível"]),
      ]),
      el("div", { class: "budget-metrics" }, [
        el("div", {}, [
          el("div", { class: "budget-metric-label", text: "Orçamento Total" }),
          el("div", { class: "budget-metric-value", text: formatMoney(budget.totalBudget) }),
        ]),
        el("div", {}, [
          el("div", { class: "budget-metric-label", text: "Disponível" }),
          el("div", { class: "budget-metric-value", text: formatMoney(budget.availableBudget) }),
        ]),
        el("div", {}, [
          el("div", { class: "budget-metric-label", text: "Gasto" }),
          el("div", { class: "budget-metric-value", text: formatMoney(budget.spentBudget) }),
        ]),
        el("div", {}, [
          el("div", { class: "budget-metric-label", text: "Reservado (Hold)" }),
          el("div", { class: "budget-metric-value", text: formatMoney(budget.reservedBudget) }),
        ]),
      ]),
    ]);
  }

  async function loadAll() {
    const seq = ++resourcesSeq;
    const session = decodeJwtSession(getToken());
    const department = session?.validFormat && session.departmentId !== "-" ? session.departmentId : undefined;

    kpiHost.replaceChildren(
      renderKpiCard("Orçamento Disponível", "-", "Carregando...", "available-budget"),
      renderKpiCard("Reservado / Hold", "-", "Carregando...", "reserved-budget"),
      renderKpiCard("Pedidos Pendentes", "-", "Fila humana", "pending-orders"),
      renderKpiCard("Exceções / Rejeições", "-", "Rejeitados ou expirados", "exception-orders"),
    );
    budgetsHost.replaceChildren(el("div", { class: "card" }, [el("h2", { text: "CAPEX vs. OPEX" }), skeletonLoader()]));
    inventoryCard.replaceChildren(
      el("div", { class: "card-header" }, [el("h2", { text: "Estoque interno" })]),
      skeletonLoader(),
    );

    const [budgetsRes, invRes, ordersRes] = await Promise.allSettled([
      api.listBudgets(department),
      api.listInventory(),
      api.listOrders(),
    ]);
    if (!isActive() || seq !== resourcesSeq) return;

    let totalAvailable = null;
    let totalReserved = null;
    if (budgetsRes.status === "fulfilled") {
      const items = Array.isArray(budgetsRes.value) ? budgetsRes.value : [];
      totalAvailable = items.reduce((acc, b) => acc + (Number(b.availableBudget) || 0), 0);
      totalReserved = items.reduce((acc, b) => acc + (Number(b.reservedBudget) || 0), 0);

      const ordered = [...items].sort((a, b) => {
        const rank = (t) => (t === "CAPEX" ? 0 : t === "OPEX" ? 1 : 2);
        return rank(a.expenseType) - rank(b.expenseType);
      });

      if (ordered.length) {
        budgetsHost.replaceChildren(el("div", { class: "budget-grid" }, ordered.map(renderBudgetCard)));
      } else {
        budgetsHost.replaceChildren(
          el("div", { class: "card" }, [
            el("h2", { text: "CAPEX vs. OPEX" }),
            el("p", { class: "muted", text: "Nenhum orçamento cadastrado." }),
          ]),
        );
      }
    } else {
      budgetsHost.replaceChildren(
        el("div", { class: "card" }, [
          el("h2", { text: "Orçamento CAPEX vs. OPEX" }),
          errorOrAuthBlock(budgetsRes.reason, onOpenSession),
        ]),
      );
    }

    let pendingCount = "-";
    let exceptionCount = "-";
    if (ordersRes.status === "fulfilled") {
      const orders = Array.isArray(ordersRes.value) ? ordersRes.value : [];
      let pending = orders.filter((o) => String(o.status || "").includes("PENDING")).length;
      if (orders.length >= ORDERS_DEFAULT_LIMIT) {
        try {
          const pendingRows = await api.listOrders({
            status: "PENDING_APPROVAL",
            limit: PENDING_APPROVALS_LIMIT,
          });
          if (!isActive() || seq !== resourcesSeq) return;
          pending = (Array.isArray(pendingRows) ? pendingRows : []).filter((o) =>
            String(o.status || "").includes("PENDING"),
          ).length;
        } catch {
          // Keep count derived from loaded orders page if pending-status refresh fails.
        }
      }
      const exceptions = orders.filter((o) => {
        const st = String(o.status || "").toUpperCase();
        return st === "REJECTED" || st === "DENIED" || st === "APPROVAL_DENIED" || st === "EXPIRED";
      }).length;
      pendingCount = String(pending);
      exceptionCount = String(exceptions);
      if (typeof options.onPendingCountChange === "function") {
        options.onPendingCountChange(pending);
      }
    }

    kpiHost.replaceChildren(
      renderKpiCard(
        "Orçamento Disponível",
        totalAvailable !== null ? formatMoney(totalAvailable) : "-",
        department ? `Departamento: ${department}` : "Todos os departamentos",
        "available-budget",
      ),
      renderKpiCard(
        "Reservado / Hold",
        totalReserved !== null ? formatMoney(totalReserved) : "-",
        "Aguardando decisão humana",
        "reserved-budget",
      ),
      renderKpiCard("Pedidos Pendentes", pendingCount, "Aguardando aprovação (global)", "pending-orders"),
      renderKpiCard(
        "Exceções / Rejeições",
        exceptionCount,
        "Rejeitados, negados ou expirados (global)",
        "exception-orders",
      ),
    );

    if (invRes.status === "fulfilled") {
      const items = Array.isArray(invRes.value) ? invRes.value : [];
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
        el("div", { class: "card-header" }, [el("h2", { text: `Estoque interno (${items.length})` })]),
        buildTable(["ID", "Chave", "Tipo", "Qtd disponível", "Origem"], rows),
      );
    } else {
      inventoryCard.replaceChildren(
        el("div", { class: "card-header" }, [el("h2", { text: "Estoque interno" })]),
        errorOrAuthBlock(invRes.reason, onOpenSession),
      );
    }
  }

  await loadAll();
}

const POSITIVE_INTEGER_RE = /^[1-9]\d*$/;

export async function renderAuditView(root, notify, onOpenSession, options = {}) {
  const isActive = options.isActive || (() => true);
  root.replaceChildren();

  const rawInitial = String(options.initialOrderId || "").trim();
  let currentOrderId = POSITIVE_INTEGER_RE.test(rawInitial) ? rawInitial : "";
  let decisionFilter = "";
  let ruleFilter = "";
  let loadedLogs = [];
  let auditSeq = 0;

  const titleEl = el("h2", { text: "Trilha de auditoria" });
  const kpiHost = el("div", { class: "kpi-grid" });

  const filterInput = el("input", {
    id: "audit-order-filter",
    type: "number",
    min: 1,
    step: 1,
    class: "audit-filter-input",
    placeholder: "Filtrar por ID do pedido",
    "aria-label": "Filtrar por ID do pedido",
    value: currentOrderId,
  });

  const decisionSelect = el(
    "select",
    { id: "audit-decision-filter", class: "toolbar-select", "aria-label": "Filtrar por decisão ou ator" },
    [
      el("option", { value: "", text: "Todos os atores/decisões" }),
      el("option", { value: "AUTO", text: "Automático" }),
      el("option", { value: "HUMAN", text: "Humano" }),
      el("option", { value: "EXPIRED", text: "Expirado" }),
      el("option", { value: "DENIED", text: "Negado" }),
      el("option", { value: "CLARIFY", text: "Esclarecimento" }),
    ],
  );

  const ruleSelect = el(
    "select",
    { id: "audit-rule-filter", class: "toolbar-select", "aria-label": "Filtrar por regra" },
    [el("option", { value: "", text: "Todas as regras" })],
  );

  function syncHash(orderId) {
    const desired = orderId ? `#audit?orderId=${encodeURIComponent(orderId)}` : "#audit";
    if (location.hash !== desired && typeof history.replaceState === "function") {
      history.replaceState(null, "", desired);
    }
  }

  function renderAuditKpis(logs) {
    const totalTokens = logs.reduce(
      (acc, l) => acc + (Number(l.promptTokens) || 0) + (Number(l.completionTokens) || 0),
      0,
    );
    const totalCost = logs.reduce((acc, l) => acc + (Number(l.estimatedCostUsd) || 0), 0);
    const humanCount = logs.filter((l) => describeAuditActor(l).key === "HUMAN").length;

    const card = (label, value, key) =>
      el("div", { class: "kpi-card audit-kpi-card" }, [
        el("div", { class: "kpi-label", text: label }),
        el("div", { class: "kpi-value num", "data-kpi": key, text: value }),
      ]);

    kpiHost.replaceChildren(
      card("Registros exibidos", String(logs.length), "audit-count"),
      card("Tokens totais", String(totalTokens), "audit-tokens"),
      card("Custo estimado (USD)", formatUsd(totalCost), "audit-cost"),
      card("Decisões humanas", String(humanCount), "audit-human"),
    );
  }

  function populateRuleOptions(logs) {
    const rules = Array.from(new Set(logs.map((l) => l.ruleTriggered).filter(Boolean))).sort();
    const prev = ruleFilter;
    ruleSelect.replaceChildren(
      el("option", { value: "", text: "Todas as regras" }),
      ...rules.map((code) => {
        const desc = describeRuleTriggered(code);
        return el("option", { value: code, text: `${desc.label} (${code})` });
      }),
    );
    if (prev && rules.includes(prev)) {
      ruleSelect.value = prev;
    } else {
      ruleFilter = "";
      ruleSelect.value = "";
    }
  }

  function getFilteredLogs() {
    return loadedLogs.filter((l) => {
      if (decisionFilter && describeAuditActor(l).key !== decisionFilter) return false;
      if (ruleFilter && String(l.ruleTriggered || "") !== ruleFilter) return false;
      return true;
    });
  }

  function renderAuditTable() {
    const filtered = getFilteredLogs();
    const hasClientFilter = Boolean(decisionFilter || ruleFilter);
    titleEl.textContent = hasClientFilter
      ? `Trilha de auditoria (${filtered.length} de ${loadedLogs.length})`
      : `Trilha de auditoria (${loadedLogs.length})`;
    renderAuditKpis(filtered);

    const rows = filtered.length
      ? filtered.map((l) => {
          const promptTokens = Number(l.promptTokens) || 0;
          const completionTokens = Number(l.completionTokens) || 0;
          const totalTokens = promptTokens + completionTokens;
          return el("tr", {}, [
            el("td", { class: "mono num", text: `#${l.id}` }),
            el("td", { class: "mono num" }, [
              l.purchaseOrderId
                ? el("button", {
                    type: "button",
                    class: "link-btn mono num",
                    title: `Filtrar auditoria do pedido #${l.purchaseOrderId}`,
                    text: `#${l.purchaseOrderId}`,
                    onclick: () => {
                      const nextId = String(l.purchaseOrderId);
                      currentOrderId = nextId;
                      filterInput.value = nextId;
                      syncHash(nextId);
                      load(nextId);
                    },
                  })
                : "-",
            ]),
            el("td", { class: "num", text: formatDateTime(l.createdAt) }),
            el("td", {}, [
              el("div", { class: "actor-cell" }, [
                el("div", { class: "actions" }, [buildActorBadge(l), statusBadge(l.decision)]),
                l.requester ? el("span", { class: "code-hint", text: `Solic.: ${l.requester}` }) : null,
              ]),
            ]),
            el("td", { class: "mono num", text: l.supplierId != null ? `#${l.supplierId}` : "-" }),
            ruleCell(l.ruleTriggered),
            buildJustificationCell(l.agentJustification),
            el("td", {
              class: "num",
              title: `Prompt: ${promptTokens} · Completion: ${completionTokens}`,
              text: String(totalTokens),
            }),
            el("td", { class: "mono num", text: l.estimatedCostUsd != null ? formatUsd(l.estimatedCostUsd) : "-" }),
          ]);
        })
      : [emptyRow(9, "Nenhum registro de auditoria encontrado.")];

    bodyContainer.replaceChildren(
      buildTable(
        [
          "ID",
          "Pedido",
          "Data/Hora",
          "Ator / Decisão",
          "Fornecedor",
          "Regra",
          "Justificativa",
          "Tokens",
          "Custo (USD)",
        ],
        rows,
      ),
    );
  }

  const filterForm = el("form", { class: "audit-filter-form" }, [
    filterInput,
    el("button", { type: "submit", class: "btn btn-secondary", text: "Filtrar" }),
    decisionSelect,
    ruleSelect,
    el("button", {
      type: "button",
      class: "btn btn-secondary",
      text: "Limpar",
      onclick: () => {
        filterInput.value = "";
        decisionSelect.value = "";
        ruleSelect.value = "";
        currentOrderId = "";
        decisionFilter = "";
        ruleFilter = "";
        syncHash("");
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
      syncHash("");
      load("");
      return;
    }
    if (!POSITIVE_INTEGER_RE.test(raw)) {
      notify("Informe um ID de pedido inteiro positivo.", "error");
      filterInput.focus();
      return;
    }
    currentOrderId = raw;
    syncHash(currentOrderId);
    load(currentOrderId);
  });

  decisionSelect.addEventListener("change", () => {
    decisionFilter = decisionSelect.value;
    renderAuditTable();
  });
  ruleSelect.addEventListener("change", () => {
    ruleFilter = ruleSelect.value;
    renderAuditTable();
  });

  const bodyContainer = el("div", {});
  const card = el("div", { class: "card" }, [
    el("div", { class: "card-header" }, [titleEl]),
    el("div", { class: "toolbar" }, [filterForm]),
    bodyContainer,
  ]);
  root.append(kpiHost, card);

  async function load(orderId = "") {
    const seq = ++auditSeq;
    titleEl.textContent = "Trilha de auditoria";
    bodyContainer.replaceChildren(skeletonLoader());
    try {
      const logs = orderId ? await api.listOrderAudit(orderId) : await api.listAudit();
      if (!isActive() || seq !== auditSeq) return;
      loadedLogs = Array.isArray(logs) ? logs : [];
      populateRuleOptions(loadedLogs);
      renderAuditTable();
    } catch (err) {
      if (!isActive() || seq !== auditSeq) return;
      loadedLogs = [];
      populateRuleOptions([]);
      renderAuditKpis([]);
      if (err?.status !== 401) {
        notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
      }
      bodyContainer.replaceChildren(errorOrAuthBlock(err, onOpenSession));
    }
  }

  await load(currentOrderId);
}

export async function renderSuppliersView(root, notify, onOpenSession, options = {}) {
  const isActive = options.isActive || (() => true);
  cleanupSuppliersListeners();
  root.replaceChildren();

  const session = decodeJwtSession(getToken());
  const isAdminUx = isMasterDataAdminSession(session);

  let suppliers = [];
  let catalogItems = [];
  let selectedId = null;
  let selectedQuotes = [];
  let loadingQuotes = false;
  let searchQuery = "";
  let editingQuoteId = null;
  let showNewSupplierForm = false;
  let showNewCatalogForm = false;
  let listSeq = 0;
  let quotesSeq = 0;
  let sidebarSearchEl = null;
  let sidebarListEl = null;
  let detailHostEl = null;

  const wrapper = el("div", { id: "suppliers-view" });
  const headerActions = el("div", { class: "actions" }, [
    isAdminUx
      ? el("button", {
          type: "button",
          class: "btn btn-secondary",
          text: "Novo item de catálogo",
          onclick: () => {
            showNewCatalogForm = !showNewCatalogForm;
            if (showNewCatalogForm) showNewSupplierForm = false;
            renderTopForms();
          },
        })
      : null,
    isAdminUx
      ? el("button", {
          type: "button",
          class: "btn btn-primary",
          text: "Novo fornecedor",
          onclick: () => {
            showNewSupplierForm = !showNewSupplierForm;
            if (showNewSupplierForm) showNewCatalogForm = false;
            renderTopForms();
          },
        })
      : null,
    el("button", {
      type: "button",
      class: "btn btn-secondary",
      text: "Atualizar",
      onclick: () => loadAll({ preserveSelection: true }),
    }),
  ]);

  const pageHeader = el("div", { class: "page-header" }, [
    el("h2", { text: "Fornecedores & Catálogo" }),
    headerActions,
  ]);
  const roleHint = !isAdminUx
    ? el("div", {
        class: "callout callout--info",
        text: "Modo consulta: criação e edição de fornecedores, catálogo e cotações exigem papel Diretor de TI (IT_DIRECTOR) ou Administrador (ADMIN) validado no servidor.",
      })
    : null;

  const topFormsHost = el("div", { id: "suppliers-top-forms" });
  const bodyHost = el("div", {});
  const inclusionQueueHost = el("div", { id: "catalog-inclusion-queue-host" });
  let inclusionRequests = [];
  let inclusionQueueError = null;
  wrapper.append(pageHeader, roleHint, topFormsHost, bodyHost, inclusionQueueHost);
  root.append(wrapper);

  function renderTopForms() {
    topFormsHost.replaceChildren();
    if (!isAdminUx) return;

    if (showNewSupplierForm) {
      const nameInput = el("input", { id: "new-supplier-name", name: "name", required: true, maxlength: 150 });
      const statusSelect = el("select", { id: "new-supplier-status", name: "status" }, [
        el("option", { value: "ACTIVE", text: "Homologado (ACTIVE)" }),
        el("option", { value: "BLOCKED", text: "Bloqueado (BLOCKED)" }),
      ]);
      const infosecCheck = el("input", {
        id: "new-supplier-infosec",
        name: "infosecCertified",
        type: "checkbox",
        checked: "",
      });
      const expiresInput = el("input", { id: "new-supplier-expires", name: "infosecExpiresAt", type: "date" });
      const dpaCheck = el("input", { id: "new-supplier-dpa", name: "dpaSigned", type: "checkbox" });

      const form = el("form", { id: "new-supplier-form", class: "inline-form-card" }, [
        el("div", { class: "card-header" }, [
          el("h3", { text: "Novo fornecedor" }),
          el("button", {
            type: "button",
            class: "btn btn-secondary",
            text: "Cancelar",
            onclick: () => {
              showNewSupplierForm = false;
              renderTopForms();
            },
          }),
        ]),
        el("div", { class: "grid-2" }, [
          el("div", { class: "field" }, [el("label", { for: "new-supplier-name", text: "Nome" }), nameInput]),
          el("div", { class: "field" }, [el("label", { for: "new-supplier-status", text: "Status" }), statusSelect]),
        ]),
        el("div", { class: "grid-2" }, [
          el("div", { class: "field" }, [
            el("label", { for: "new-supplier-expires", text: "Validade InfoSec (opcional)" }),
            expiresInput,
          ]),
          el("div", { class: "checkbox-row" }, [
            el("label", { class: "checkbox-label" }, [infosecCheck, document.createTextNode("Certificado InfoSec")]),
            el("label", { class: "checkbox-label" }, [dpaCheck, document.createTextNode("DPA assinado")]),
          ]),
        ]),
        el("div", { class: "actions" }, [
          el("button", { type: "submit", class: "btn btn-primary", text: "Salvar fornecedor" }),
        ]),
      ]);

      form.addEventListener("submit", async (e) => {
        e.preventDefault();
        const btn = form.querySelector('button[type="submit"]');
        btn.disabled = true;
        try {
          const created = await api.createSupplier({
            name: nameInput.value.trim(),
            status: statusSelect.value,
            infosecCertified: infosecCheck.checked,
            infosecExpiresAt: expiresInput.value || null,
            dpaSigned: dpaCheck.checked,
          });
          if (!isActive()) return;
          notify(`Fornecedor "${created.name}" criado com sucesso.`, "ok");
          showNewSupplierForm = false;
          selectedId = created.id;
          renderTopForms();
          await loadAll({ preserveSelection: true });
        } catch (err) {
          if (isActive()) {
            notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
          }
        } finally {
          btn.disabled = false;
        }
      });

      topFormsHost.append(form);
    }

    if (showNewCatalogForm) {
      const itemNameInput = el("input", { id: "new-catalog-name", name: "itemName", required: true, maxlength: 200 });
      const categorySelect = el(
        "select",
        { id: "new-catalog-category", name: "category" },
        ["HARDWARE", "PERIPHERAL", "SAAS", "CLOUD", "SERVICE"].map((c) =>
          el("option", { value: c, text: `${describeItemCategory(c).label} (${c})` }),
        ),
      );
      const capabilityInput = el("input", {
        id: "new-catalog-capability",
        name: "capabilityKey",
        required: true,
        maxlength: 100,
        placeholder: "ex: project-tracking",
      });
      const billingSelect = el(
        "select",
        { id: "new-catalog-billing", name: "billingCycle" },
        ["ONE_TIME", "MONTHLY", "ANNUAL"].map((b) =>
          el("option", { value: b, text: `${describeBillingCycle(b).label} (${b})` }),
        ),
      );
      const dataClassSelect = el(
        "select",
        { id: "new-catalog-data-class", name: "dataClassification" },
        ["PUBLIC", "INTERNAL", "CONFIDENTIAL", "RESTRICTED_PII"].map((d) =>
          el("option", { value: d, text: `${describeDataClassification(d).label} (${d})` }),
        ),
      );
      const sanctionedCheck = el("input", {
        id: "new-catalog-sanctioned",
        name: "sanctioned",
        type: "checkbox",
        checked: "",
      });

      const form = el("form", { id: "new-catalog-form", class: "inline-form-card" }, [
        el("div", { class: "card-header" }, [
          el("h3", { text: "Novo item de catálogo" }),
          el("button", {
            type: "button",
            class: "btn btn-secondary",
            text: "Cancelar",
            onclick: () => {
              showNewCatalogForm = false;
              renderTopForms();
            },
          }),
        ]),
        el("div", { class: "grid-2" }, [
          el("div", { class: "field" }, [
            el("label", { for: "new-catalog-name", text: "Nome do item" }),
            itemNameInput,
          ]),
          el("div", { class: "field" }, [
            el("label", { for: "new-catalog-capability", text: "Capability key" }),
            capabilityInput,
          ]),
        ]),
        el("div", { class: "grid-2" }, [
          el("div", { class: "field" }, [
            el("label", { for: "new-catalog-category", text: "Categoria" }),
            categorySelect,
          ]),
          el("div", { class: "field" }, [
            el("label", { for: "new-catalog-billing", text: "Ciclo de cobrança" }),
            billingSelect,
          ]),
        ]),
        el("div", { class: "grid-2" }, [
          el("div", { class: "field" }, [
            el("label", { for: "new-catalog-data-class", text: "Classificação de dados" }),
            dataClassSelect,
          ]),
          el("div", { class: "checkbox-row" }, [
            el("label", { class: "checkbox-label" }, [sanctionedCheck, document.createTextNode("Item homologado")]),
          ]),
        ]),
        el("div", { class: "actions" }, [
          el("button", { type: "submit", class: "btn btn-primary", text: "Salvar item de catálogo" }),
        ]),
      ]);

      form.addEventListener("submit", async (e) => {
        e.preventDefault();
        const btn = form.querySelector('button[type="submit"]');
        btn.disabled = true;
        try {
          const created = await api.createCatalogItem({
            itemName: itemNameInput.value.trim(),
            category: categorySelect.value,
            capabilityKey: capabilityInput.value.trim(),
            billingCycle: billingSelect.value,
            dataClassification: dataClassSelect.value,
            sanctioned: sanctionedCheck.checked,
          });
          if (!isActive()) return;
          notify(`Item "${created.itemName}" cadastrado no catálogo.`, "ok");
          showNewCatalogForm = false;
          renderTopForms();
          await loadAll({ preserveSelection: true });
        } catch (err) {
          if (isActive()) {
            notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
          }
        } finally {
          btn.disabled = false;
        }
      });

      topFormsHost.append(form);
    }
  }

  function filteredSuppliers() {
    if (!searchQuery) return suppliers;
    return suppliers.filter((s) =>
      String(s.name || "")
        .toLowerCase()
        .includes(searchQuery),
    );
  }

  function buildSupplierBadges(s) {
    const statusDesc = describeSupplierStatus(s.status);
    const infosecCls = s.infosecValid ? "badge badge-ok" : "badge badge-warn";
    const infosecText = s.infosecValid ? "InfoSec OK" : s.infosecCertified ? "InfoSec vencido" : "Sem InfoSec";
    const dpaCls = s.dpaSigned ? "badge badge-ok" : "badge badge-warn";
    const dpaText = s.dpaSigned ? "DPA OK" : "Sem DPA";
    return [
      el("span", { class: statusDesc.tone === "ok" ? "badge badge-ok" : "badge badge-danger", text: statusDesc.label }),
      el("span", { class: infosecCls, text: infosecText }),
      el("span", { class: dpaCls, text: dpaText }),
    ];
  }

  function buildQuotesTable() {
    if (!selectedQuotes.length) {
      return el("p", { class: "muted", text: "Nenhuma cotação vinculada a este fornecedor." });
    }

    const rows = selectedQuotes.map((q) => {
      const catDesc = describeItemCategory(q.category);
      const billingDesc = describeBillingCycle(q.billingCycle);
      const dataDesc = describeDataClassification(q.dataClassification);
      const isEditing = isAdminUx && editingQuoteId === q.id;

      let priceCell;
      let deliveryCell;
      let actionsCell;

      if (isEditing) {
        const priceInput = el("input", {
          type: "number",
          step: "0.01",
          min: "0.01",
          value: String(q.unitPrice),
          "aria-label": `Preço unitário de ${q.itemName}`,
        });
        const daysInput = el("input", {
          type: "number",
          step: "1",
          min: "0",
          value: String(q.deliveryDays),
          "aria-label": `Prazo em dias de ${q.itemName}`,
        });
        priceCell = el("td", {}, [priceInput]);
        deliveryCell = el("td", {}, [daysInput]);
        const saveBtn = el("button", {
          type: "button",
          class: "btn btn-primary",
          text: "Salvar",
          onclick: async () => {
            const rawPrice = priceInput.value.trim();
            const rawDays = daysInput.value.trim();
            const nextPrice = Number(rawPrice);
            const nextDays = Number(rawDays);
            if (!rawPrice || !Number.isFinite(nextPrice) || nextPrice <= 0) {
              notify("Informe um preço unitário válido maior que zero.", "error");
              priceInput.focus();
              return;
            }
            if (!rawDays || !Number.isInteger(nextDays) || nextDays < 0) {
              notify("Informe um prazo de entrega inteiro maior ou igual a zero.", "error");
              daysInput.focus();
              return;
            }
            saveBtn.disabled = true;
            try {
              await api.updateSupplierQuote(selectedId, q.id, {
                unitPrice: nextPrice,
                deliveryDays: nextDays,
              });
              if (!isActive()) return;
              editingQuoteId = null;
              notify(`Cotação de "${q.itemName}" atualizada.`, "ok");
              await loadQuotes(selectedId);
            } catch (err) {
              if (isActive()) {
                notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
              }
            } finally {
              saveBtn.disabled = false;
            }
          },
        });
        actionsCell = el("td", {}, [
          el("div", { class: "actions" }, [
            saveBtn,
            el("button", {
              type: "button",
              class: "btn btn-secondary",
              text: "Cancelar",
              onclick: () => {
                editingQuoteId = null;
                renderDetail();
              },
            }),
          ]),
        ]);
      } else {
        priceCell = el("td", { class: "num", text: formatMoney(q.unitPrice) });
        deliveryCell = el("td", { class: "num", text: `${q.deliveryDays} dia(s)` });
        actionsCell = el("td", {}, [
          isAdminUx
            ? el("button", {
                type: "button",
                class: "btn btn-secondary",
                text: "Editar",
                onclick: () => {
                  editingQuoteId = q.id;
                  renderDetail();
                },
              })
            : el("span", { class: "muted", text: "-" }),
        ]);
      }

      return el("tr", {}, [
        el("td", {}, [
          el("span", { text: q.itemName }),
          el("span", { class: "code-hint", text: catDesc.label }),
          !q.sanctioned ? el("span", { class: "badge badge-danger", text: "Não homologado" }) : null,
        ]),
        el("td", { text: billingDesc.label }),
        el("td", {}, [
          el("span", {
            class: dataDesc.tone === "neutral" ? "badge" : `badge badge-${dataDesc.tone}`,
            text: dataDesc.label,
          }),
        ]),
        priceCell,
        el("td", { class: "num", text: formatMoney(q.annualTcv) }),
        deliveryCell,
        el("td", {}, [
          el("span", {
            class: q.infosecEligible ? "badge badge-ok" : "badge badge-danger",
            text: q.infosecEligible ? "Elegível" : "Inelegível InfoSec",
          }),
        ]),
        actionsCell,
      ]);
    });

    return buildTable(["Item", "Ciclo", "Dados", "Preço unit.", "TCV anual", "Prazo", "InfoSec", "Ações"], rows);
  }

  function renderDetailPane(supplier) {
    if (!supplier) {
      return el("div", { class: "approvals-detail" }, [
        el("div", { class: "empty-state" }, [
          el("h3", { text: "Nenhum fornecedor selecionado" }),
          el("p", { text: "Selecione um fornecedor à esquerda ou cadastre um novo." }),
        ]),
      ]);
    }

    const detailNodes = [
      el("div", { class: "detail-header" }, [
        el("div", {}, [
          el("h3", { class: "detail-title", text: supplier.name }),
          el("span", {
            class: "code-hint num",
            text: `ID #${supplier.id} · Validade InfoSec: ${supplier.infosecExpiresAt || "não definida"}`,
          }),
        ]),
        el("div", { class: "detail-badges" }, buildSupplierBadges(supplier)),
      ]),
    ];

    if (isAdminUx) {
      const editStatus = el("select", { id: "edit-supplier-status", name: "status" }, [
        el("option", { value: "ACTIVE", text: "Homologado (ACTIVE)" }),
        el("option", { value: "BLOCKED", text: "Bloqueado (BLOCKED)" }),
      ]);
      editStatus.value = supplier.status;
      const editInfosec = el("input", { id: "edit-supplier-infosec", type: "checkbox" });
      editInfosec.checked = Boolean(supplier.infosecCertified);
      const editExpires = el("input", {
        id: "edit-supplier-expires",
        type: "date",
        value: supplier.infosecExpiresAt || "",
      });
      const editDpa = el("input", { id: "edit-supplier-dpa", type: "checkbox" });
      editDpa.checked = Boolean(supplier.dpaSigned);

      const complianceForm = el("form", { id: "supplier-compliance-form", class: "inline-form-card" }, [
        el("h3", { text: "Status e conformidade InfoSec / DPA" }),
        el("div", { class: "grid-2" }, [
          el("div", { class: "field" }, [el("label", { for: "edit-supplier-status", text: "Status" }), editStatus]),
          el("div", { class: "field" }, [
            el("label", { for: "edit-supplier-expires", text: "Validade InfoSec" }),
            editExpires,
          ]),
        ]),
        el("div", { class: "checkbox-row" }, [
          el("label", { class: "checkbox-label" }, [editInfosec, document.createTextNode("Certificado InfoSec")]),
          el("label", { class: "checkbox-label" }, [editDpa, document.createTextNode("DPA assinado")]),
        ]),
        el("button", { type: "submit", class: "btn btn-primary", text: "Atualizar conformidade" }),
      ]);

      complianceForm.addEventListener("submit", async (e) => {
        e.preventDefault();
        const btn = complianceForm.querySelector('button[type="submit"]');
        btn.disabled = true;
        try {
          const updated = await api.updateSupplier(supplier.id, {
            status: editStatus.value,
            infosecCertified: editInfosec.checked,
            infosecExpiresAt: editExpires.value || null,
            clearInfosecExpiresAt: !editExpires.value,
            dpaSigned: editDpa.checked,
          });
          if (!isActive()) return;
          suppliers = suppliers.map((s) => (s.id === updated.id ? updated : s));
          notify(`Conformidade de "${updated.name}" atualizada.`, "ok");
          await loadQuotes(updated.id);
        } catch (err) {
          if (isActive()) {
            notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
          }
        } finally {
          btn.disabled = false;
        }
      });

      detailNodes.push(complianceForm);
    }

    const quotesSection = el("div", { class: "suppliers-quotes-section" }, [
      el("h3", {
        text: loadingQuotes
          ? "Produtos e cotações ofertados (...)"
          : `Produtos e cotações ofertados (${selectedQuotes.length})`,
      }),
      loadingQuotes ? skeletonLoader() : buildQuotesTable(),
    ]);

    if (isAdminUx) {
      const linkedItemIds = new Set(selectedQuotes.map((q) => q.catalogItemId));
      const availableCatalog = catalogItems.filter((item) => !linkedItemIds.has(item.id));
      const catalogSelect = el(
        "select",
        { id: "new-quote-item", name: "catalogItemId", required: true },
        availableCatalog.length
          ? availableCatalog.map((item) =>
              el("option", {
                value: String(item.id),
                text: `${item.itemName} (${describeItemCategory(item.category).label} · ${describeBillingCycle(item.billingCycle).label})`,
              }),
            )
          : [el("option", { value: "", text: "Todos os itens já estão vinculados" })],
      );
      const priceInput = el("input", {
        id: "new-quote-price",
        name: "unitPrice",
        type: "number",
        step: "0.01",
        min: "0.01",
        required: true,
        placeholder: "ex: 250.00",
      });
      const daysInput = el("input", {
        id: "new-quote-days",
        name: "deliveryDays",
        type: "number",
        step: "1",
        min: "0",
        value: "5",
        required: true,
      });
      const quoteForm = el("form", { id: "new-quote-form", class: "inline-form-card" }, [
        el("h3", { text: "Vincular produto / Nova cotação" }),
        el("div", { class: "field" }, [
          el("label", { for: "new-quote-item", text: "Item do catálogo" }),
          catalogSelect,
        ]),
        el("div", { class: "grid-2" }, [
          el("div", { class: "field" }, [
            el("label", { for: "new-quote-price", text: "Preço unitário (R$)" }),
            priceInput,
          ]),
          el("div", { class: "field" }, [
            el("label", { for: "new-quote-days", text: "Prazo de entrega (dias)" }),
            daysInput,
          ]),
        ]),
        el("button", {
          type: "submit",
          class: "btn btn-primary",
          disabled: availableCatalog.length === 0 ? "" : undefined,
          text: "Vincular cotação",
        }),
      ]);

      quoteForm.addEventListener("submit", async (e) => {
        e.preventDefault();
        if (!catalogSelect.value) return;
        const btn = quoteForm.querySelector('button[type="submit"]');
        btn.disabled = true;
        try {
          await api.createSupplierQuote(supplier.id, {
            catalogItemId: Number(catalogSelect.value),
            unitPrice: Number(priceInput.value),
            deliveryDays: Number(daysInput.value),
          });
          if (!isActive()) return;
          notify("Cotação vinculada com sucesso (TCV e elegibilidade calculados no servidor).", "ok");
          await loadAll({ preserveSelection: true });
        } catch (err) {
          if (isActive()) {
            notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
          }
        } finally {
          btn.disabled = false;
        }
      });

      quotesSection.append(quoteForm);
    }

    detailNodes.push(quotesSection);
    return el("div", { class: "approvals-detail" }, detailNodes);
  }

  function ensureShellMounted() {
    if (sidebarSearchEl && sidebarListEl && detailHostEl && bodyHost.contains(sidebarSearchEl)) {
      return;
    }
    sidebarSearchEl = el("input", {
      id: "suppliers-search",
      type: "search",
      placeholder: "Buscar fornecedor...",
      "aria-label": "Buscar fornecedor",
      value: searchQuery,
    });
    sidebarSearchEl.addEventListener("input", () => {
      if (activeSuppliersSearchTimer) {
        clearTimeout(activeSuppliersSearchTimer);
      }
      activeSuppliersSearchTimer = setTimeout(() => {
        activeSuppliersSearchTimer = null;
        if (!isActive() || !sidebarListEl || !document.body.contains(sidebarSearchEl)) return;
        searchQuery = sidebarSearchEl.value.trim().toLowerCase();
        renderSupplierList();
      }, SEARCH_DEBOUNCE_MS);
    });
    sidebarListEl = el("div", { class: "approvals-list", role: "listbox", "aria-label": "Fornecedores" });
    detailHostEl = el("div", {});
    const shell = el("div", { class: "approvals-shell" }, [
      el("div", { class: "suppliers-sidebar" }, [sidebarSearchEl, sidebarListEl]),
      detailHostEl,
    ]);
    bodyHost.replaceChildren(shell);
  }

  function renderSupplierList() {
    if (!sidebarListEl) return;
    const visible = filteredSuppliers();
    const listNodes = visible.length
      ? visible.map((s) =>
          el(
            "button",
            {
              type: "button",
              role: "option",
              class: "approval-item",
              "data-supplier-id": String(s.id),
              "aria-selected": s.id === selectedId ? "true" : "false",
              onclick: () => {
                if (selectedId === s.id) return;
                selectedId = s.id;
                editingQuoteId = null;
                loadQuotes(s.id);
              },
            },
            [
              el("div", { class: "approval-item-top" }, [
                el("span", { class: "approval-item-title", text: s.name }),
                el("span", { class: "muted num", text: `${s.quotesCount ?? 0} cot.` }),
              ]),
              el("div", { class: "approval-item-badges" }, buildSupplierBadges(s)),
            ],
          ),
        )
      : [el("p", { class: "muted", text: "Nenhum fornecedor encontrado." })];
    sidebarListEl.replaceChildren(...listNodes);
  }

  function renderDetail() {
    if (!detailHostEl) return;
    const selected = suppliers.find((s) => s.id === selectedId) || null;
    detailHostEl.replaceChildren(renderDetailPane(selected));
  }

  function renderShell() {
    ensureShellMounted();
    renderSupplierList();
    renderDetail();
  }

  async function loadQuotes(supplierId) {
    const seq = ++quotesSeq;
    selectedQuotes = [];
    loadingQuotes = true;
    renderShell();
    try {
      const data = await api.listSupplierQuotes(supplierId);
      if (!isActive() || seq !== quotesSeq) return;
      selectedQuotes = Array.isArray(data) ? data : [];
      loadingQuotes = false;
      renderDetail();
    } catch (err) {
      if (!isActive() || seq !== quotesSeq) return;
      selectedQuotes = [];
      loadingQuotes = false;
      if (err?.status !== 401) {
        notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
      }
      renderDetail();
    }
  }

  function renderInclusionQueue() {
    const header = el("div", { class: "section-header" }, [
      el("h3", { text: "Solicitações de inclusão no catálogo" }),
      el("span", {
        class: "muted",
        text: isAdminUx
          ? "Homologar cria o item com 0 cotações (exige 3 cotações ACTIVE antes de compra)."
          : "Suas solicitações de itens ainda não homologados.",
      }),
    ]);

    if (inclusionQueueError) {
      inclusionQueueHost.replaceChildren(
        el("section", { class: "card inclusion-queue-section" }, [
          header,
          el("div", {
            class: "callout callout--danger",
            role: "alert",
            text: `Erro ao carregar solicitações de inclusão: ${inclusionQueueError.message || "erro inesperado."}`,
          }),
        ]),
      );
      return;
    }

    if (!Array.isArray(inclusionRequests) || inclusionRequests.length === 0) {
      inclusionQueueHost.replaceChildren(
        el("section", { class: "card inclusion-queue-section" }, [
          header,
          el("p", { class: "muted", text: "Nenhuma solicitação de inclusão encontrada." }),
        ]),
      );
      return;
    }

    const cards = inclusionRequests.map((reqItem) => {
      const st = describeCatalogInclusionStatus(reqItem.status);
      const actionHost = el("div", { class: "inclusion-triage-actions" });

      if (isAdminUx && reqItem.status === "PENDING_TRIAGE") {
        const tid = `incl-triage-${reqItem.id}`;
        const capInput = el("input", {
          id: `${tid}-cap`,
          type: "text",
          placeholder: "ex.: os_windows_server",
          maxlength: 100,
          value: String(reqItem.itemName || "")
            .toLowerCase()
            .replace(/[^a-z0-9]+/g, "_")
            .replace(/^_|_$/g, ""),
        });
        const catSelect = el("select", { id: `${tid}-cat` }, [
          el("option", { value: "SAAS", text: "SaaS" }),
          el("option", { value: "HARDWARE", text: "Hardware" }),
          el("option", { value: "PERIPHERAL", text: "Periférico" }),
          el("option", { value: "CLOUD", text: "Cloud" }),
          el("option", { value: "SERVICE", text: "Serviço" }),
        ]);
        const cycleSelect = el("select", { id: `${tid}-cycle` }, [
          el("option", { value: "ANNUAL", text: "Anual" }),
          el("option", { value: "MONTHLY", text: "Mensal" }),
          el("option", { value: "ONE_TIME", text: "Único" }),
        ]);
        const dataSelect = el("select", { id: `${tid}-data` }, [
          el("option", { value: "INTERNAL", text: "Interno" }),
          el("option", { value: "PUBLIC", text: "Público" }),
          el("option", { value: "CONFIDENTIAL", text: "Confidencial" }),
          el("option", { value: "RESTRICTED_PII", text: "Restrito (PII)" }),
        ]);
        const notesInput = el("input", {
          id: `${tid}-notes`,
          type: "text",
          placeholder: "Observações de triagem (opcional)",
          maxlength: 1000,
        });
        let approveBtn;
        let rejectBtn;
        const setTriageDisabled = (disabled) => {
          approveBtn.disabled = disabled;
          rejectBtn.disabled = disabled;
        };
        approveBtn = el("button", {
          type: "button",
          class: "btn btn-primary btn-sm",
          text: "Homologar item",
          onclick: async () => {
            setTriageDisabled(true);
            try {
              await api.triageCatalogInclusionRequest(reqItem.id, {
                decision: "APPROVED",
                triageNotes: notesInput.value.trim() || null,
                category: catSelect.value,
                capabilityKey: capInput.value.trim(),
                billingCycle: cycleSelect.value,
                dataClassification: dataSelect.value,
                sanctioned: true,
              });
              if (!isActive()) return;
              notify(`Solicitação #${reqItem.id} homologada no catálogo.`, "ok");
              await loadAll({ preserveSelection: true });
            } catch (err) {
              if (!isActive()) return;
              setTriageDisabled(false);
              notify(err?.message || "Erro ao homologar solicitação.", "error", {
                ruleTriggered: err?.ruleTriggered,
              });
            }
          },
        });
        rejectBtn = el("button", {
          type: "button",
          class: "btn btn-danger btn-sm",
          text: "Rejeitar",
          onclick: async () => {
            setTriageDisabled(true);
            try {
              await api.triageCatalogInclusionRequest(reqItem.id, {
                decision: "REJECTED",
                triageNotes: notesInput.value.trim() || null,
              });
              if (!isActive()) return;
              notify(`Solicitação #${reqItem.id} rejeitada.`, "ok");
              await loadAll({ preserveSelection: true });
            } catch (err) {
              if (!isActive()) return;
              setTriageDisabled(false);
              notify(err?.message || "Erro ao rejeitar solicitação.", "error", {
                ruleTriggered: err?.ruleTriggered,
              });
            }
          },
        });

        actionHost.append(
          el("div", { class: "form-grid" }, [
            el("div", { class: "field" }, [el("label", { for: `${tid}-cat`, text: "Categoria" }), catSelect]),
            el("div", { class: "field" }, [el("label", { for: `${tid}-cap`, text: "Capability key" }), capInput]),
            el("div", { class: "field" }, [el("label", { for: `${tid}-cycle`, text: "Ciclo" }), cycleSelect]),
            el("div", { class: "field" }, [el("label", { for: `${tid}-data`, text: "Dados" }), dataSelect]),
          ]),
          el("div", { class: "field" }, [el("label", { for: `${tid}-notes`, text: "Observações" }), notesInput]),
          el("div", { class: "actions" }, [approveBtn, rejectBtn]),
        );
      }

      return el("div", { class: "chat-struct-card inclusion-request-card" }, [
        el("div", { class: "chat-struct-card-header" }, [
          el("strong", { text: `#${reqItem.id} · ${reqItem.itemName}` }),
          el("span", { class: `badge badge-${st.tone}`, text: st.label }),
        ]),
        el("div", { class: "chat-struct-card-row" }, [
          el("span", { text: `Solicitante: ${reqItem.requesterSub || "-"} (${reqItem.department || "-"})` }),
          el("span", { class: "num", text: `Qtd: ${reqItem.estimatedQuantity ?? "-"}` }),
        ]),
        reqItem.editionOrVersion
          ? el("div", { class: "muted", text: `Edição/versão: ${reqItem.editionOrVersion}` })
          : null,
        reqItem.beneficiaryTeam
          ? el("div", { class: "muted", text: `Time beneficiário: ${reqItem.beneficiaryTeam}` })
          : null,
        el("p", { class: "chat-bubble-text", text: reqItem.justification || "-" }),
        reqItem.triageNotes
          ? el("div", { class: "muted", text: `Triagem (${reqItem.decidedBy || "-"}): ${reqItem.triageNotes}` })
          : null,
        reqItem.createdCatalogItemId
          ? el("div", {
              class: "muted",
              text: `Item de catálogo criado: #${reqItem.createdCatalogItemId} (requer 3 cotações ACTIVE para compra).`,
            })
          : null,
        actionHost,
      ]);
    });

    inclusionQueueHost.replaceChildren(
      el("section", { class: "card inclusion-queue-section" }, [
        header,
        el("div", { class: "inclusion-queue-grid" }, cards),
      ]),
    );
  }

  async function loadAll({ preserveSelection = false } = {}) {
    const seq = ++listSeq;
    bodyHost.replaceChildren(skeletonLoader());
    try {
      const [supList, catList, reqResult] = await Promise.all([
        api.listSuppliers(),
        api.listCatalog(),
        api.listCatalogInclusionRequests().then(
          (data) => ({ ok: true, data }),
          (err) => ({ ok: false, err }),
        ),
      ]);
      if (!isActive() || seq !== listSeq) return;
      suppliers = Array.isArray(supList) ? supList : [];
      catalogItems = Array.isArray(catList) ? catList : [];
      if (reqResult.ok) {
        inclusionRequests = Array.isArray(reqResult.data) ? reqResult.data : [];
        inclusionQueueError = null;
      } else {
        inclusionRequests = [];
        inclusionQueueError = reqResult.err?.status === 401 ? null : reqResult.err;
      }
      renderInclusionQueue();
      if (!preserveSelection || !suppliers.some((s) => s.id === selectedId)) {
        selectedId = suppliers[0]?.id ?? null;
      }
      if (selectedId != null) {
        await loadQuotes(selectedId);
      } else {
        selectedQuotes = [];
        renderShell();
      }
    } catch (err) {
      if (!isActive() || seq !== listSeq) return;
      if (err?.status !== 401) {
        notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
      }
      bodyHost.replaceChildren(errorOrAuthBlock(err, onOpenSession));
    }
  }

  await loadAll();
}
