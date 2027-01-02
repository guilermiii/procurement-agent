import { AGENT_CONVERSATION_STORAGE_KEY, api, getCurrentSession, hasActiveSession, newIdempotencyKey } from "../api.js";
import {
  describeAgentResponseMode,
  describeApproverRole,
  describeCatalogInclusionStatus,
  describeItemCategory,
  describeOrderStatus,
  describeRuleTriggered,
  isPrivilegedSession,
} from "../domain.js";
import { el, formatMoney, notificationTypeForStatus, statusBadge, unauthorizedEmptyState } from "../ui/dom.js";

const HISTORY_PAGE_SIZE = 20;

const MD_HEADING_RE = /^#{1,6}\s+/gm;
const MD_TABLE_SEP_RE = /^[ \t]*\|?(?:[ \t]*:?-+:?[ \t]*\|)+[ \t]*:?-+:?[ \t]*\|?[ \t]*$/gm;
const MD_BOLD_RE = /\*\*([^*]+)\*\*/g;
const MD_UNDERLINE_BOLD_RE = /__([^_]+)__/g;
const MD_CODE_RE = /`([^`]+)`/g;
const MD_PIPE_START_RE = /^\s*\|\s*/gm;
const MD_PIPE_END_RE = /\s*\|\s*$/gm;
const MD_PIPE_MID_RE = /\s*\|\s*/g;
const MD_MULTI_NL_RE = /\n{3,}/g;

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

let activeAssistantStreamAbort = null;
let activeAssistantConfirmAbort = null;

export function cleanupAssistantListeners() {
  if (activeAssistantStreamAbort) {
    activeAssistantStreamAbort();
    activeAssistantStreamAbort = null;
  }
  if (activeAssistantConfirmAbort) {
    activeAssistantConfirmAbort();
    activeAssistantConfirmAbort = null;
  }
}

function stripPlainMarkdown(text) {
  if (!text) return "";
  return String(text)
    .replace(MD_HEADING_RE, "")
    .replace(MD_TABLE_SEP_RE, "")
    .replace(MD_BOLD_RE, "$1")
    .replace(MD_UNDERLINE_BOLD_RE, "$1")
    .replace(MD_CODE_RE, "$1")
    .replace(MD_PIPE_START_RE, "")
    .replace(MD_PIPE_END_RE, "")
    .replace(MD_PIPE_MID_RE, " · ")
    .replace(MD_MULTI_NL_RE, "\n\n")
    .trim();
}

function isConversationExpired(conv) {
  if (!conv) return false;
  if (String(conv.status || "").toUpperCase() === "EXPIRED") {
    return true;
  }
  if (conv.expiresAt) {
    const expiresMs = Date.parse(conv.expiresAt);
    if (!Number.isNaN(expiresMs) && expiresMs <= Date.now()) {
      return true;
    }
  }
  return false;
}

function describeConversationStatus(conv) {
  if (isConversationExpired(conv)) {
    return { label: "Expirada", tone: "warn" };
  }
  const raw = String(conv?.status || "ACTIVE").toUpperCase();
  if (raw === "DELETED") {
    return { label: "Excluída", tone: "danger" };
  }
  return { label: "Ativa", tone: "neutral" };
}

function formatShortDate(val) {
  if (!val) return "-";
  const parsed = new Date(val);
  if (Number.isNaN(parsed.getTime())) return "-";
  return parsed.toLocaleDateString("pt-BR");
}

function isRecoverableError(err) {
  const status = Number(err?.status ?? 0);
  return status === 0 || status === 408 || status >= 500 || err?.code === "TIMEOUT";
}

function resolveBudgetMetric(budget, keys) {
  for (const key of keys) {
    const val = budget?.[key];
    if (val !== undefined && val !== null && !Number.isNaN(Number(val))) {
      return Number(val);
    }
  }
  return null;
}

export async function renderAssistantView(root, notify, onOpenSession, options = {}) {
  const isActive = options.isActive || (() => true);
  const navigate = typeof options.navigate === "function" ? options.navigate : () => {};
  const openManualOrderModal = typeof options.openManualOrderModal === "function" ? options.openManualOrderModal : null;
  cleanupAssistantListeners();
  root.replaceChildren();

  const session = getCurrentSession();
  const derivedRequester = session?.validFormat && session.sub !== "-" ? session.sub : null;
  const derivedDepartment = session?.validFormat && session.departmentId !== "-" ? session.departmentId : null;

  function conversationStorageKey() {
    const sub = session?.sub ? String(session.sub).trim().toLowerCase() : "";
    return sub ? `${AGENT_CONVERSATION_STORAGE_KEY}:${sub}` : AGENT_CONVERSATION_STORAGE_KEY;
  }

  function readStoredConversationId() {
    const key = conversationStorageKey();
    try {
      const value = sessionStorage.getItem(key);
      if (value) return value;
    } catch {
      // Ignore storage access errors.
    }
    return null;
  }

  function writeStoredConversationId(nextId) {
    const key = conversationStorageKey();
    try {
      if (nextId) {
        sessionStorage.setItem(key, nextId);
      } else {
        sessionStorage.removeItem(key);
      }
    } catch {
      // Ignore storage access errors.
    }
  }

  let activeConversationId = readStoredConversationId();
  let activeConversationMeta = null;
  let agentSending = false;
  let activeStreamController = null;
  let activeConfirmController = null;
  let conversationResetGeneration = 0;
  let agentKey = newIdempotencyKey();
  let historyItems = [];
  let historyPage = 0;
  let historyHasMore = false;
  let historyLoading = false;
  let historySeq = 0;
  let openConversationSeq = 0;
  let deletingConversation = false;
  let historyOpen = false;
  let inclusionCardSeq = 0;
  let artifactBudgetSeq = 0;
  let activeArtifact = null;
  let previousArtifactSnapshot = null;

  const authHost = el("div", { id: "assistant-auth-host", class: "hidden" });

  const agentConvBadge = el("span", { class: "badge badge-neutral mono", text: "Nova conversa" });
  const agentConvStatusBadge = el("span", { class: "badge badge-neutral hidden" });

  function abortInFlightConfirm() {
    if (activeConfirmController) {
      activeConfirmController.abort();
      activeConfirmController = null;
    }
    activeAssistantConfirmAbort = null;
  }

  function abortInFlightStream() {
    if (activeStreamController) {
      activeStreamController.abort();
    }
  }

  function setArtifactPaneVisible(visible) {
    artifactPane.classList.toggle("hidden", !visible);
    assistantShell.classList.toggle("has-artifact", visible);
  }

  function clearArtifactPane() {
    artifactBudgetSeq += 1;
    artifactPaneBody.replaceChildren();
    setArtifactPaneVisible(false);
    activeArtifact = null;
  }

  function showUnauthorizedMainState(err) {
    authHost.replaceChildren(
      unauthorizedEmptyState(
        err || { message: "Conecte um token Bearer JWT válido para conversar com o Assistente IA." },
        onOpenSession,
      ),
    );
    authHost.classList.remove("hidden");
    assistantShell.classList.add("hidden");
  }

  function hideUnauthorizedMainState() {
    authHost.replaceChildren();
    authHost.classList.add("hidden");
    assistantShell.classList.remove("hidden");
  }

  function setActiveConversationId(nextId, meta = null) {
    activeConversationId = nextId || null;
    activeConversationMeta = meta;
    writeStoredConversationId(activeConversationId);
    updateConversationBadge();
    updateLgpdAndExpiryState();
    renderHistoryList();
  }

  function updateConversationBadge() {
    if (activeConversationId) {
      agentConvBadge.textContent = `${activeConversationId.slice(0, 8)}…`;
      agentConvBadge.title = activeConversationId;
    } else {
      agentConvBadge.textContent = "Nova conversa";
      agentConvBadge.removeAttribute("title");
    }
  }

  const agentHistoryRefreshBtn = el("button", {
    type: "button",
    class: "btn btn-secondary btn-sm",
    text: "Atualizar",
    onclick: () => loadConversationsHistory({ reset: true, restoreActive: false }),
  });

  const agentHistoryList = el("ul", {
    id: "agent-history-list",
    class: "agent-history-list",
    "aria-label": "Conversas salvas",
  });

  const agentHistoryLoadMoreBtn = el("button", {
    type: "button",
    class: "btn btn-secondary btn-sm agent-history-load-more hidden",
    text: "Carregar mais",
    onclick: () => loadConversationsHistory({ reset: false, restoreActive: false }),
  });

  const agentHistoryCloseBtn = el("button", {
    type: "button",
    class: "btn-icon agent-history-close-btn",
    "aria-label": "Recolher histórico",
    text: "×",
    onclick: () => setHistoryOpen(false),
  });

  const agentHistoryPanel = el(
    "aside",
    { id: "agent-history-panel", class: "agent-history-panel", "aria-label": "Histórico de conversas" },
    [
      el("div", { class: "agent-history-header" }, [
        el("h3", { class: "agent-history-title", text: "Histórico" }),
        el("div", { class: "actions" }, [agentHistoryRefreshBtn, agentHistoryCloseBtn]),
      ]),
      agentHistoryList,
      agentHistoryLoadMoreBtn,
    ],
  );

  const agentHistoryToggleBtn = el("button", {
    id: "agent-history-toggle-btn",
    type: "button",
    class: "btn btn-secondary btn-sm agent-history-toggle-btn",
    "aria-expanded": "false",
    "aria-controls": "agent-history-panel",
    text: "Histórico",
    onclick: () => setHistoryOpen(!historyOpen),
  });

  function setHistoryOpen(nextOpen) {
    historyOpen = Boolean(nextOpen);
    agentHistoryPanel.classList.toggle("is-open", historyOpen);
    agentHistoryToggleBtn.setAttribute("aria-expanded", String(historyOpen));
  }

  const agentDeleteConvBtn = el("button", {
    id: "agent-delete-conversation-btn",
    type: "button",
    class: "btn btn-danger btn-sm hidden",
    text: "Excluir conversa",
    onclick: () => {
      if (!activeConversationId || deletingConversation) return;
      agentDeleteConfirmBox.classList.toggle("hidden");
    },
  });

  const agentDeleteCancelBtn = el("button", {
    id: "agent-delete-cancel-btn",
    type: "button",
    class: "btn btn-secondary btn-sm",
    text: "Cancelar",
    onclick: () => {
      agentDeleteConfirmBox.classList.add("hidden");
    },
  });

  const agentDeleteConfirmBtn = el("button", {
    id: "agent-delete-confirm-btn",
    type: "button",
    class: "btn btn-danger btn-sm",
    text: "Confirmar exclusão",
    onclick: () => handleDeleteActiveConversation(),
  });

  const agentDeleteConfirmBox = el(
    "div",
    {
      id: "agent-delete-confirm",
      class: "agent-delete-confirm hidden",
      role: "alertdialog",
      "aria-label": "Confirmar exclusão da conversa",
    },
    [
      el("p", {
        class: "agent-delete-confirm-text",
        text: "Excluir esta conversa? O histórico será removido da sua visão (registros fiscais em audit_logs permanecem imutáveis).",
      }),
      el("div", { class: "agent-delete-confirm-actions" }, [agentDeleteConfirmBtn, agentDeleteCancelBtn]),
    ],
  );

  const agentExpiredHint = el("p", {
    id: "agent-expired-hint",
    class: "agent-expired-hint hidden",
    role: "status",
  });

  const agentLgpdFooter = el("p", {
    id: "agent-lgpd-retention-text",
    class: "agent-lgpd-footer",
    text: "Retenção LGPD: conversas salvas por até 30 dias (audit_logs permanecem imutáveis).",
  });

  const agentThread = el("div", {
    id: "agent-chat-thread",
    class: "agent-chat-thread assistant-thread",
    role: "log",
    "aria-live": "polite",
    "aria-label": "Histórico da conversa com o Assistente IA",
  });

  const artifactPaneBody = el("div", { class: "artifact-pane-body" });
  const artifactPane = el(
    "aside",
    {
      id: "agent-artifact-pane",
      class: "agent-artifact-pane hidden",
      "aria-label": "Painel de revisão e prévia",
    },
    [
      el("div", { class: "artifact-pane-header" }, [
        el("h3", { class: "artifact-pane-title", text: "Revisão da solicitação" }),
      ]),
      artifactPaneBody,
    ],
  );

  const agentNewConvBtn = el("button", {
    id: "agent-new-conversation-btn",
    type: "button",
    class: "btn btn-secondary btn-sm",
    text: "Nova conversa",
    onclick: () => {
      conversationResetGeneration += 1;
      openConversationSeq += 1;
      abortInFlightStream();
      abortInFlightConfirm();
      previousArtifactSnapshot = null;
      clearArtifactPane();
      setActiveConversationId(null, null);
      agentThread.replaceChildren();
      agentTextarea.value = "";
      agentKey = newIdempotencyKey();
      agentTextarea.focus();
    },
  });

  const preferFormBtn = el("button", {
    id: "agent-prefer-form-btn",
    type: "button",
    class: "btn btn-secondary btn-sm",
    text: "Prefere formulário?",
    onclick: () => {
      if (openManualOrderModal) {
        openManualOrderModal();
      } else {
        navigate("orders");
      }
    },
  });

  const agentChatHeader = el("div", { class: "assistant-header" }, [
    el("div", { class: "agent-chat-meta" }, [
      agentHistoryToggleBtn,
      el("h2", { class: "assistant-title", text: "Assistente IA" }),
      agentConvBadge,
      agentConvStatusBadge,
    ]),
    el("div", { class: "agent-chat-header-actions" }, [preferFormBtn, agentDeleteConvBtn, agentNewConvBtn]),
  ]);

  const agentTextarea = el("textarea", {
    id: "agent-message",
    name: "message",
    required: true,
    rows: 2,
    placeholder: "Descreva o que precisa comprar ou pergunte sobre catálogo e orçamento...",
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
    onclick: abortInFlightStream,
  });

  const agentForm = el("form", { id: "agent-order-form", class: "assistant-composer" }, [
    exampleChips,
    el("div", { class: "field assistant-composer-field" }, [
      el("label", { for: "agent-message", class: "sr-only", text: "Descreva sua solicitação em linguagem natural" }),
      agentTextarea,
    ]),
    el("div", { class: "agent-form-footer" }, [
      agentLgpdFooter,
      el("div", { class: "agent-form-actions" }, [agentCancelBtn, agentSubmitBtn]),
    ]),
  ]);

  const assistantEmptyState = el(
    "div",
    { id: "assistant-empty-state", class: "assistant-empty-state", role: "region", "aria-label": "Boas-vindas" },
    [
      el("h3", { class: "assistant-empty-title", text: "Como posso ajudar com suas compras hoje?" }),
      el("p", {
        class: "assistant-empty-subtitle",
        text: "Descreva o item desejado, consulte estoque interno, compare cotações ou verifique o orçamento do departamento.",
      }),
    ],
  );

  const assistantCenter = el("div", { class: "assistant-center" }, [
    agentChatHeader,
    agentDeleteConfirmBox,
    agentExpiredHint,
    agentThread,
    assistantEmptyState,
    agentForm,
  ]);

  const assistantShell = el("div", { id: "assistant-workspace", class: "assistant-shell" }, [
    agentHistoryPanel,
    assistantCenter,
    artifactPane,
  ]);

  function scrollThreadToBottom() {
    agentThread.scrollTop = agentThread.scrollHeight;
  }

  function disablePreviousQuickReplies() {
    for (const btn of agentThread.querySelectorAll(".quick-reply-btn")) {
      btn.disabled = true;
    }
  }

  function updateLgpdAndExpiryState() {
    const expired = isConversationExpired(activeConversationMeta);
    agentDeleteConvBtn.classList.toggle("hidden", !activeConversationId);
    if (!activeConversationId) {
      agentDeleteConfirmBox.classList.add("hidden");
    }

    if (activeConversationId && activeConversationMeta) {
      const statusDesc = describeConversationStatus(activeConversationMeta);
      agentConvStatusBadge.className = `badge badge-${statusDesc.tone}`;
      agentConvStatusBadge.textContent = statusDesc.label;
      agentConvStatusBadge.classList.remove("hidden");
      const expiryLabel = formatShortDate(activeConversationMeta.expiresAt);
      if (expired) {
        agentLgpdFooter.textContent =
          expiryLabel !== "-"
            ? `Conversa expirada · retenção até ${expiryLabel} (somente leitura).`
            : "Conversa expirada (somente leitura).";
        agentExpiredHint.textContent =
          expiryLabel !== "-"
            ? `Conversa expirada em ${expiryLabel}. Somente leitura — inicie uma nova conversa para continuar.`
            : "Conversa expirada. Somente leitura — inicie uma nova conversa para continuar.";
        agentExpiredHint.classList.remove("hidden");
      } else {
        agentLgpdFooter.textContent =
          expiryLabel !== "-"
            ? `Retenção LGPD: retenção até ${expiryLabel} (audit_logs permanecem imutáveis).`
            : "Retenção LGPD: conversas salvas por até 30 dias (audit_logs permanecem imutáveis).";
        agentExpiredHint.classList.add("hidden");
      }
    } else {
      agentLgpdFooter.textContent =
        "Retenção LGPD: conversas salvas por até 30 dias (audit_logs permanecem imutáveis).";
      agentConvStatusBadge.className = "badge badge-neutral hidden";
      agentConvStatusBadge.textContent = "";
      agentExpiredHint.classList.add("hidden");
    }

    agentTextarea.disabled = expired;
    agentSubmitBtn.disabled = agentSending || expired;
    if (expired) {
      disablePreviousQuickReplies();
      disableAllThreadPreviewButtons();
      if (activeArtifact) {
        markArtifactSuperseded(activeArtifact, { label: "Conversa expirada" });
        activeArtifact = null;
      }
    }
  }

  function disableAllThreadPreviewButtons() {
    for (const card of agentThread.querySelectorAll(".confirmation-preview-card")) {
      const actions = card.querySelector(".confirmation-preview-actions");
      if (!actions) continue;
      card.dataset.superseded = "true";
      card.classList.add("confirmation-preview-card--superseded");
      for (const btn of actions.querySelectorAll("button")) {
        btn.disabled = true;
      }
    }
  }

  function markArtifactSuperseded(artifact, { label = "Prévia substituída" } = {}) {
    if (!artifact?.cardEl) return null;
    const card = artifact.cardEl;
    const actions = card.querySelector(".confirmation-preview-actions");
    const enabledButtons = [];
    card.dataset.superseded = "true";
    card.classList.add("confirmation-preview-card--superseded");
    if (actions) {
      for (const btn of actions.querySelectorAll("button")) {
        if (!btn.disabled) {
          enabledButtons.push(btn);
          btn.disabled = true;
        }
      }
    }
    if (!card.querySelector(".confirmation-preview-superseded-label")) {
      const header = card.querySelector(".chat-struct-card-header");
      if (header) {
        header.append(
          el("span", {
            class: "badge badge-neutral confirmation-preview-superseded-label",
            text: label,
          }),
        );
      }
    }
    // Anchor superseded preview inside its origin assistant bubble in the thread.
    if (artifact.originBubble && agentThread.contains(artifact.originBubble)) {
      let host = artifact.originBubble.querySelector(".preview-anchor-host");
      if (!host) {
        host = el("div", { class: "chat-cards-section preview-anchor-host" });
        artifact.originBubble.append(host);
      }
      host.replaceChildren(card);
    } else if (artifactPane.contains(card)) {
      const host = el("div", { class: "chat-cards-section preview-anchor-host" }, [card]);
      agentThread.append(host);
    }
    artifact.superseded = true;
    artifact.status = "SUPERSEDED";
    if (activeArtifact === artifact) {
      artifactPaneBody.replaceChildren();
      setArtifactPaneVisible(false);
    }
    return { artifact, enabledButtons };
  }

  function disableSupersededConfirmationPreviews({ keepLatest = false } = {}) {
    const newlySuperseded = [];
    if (activeArtifact && !keepLatest && activeArtifact.cardEl) {
      const snap = markArtifactSuperseded(activeArtifact);
      if (snap) newlySuperseded.push(snap);
    }
    const assistantBubbles = Array.from(agentThread.querySelectorAll(".chat-bubble--assistant"));
    const latestAssistantBubble = keepLatest && assistantBubbles.length > 0 ? assistantBubbles.at(-1) : null;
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

  function restoreArtifactSnapshot(snapshot) {
    if (!snapshot || isConversationExpired(activeConversationMeta)) return;
    if (snapshot.artifact) {
      const artifact = snapshot.artifact;
      if (artifact.cardEl) {
        delete artifact.cardEl.dataset.superseded;
        artifact.cardEl.classList.remove("confirmation-preview-card--superseded");
        artifact.cardEl.querySelector(".confirmation-preview-superseded-label")?.remove();
        artifact.superseded = false;
        artifact.status = artifact.invalidatedBy409 ? "STALE_409" : "ACTIVE";
        // Re-enable adjust button; NEVER re-enable confirm button if invalidated by 409.
        if (artifact.adjustBtn) {
          artifact.adjustBtn.disabled = false;
        }
        if (artifact.confirmBtn) {
          artifact.confirmBtn.disabled = Boolean(artifact.invalidatedBy409);
        }
        if (artifactPane.contains(artifact.cardEl) === false) {
          artifactPaneBody.replaceChildren(artifact.cardEl);
          setArtifactPaneVisible(true);
        }
        activeArtifact = artifact;
      }
    }
    for (const entry of snapshot.threadEntries || []) {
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

  function renderHistoryList(errorMessage = null) {
    agentHistoryList.replaceChildren();
    if (historyLoading && !historyItems.length) {
      agentHistoryList.append(el("li", { class: "agent-history-empty", text: "Carregando histórico..." }));
      agentHistoryLoadMoreBtn.classList.add("hidden");
      return;
    }
    if (errorMessage) {
      agentHistoryList.append(el("li", { class: "agent-history-empty", text: errorMessage }));
      agentHistoryLoadMoreBtn.classList.add("hidden");
      return;
    }
    if (!historyItems.length) {
      agentHistoryList.append(el("li", { class: "agent-history-empty", text: "Nenhuma conversa salva ainda." }));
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
          "data-conversation-id": item.conversationId,
          onclick: () => {
            setHistoryOpen(false);
            openConversation(item.conversationId);
          },
        },
        [
          el("div", { class: "agent-history-item-top" }, [
            el("span", { class: "agent-history-item-id mono", text: `${String(item.conversationId).slice(0, 8)}…` }),
            el("span", { class: `badge badge-${statusDesc.tone}`, text: statusDesc.label }),
          ]),
          el("div", { class: "agent-history-item-meta" }, [
            el("span", { text: item.department || "-" }),
            el("span", { class: "tabular-nums", text: formatShortDate(item.updatedAt || item.createdAt) }),
          ]),
        ],
      );
      agentHistoryList.append(el("li", { class: "agent-history-list-row" }, [itemBtn]));
    }
    agentHistoryLoadMoreBtn.classList.toggle("hidden", !historyHasMore);
    agentHistoryLoadMoreBtn.disabled = historyLoading;
  }

  function renderHistoricalMessages(detail) {
    agentThread.replaceChildren();
    clearArtifactPane();
    previousArtifactSnapshot = null;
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
    abortInFlightStream();
    abortInFlightConfirm();
    previousArtifactSnapshot = null;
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
      if (err?.status === 401) {
        showUnauthorizedMainState(err);
        return;
      }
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
    if (!hasActiveSession()) {
      historyItems = [];
      historyHasMore = false;
      renderHistoryList("Conecte uma sessão para ver seu histórico.");
      showUnauthorizedMainState();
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
      hideUnauthorizedMainState();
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
        showUnauthorizedMainState(err);
        return;
      }
      hideUnauthorizedMainState();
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
        abortInFlightStream();
        abortInFlightConfirm();
        previousArtifactSnapshot = null;
        clearArtifactPane();
        setActiveConversationId(null, null);
        agentThread.replaceChildren();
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

  function appendInfoBubble(title, message) {
    const bubble = el("div", { class: "chat-bubble chat-bubble--info", role: "status" }, [
      el("div", { class: "chat-bubble-meta" }, [el("strong", { text: title })]),
      el("p", { class: "chat-bubble-text", text: message }),
    ]);
    agentThread.append(bubble);
    scrollThreadToBottom();
  }

  function renderCatalogCards(optionsList) {
    if (!Array.isArray(optionsList) || optionsList.length === 0) return null;
    return el("div", { class: "chat-cards-section" }, [
      el("div", { class: "chat-cards-title", text: "Opções de catálogo" }),
      el(
        "div",
        { class: "chat-cards-grid" },
        optionsList.map((opt) => {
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
              opt.referenceUnitPrice !== null && opt.referenceUnitPrice !== undefined
                ? el("span", { class: "tabular-nums", text: formatMoney(opt.referenceUnitPrice) })
                : null,
            ]),
            opt.availableInternalQuantity !== null && opt.availableInternalQuantity !== undefined
              ? el("div", { class: "chat-struct-card-row" }, [
                  el("span", { class: "tabular-nums", text: `Estoque: ${opt.availableInternalQuantity}` }),
                  opt.activeQuotesCount !== null && opt.activeQuotesCount !== undefined
                    ? el("span", { class: "tabular-nums", text: `Cotações ativas: ${opt.activeQuotesCount}` })
                    : null,
                ])
              : opt.activeQuotesCount !== null && opt.activeQuotesCount !== undefined
                ? el("div", { class: "chat-struct-card-row" }, [
                    el("span", { class: "tabular-nums", text: `Cotações ativas: ${opt.activeQuotesCount}` }),
                  ])
                : null,
          ]);
        }),
      ),
    ]);
  }

  function renderBudgetCards(summaries) {
    if (!isPrivilegedSession(getCurrentSession())) return null;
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
              el("strong", { class: "tabular-nums", text: formatMoney(b.availableBudget) }),
            ]),
            el("div", { class: "chat-struct-card-row" }, [
              el("span", { text: "Reservado" }),
              el("span", { class: "tabular-nums", text: formatMoney(b.reservedBudget) }),
            ]),
            el("div", { class: "chat-struct-card-row" }, [
              el("span", { text: "Gasto" }),
              el("span", { class: "tabular-nums", text: formatMoney(b.spentBudget) }),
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
                ? isPrivilegedSession(getCurrentSession())
                  ? el("a", {
                      class: "mono tabular-nums",
                      href: `#audit?orderId=${encodeURIComponent(o.id)}`,
                      text: `#${o.id}`,
                    })
                  : el("span", { class: "mono tabular-nums", text: `#${o.id}` })
                : el("span", { text: "-" }),
              statusBadge(o.status),
            ]),
            el("div", { text: String(o.itemName || "-") }),
            el("div", { class: "chat-struct-card-row" }, [
              el("span", { class: "tabular-nums", text: `Qtd: ${o.quantity ?? "-"}` }),
              el("strong", { class: "tabular-nums", text: formatMoney(o.totalAmount) }),
            ]),
          ]),
        ),
      ),
    ]);
  }

  function buildCatalogInclusionCard(resp) {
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

    return el(
      "form",
      {
        class: "chat-struct-card inclusion-card-form",
        onsubmit: async (ev) => {
          ev.preventDefault();
          const formEl = ev.currentTarget;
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
            formEl.replaceChildren(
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
        el("div", { class: "field" }, [el("label", { for: `${uid}-just`, text: "Justificativa" }), justInput]),
        feedbackHost,
        el("div", { class: "actions" }, [submitBtn]),
      ],
    );
  }

  async function loadOptionalBudgetImpact(preview, budgetHost) {
    if (!preview?.expenseType || !isPrivilegedSession(getCurrentSession())) return;
    const seq = ++artifactBudgetSeq;
    try {
      const budgets = await api.listBudgets(derivedDepartment || undefined);
      if (!isActive() || seq !== artifactBudgetSeq || !Array.isArray(budgets)) return;
      const targetType = String(preview.expenseType).toUpperCase();
      const match = budgets.find((b) => String(b?.expenseType || "").toUpperCase() === targetType);
      if (!match) return;
      const total = resolveBudgetMetric(match, ["totalBudget", "allocatedBudget", "limitAmount", "monthlyLimit"]);
      const spent = resolveBudgetMetric(match, ["spentBudget", "consumedBudget", "usedAmount"]) ?? 0;
      const reserved = resolveBudgetMetric(match, ["reservedBudget", "heldAmount"]) ?? 0;
      const available =
        resolveBudgetMetric(match, ["availableBudget", "remainingBudget"]) ??
        (total !== null ? Math.max(0, total - spent - reserved) : null);
      if (available === null) return;
      const computedTotal = total !== null && total > 0 ? total : spent + reserved + available;
      const usedPct = computedTotal > 0 ? Math.min(100, Math.round(((spent + reserved) / computedTotal) * 100)) : 0;

      budgetHost.replaceChildren(
        el("div", { class: "artifact-budget-box" }, [
          el("div", { class: "artifact-budget-row" }, [
            el("span", { text: `Impacto orçamentário (${targetType})` }),
            el("strong", { class: "tabular-nums", text: `${usedPct}% comprometido` }),
          ]),
          el("progress", {
            class: "artifact-budget-progress",
            max: "100",
            value: String(usedPct),
            "aria-label": `Orçamento ${targetType} comprometido`,
          }),
          el("div", { class: "artifact-budget-row muted" }, [
            el("span", { class: "tabular-nums", text: `Disponível: ${formatMoney(available)}` }),
            el("span", { class: "tabular-nums", text: `Reservado: ${formatMoney(reserved)}` }),
          ]),
        ]),
      );
      budgetHost.classList.remove("hidden");
    } catch {
      // Optional informational lookup (RED-07): silently hide on 401/403/5xx/network errors.
      if (seq === artifactBudgetSeq) {
        budgetHost.replaceChildren();
        budgetHost.classList.add("hidden");
      }
    }
  }

  function buildConfirmationPreviewArtifact(resp, originBubble) {
    const preview = resp?.confirmationPreview;
    if (resp?.ruleTriggered !== "CONFIRMATION_REQUIRED" || !preview) {
      return null;
    }

    const pendingConfirmKey = newIdempotencyKey();
    const feedbackHost = el("div", { class: "confirmation-preview-feedback", role: "alert" });
    const budgetHost = el("div", { class: "artifact-budget-host hidden" });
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
    const editFormBtn = el("button", {
      type: "button",
      class: "btn btn-secondary btn-sm",
      text: "Editar no formulário",
      onclick: () => {
        if (openManualOrderModal) {
          openManualOrderModal({
            prefill: {
              itemName: preview.itemName,
              quantity: preview.quantity,
              supplierId: preview.supplierId ?? null,
              maxDeliveryDays: preview.maxDeliveryDays ?? null,
            },
          });
        } else {
          navigate("orders");
        }
      },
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
          el("strong", { class: "tabular-nums", text: String(preview.quantity ?? "") }),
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
          el("strong", { class: "tabular-nums", text: formatMoney(preview.unitPrice) }),
        ]),
        el("div", { class: "confirmation-preview-item" }, [
          el("span", { class: "muted", text: "Valor total" }),
          el("strong", { class: "tabular-nums", text: formatMoney(preview.totalAmount) }),
        ]),
      ]),
      budgetHost,
      feedbackHost,
      el("div", { class: "confirmation-preview-actions" }, [confirmBtn, adjustBtn, editFormBtn]),
    ]);

    const artifact = {
      cardEl: card,
      originBubble,
      confirmBtn,
      adjustBtn,
      status: "ACTIVE",
      invalidatedBy409: false,
      superseded: false,
      pendingConfirmKey,
      conversationId: resp.conversationId || activeConversationId || null,
      preview,
    };

    confirmBtn.addEventListener("click", async () => {
      if (confirmBtn.disabled || card.dataset.superseded === "true" || artifact.invalidatedBy409) return;
      if (activeConfirmController) return;
      const confirmGeneration = conversationResetGeneration;
      const confirmController = new AbortController();
      activeConfirmController = confirmController;
      activeAssistantConfirmAbort = () => confirmController.abort();
      artifact.status = "CONFIRMING";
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
          artifact.pendingConfirmKey,
          { signal: confirmController.signal },
        );
        if (
          !isActive() ||
          confirmGeneration !== conversationResetGeneration ||
          artifact.superseded ||
          card.dataset.superseded === "true"
        ) {
          return;
        }
        artifact.status = "CONFIRMED";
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
          confirmed.purchaseOrderId != null && isPrivilegedSession(getCurrentSession())
            ? el("a", {
                class: "btn btn-secondary btn-sm btn-link",
                href: `#audit?orderId=${encodeURIComponent(confirmed.purchaseOrderId)}`,
                text: "Ver na auditoria",
              })
            : null,
        );
        activeArtifact = null;
        previousArtifactSnapshot = null;
        appendAssistantBubble(confirmed);
        const statusDesc = describeOrderStatus(confirmed.status);
        notify(
          `Pedido #${confirmed.purchaseOrderId} confirmado: ${statusDesc.label}.`,
          notificationTypeForStatus(confirmed.status),
        );
      } catch (err) {
        if (
          !isActive() ||
          confirmGeneration !== conversationResetGeneration ||
          err?.code === "USER_ABORT" ||
          artifact.superseded ||
          card.dataset.superseded === "true"
        ) {
          return;
        }
        const isStalePreview = err?.status === 409 && STALE_PREVIEW_RULES.has(err?.ruleTriggered);
        adjustBtn.disabled = false;
        if (isStalePreview) {
          artifact.invalidatedBy409 = true;
          artifact.status = "STALE_409";
          confirmBtn.disabled = true;
          confirmBtn.textContent = "Preview desatualizado";
          adjustBtn.textContent = "Solicitar novo preview";
        } else if (!isRecoverableError(err) && err?.status === 409) {
          artifact.invalidatedBy409 = true;
          artifact.status = "STALE_409";
          confirmBtn.disabled = true;
          confirmBtn.textContent = "Preview desatualizado";
        } else {
          // Terminal 4xx (except 409): rotate pendingConfirmKey for next submission.
          // Recoverable errors (network/timeout/5xx): keep pendingConfirmKey for safe idempotent retry.
          if (!isRecoverableError(err)) {
            artifact.pendingConfirmKey = newIdempotencyKey();
          }
          artifact.status = "ACTIVE";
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
      } finally {
        if (activeConfirmController === confirmController) {
          activeConfirmController = null;
          activeAssistantConfirmAbort = null;
        }
      }
    });

    adjustBtn.addEventListener("click", () => {
      if (adjustBtn.disabled || card.dataset.superseded === "true") return;
      artifact.status = "CANCELLED";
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
      activeArtifact = null;
      previousArtifactSnapshot = null;
      if (!agentTextarea.value.trim()) {
        agentTextarea.value = `Quero ajustar o pedido de ${preview.quantity} ${preview.itemName}`;
      }
      agentTextarea.focus();
      notify("Preview cancelado. Ajuste os detalhes e envie novamente.", "info");
    });

    loadOptionalBudgetImpact(preview, budgetHost);
    return artifact;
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
        resp.purchaseOrderId != null
          ? isPrivilegedSession(getCurrentSession())
            ? el("a", {
                class: "badge badge-neutral mono tabular-nums",
                href: `#audit?orderId=${encodeURIComponent(resp.purchaseOrderId)}`,
                text: `Pedido #${resp.purchaseOrderId}`,
              })
            : el("span", {
                class: "badge badge-neutral mono tabular-nums",
                text: `Pedido #${resp.purchaseOrderId}`,
              })
          : null,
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
      quickRepliesRow,
    ]);

    agentThread.append(bubble);

    const inclusionCard = buildCatalogInclusionCard(resp);
    const previewArtifact = buildConfirmationPreviewArtifact(resp, bubble);

    if (previewArtifact) {
      disableSupersededConfirmationPreviews({ keepLatest: false });
      activeArtifact = previewArtifact;
      artifactPaneBody.replaceChildren(previewArtifact.cardEl);
      setArtifactPaneVisible(true);
    } else if (inclusionCard) {
      disableSupersededConfirmationPreviews({ keepLatest: false });
      activeArtifact = null;
      artifactPaneBody.replaceChildren(inclusionCard);
      setArtifactPaneVisible(true);
    } else if (activeArtifact && !activeArtifact.superseded) {
      disableSupersededConfirmationPreviews({ keepLatest: false });
    }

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

  async function submitAgentTurn(messageText, idempotencyKey) {
    const cleanMessage = String(messageText || "").trim();
    if (!cleanMessage || agentSending) return;
    if (activeConfirmController) {
      notify("Aguarde a confirmação do pedido em andamento antes de enviar outra mensagem.", "warn");
      return;
    }

    agentSending = true;
    const streamController = new AbortController();
    activeStreamController = streamController;
    const abortStream = () => streamController.abort();
    activeAssistantStreamAbort = abortStream;
    const turnGeneration = conversationResetGeneration;
    const originalText = agentSubmitBtn.textContent;
    agentSubmitBtn.disabled = true;
    agentSubmitBtn.textContent = "Enviando...";
    agentCancelBtn.classList.remove("hidden");
    disablePreviousQuickReplies();

    const prevArtifactRef = activeArtifact && !activeArtifact.superseded ? activeArtifact : null;
    const newlySuperseded = disableSupersededConfirmationPreviews({ keepLatest: false });
    previousArtifactSnapshot = {
      artifact: prevArtifactRef,
      threadEntries: newlySuperseded.filter((e) => e.card),
    };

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

      previousArtifactSnapshot = null;
      if (resp.conversationId) {
        const nextMeta = resp.conversationId === activeConversationId ? activeConversationMeta : null;
        setActiveConversationId(resp.conversationId, nextMeta);
        loadConversationsHistory({ reset: true, restoreActive: false });
      }

      appendAssistantBubble(resp);

      const isQuery = resp.responseMode === "QUERY";
      const isClarification = resp.responseMode === "CLARIFICATION";

      if (isQuery) {
        notify("Consulta concluída.", "info");
        agentTextarea.value = "";
      } else if (isClarification) {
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
        if (resp.status !== "REJECTED" && resp.status !== "NEEDS_CLARIFICATION") {
          agentTextarea.value = "";
        }
      }

      agentKey = newIdempotencyKey();
    } catch (err) {
      progress.remove();
      if (isActive() && turnGeneration === conversationResetGeneration) {
        if (err?.status === 401) {
          showUnauthorizedMainState(err);
        } else if (err?.code === "USER_ABORT") {
          restoreArtifactSnapshot(previousArtifactSnapshot);
          previousArtifactSnapshot = null;
          notify("Solicitação cancelada.", "info");
          appendInfoBubble("Solicitação cancelada", "A execução em andamento foi cancelada pelo usuário.");
        } else {
          const isResettable = err.status === 404 || err.ruleTriggered === "CONVERSATION_EXPIRED";
          if (!isResettable) {
            restoreArtifactSnapshot(previousArtifactSnapshot);
          }
          if (!isRecoverableError(err)) {
            agentKey = newIdempotencyKey();
          }
          previousArtifactSnapshot = null;
          notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
          appendErrorBubble(err.message, err.ruleTriggered, isResettable);
        }
      }
    } finally {
      if (activeAssistantStreamAbort === abortStream) {
        activeAssistantStreamAbort = null;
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

  updateConversationBadge();
  updateLgpdAndExpiryState();

  root.append(authHost, assistantShell);

  if (!hasActiveSession()) {
    showUnauthorizedMainState();
    return;
  }

  await loadConversationsHistory({ reset: true, restoreActive: true });
}
