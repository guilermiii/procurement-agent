import { AGENT_CONVERSATION_STORAGE_KEY, api, getToken, newIdempotencyKey } from "../api.js";
import {
  decodeJwtSession,
  describeAgentResponseMode,
  describeApproverRole,
  describeBudgetState,
  describeCatalogInclusionStatus,
  describeExpenseType,
  describeItemCategory,
  describeOrderStatus,
  describeRuleTriggered,
  describeSupplierStatus,
} from "../domain.js";
import {
  buildActorBadge,
  buildOrderStepper,
  buildTable,
  el,
  emptyRow,
  errorOrAuthBlock,
  formatDateTime,
  formatMoney,
  formatUsd,
  labelWithCode,
  notificationTypeForStatus,
  sessionIdentityNote,
  skeletonLoader,
  statusBadge,
} from "../ui/dom.js";

const ORDERS_DEFAULT_LIMIT = 100;
const PENDING_APPROVALS_LIMIT = 200;
const SEARCH_DEBOUNCE_MS = 150;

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
