import { clearConversationStorageForSubject, getToken, setToken } from "./api.js";
import { decodeJwtSession, describeApproverRole } from "./domain.js";
import { el } from "./ui/dom.js";
import { createBannerController } from "./ui/feedback.js";
import { createManualOrderModal } from "./ui/manual-order-modal.js";
import { cleanupApprovalsListeners, renderApprovalsView } from "./views/approvals.js";
import { cleanupAssistantListeners, renderAssistantView } from "./views/assistant.js";
import { renderAuditView } from "./views/audit.js";
import { cleanupOrdersListeners, renderOrdersView } from "./views/orders.js";
import { renderResourcesView } from "./views/resources.js";
import { cleanupSuppliersListeners, renderSuppliersView } from "./views/suppliers.js";

const DT_FORMATTER = new Intl.DateTimeFormat("pt-BR", { dateStyle: "short", timeStyle: "medium" });
const LEADING_HASH_RE = /^#/;

const root = document.getElementById("app-root");
const mainContent = document.querySelector(".main-content");
const sidebar = document.getElementById("sidebar");
const sidebarBackdrop = document.getElementById("sidebar-backdrop");
const mobileMenuBtn = document.getElementById("mobile-menu-btn");
const sidebarCloseBtn = document.getElementById("sidebar-close-btn");

const sessionChip = document.getElementById("session-chip");
const sessionAvatarText = document.getElementById("session-avatar-text");
const sessionChipLabel = document.getElementById("session-chip-label");
const sessionChipSub = document.getElementById("session-chip-sub");
const sessionDialog = document.getElementById("session-dialog");
const sessionForm = document.getElementById("session-form");
const sessionAdvancedDetails = document.getElementById("session-advanced-details");
const sessionTokenInput = document.getElementById("session-token-input");
const sessionClearBtn = document.getElementById("session-clear-btn");
const sessionCloseBtn = document.getElementById("session-close-btn");
const sessionPreview = document.getElementById("session-preview");
const approvalsBadge = document.getElementById("approvals-badge");
const navButtons = Array.from(document.querySelectorAll(".nav-btn"));

const { notify } = createBannerController({
  banner: document.getElementById("banner"),
  bannerContent: document.getElementById("banner-content"),
  bannerDismiss: document.getElementById("banner-dismiss"),
});

let navigationSeq = 0;

function updateApprovalsBadge(count) {
  if (!approvalsBadge) return;
  const total = Number(count) || 0;
  approvalsBadge.textContent = String(total);
  approvalsBadge.classList.toggle("hidden", total <= 0);
}

function setMobileSidebarOpen(open) {
  if (!sidebar) return;
  sidebar.classList.toggle("is-open", open);
  if (sidebarBackdrop) {
    sidebarBackdrop.classList.toggle("is-open", open);
  }
  if (mobileMenuBtn) {
    mobileMenuBtn.setAttribute("aria-expanded", String(open));
  }
}

function avatarInitials(subject) {
  const clean = String(subject || "").trim();
  if (!clean || clean === "-") return "?";
  return clean.slice(0, 2).toUpperCase();
}

function syncAdvancedDetails(session) {
  if (!sessionAdvancedDetails) return;
  const needsTokenEntry = !session?.validFormat || session.isExpired;
  sessionAdvancedDetails.open = needsTokenEntry;
}

function updateSessionUi() {
  const token = getToken();
  const session = decodeJwtSession(token);
  sessionChip.classList.remove("session-chip--empty", "session-chip--active", "session-chip--expired");

  if (!session) {
    sessionChip.classList.add("session-chip--empty");
    if (sessionAvatarText) sessionAvatarText.textContent = "?";
    sessionChipLabel.textContent = "Conectar sessão";
    if (sessionChipSub) sessionChipSub.textContent = "Token JWT ausente";
    sessionPreview.classList.add("hidden");
    sessionPreview.replaceChildren();
    syncAdvancedDetails(null);
    return;
  }

  const roleLabel = session.role && session.role !== "-" ? describeApproverRole(session.role).label : "Sessão";
  const subParts = [roleLabel];
  if (session.departmentId && session.departmentId !== "-") {
    subParts.push(session.departmentId);
  }

  if (!session.validFormat) {
    sessionChip.classList.add("session-chip--expired");
    if (sessionAvatarText) sessionAvatarText.textContent = "!";
    sessionChipLabel.textContent = "Token inválido";
    if (sessionChipSub) sessionChipSub.textContent = "Revise o JWT";
  } else if (session.isExpired) {
    sessionChip.classList.add("session-chip--expired");
    if (sessionAvatarText) sessionAvatarText.textContent = avatarInitials(session.sub);
    sessionChipLabel.textContent = session.sub;
    subParts.push("Expirada");
    if (sessionChipSub) sessionChipSub.textContent = subParts.join(" · ");
  } else {
    sessionChip.classList.add("session-chip--active");
    if (sessionAvatarText) sessionAvatarText.textContent = avatarInitials(session.sub);
    sessionChipLabel.textContent = session.sub;
    subParts.push("Ativa");
    if (sessionChipSub) sessionChipSub.textContent = subParts.join(" · ");
  }

  sessionPreview.classList.remove("hidden");
  sessionPreview.replaceChildren();
  const items = [
    ["Usuário", session.sub],
    ["Papel", session.role !== "-" ? `${roleLabel} (${session.role})` : "-"],
    ["Depto", session.departmentId],
    ["Status", session.isExpired ? "Expirado" : session.validFormat ? "Ativo" : "Formato inválido"],
  ];
  if (session.validFormat && session.exp !== null) {
    items.push(["Expira em", DT_FORMATTER.format(new Date(session.exp * 1000))]);
  }
  for (const [k, v] of items) {
    sessionPreview.append(el("span", {}, [el("strong", { text: `${k}: ` }), document.createTextNode(String(v))]));
  }
  syncAdvancedDetails(session);
}

function openSessionDialog() {
  sessionTokenInput.value = getToken();
  updateSessionUi();
  if (typeof sessionDialog.showModal === "function") {
    if (!sessionDialog.open) sessionDialog.showModal();
  } else {
    sessionDialog.setAttribute("open", "");
  }
}

function closeSessionDialog() {
  if (typeof sessionDialog.close === "function") {
    sessionDialog.close();
  } else {
    sessionDialog.removeAttribute("open");
  }
}

const currentHashView = () => {
  const raw = location.hash.replace(LEADING_HASH_RE, "").trim();
  const base = raw.split("?")[0].split("/")[0];
  return base || "assistant";
};

const currentHashQuery = () => {
  const raw = location.hash.replace(LEADING_HASH_RE, "").trim();
  const qIdx = raw.indexOf("?");
  return qIdx >= 0 ? new URLSearchParams(raw.slice(qIdx + 1)) : new URLSearchParams();
};

const manualOrderModal = createManualOrderModal({
  notify,
  navigate: (route) => navigate(route),
});

const VIEWS = {
  assistant: (ctx) =>
    renderAssistantView(root, notify, openSessionDialog, {
      onPendingCountChange: updateApprovalsBadge,
      isActive: ctx.isActive,
      navigate: (route) => navigate(route),
      openManualOrderModal: manualOrderModal.open,
    }),
  orders: (ctx) =>
    renderOrdersView(root, notify, openSessionDialog, {
      onPendingCountChange: updateApprovalsBadge,
      isActive: ctx.isActive,
      navigate: (route) => navigate(route),
      openManualOrderModal: manualOrderModal.open,
    }),
  approvals: (ctx) =>
    renderApprovalsView(root, notify, openSessionDialog, {
      onPendingCountChange: updateApprovalsBadge,
      isActive: ctx.isActive,
    }),
  resources: (ctx) =>
    renderResourcesView(root, notify, openSessionDialog, {
      onPendingCountChange: updateApprovalsBadge,
      isActive: ctx.isActive,
    }),
  suppliers: (ctx) =>
    renderSuppliersView(root, notify, openSessionDialog, {
      isActive: ctx.isActive,
    }),
  audit: (ctx) =>
    renderAuditView(root, notify, openSessionDialog, {
      initialOrderId: ctx.query.get("orderId") || "",
      isActive: ctx.isActive,
    }),
};

async function navigate(view, updateHash = true) {
  const target = VIEWS[view] ? view : "assistant";
  const seq = ++navigationSeq;
  const isActive = () => seq === navigationSeq;
  cleanupAssistantListeners();
  cleanupApprovalsListeners();
  cleanupOrdersListeners();
  cleanupSuppliersListeners();
  setMobileSidebarOpen(false);
  if (mainContent) {
    mainContent.classList.toggle("main-content--assistant", target === "assistant");
  }

  navButtons.forEach((btn) => {
    const active = btn.dataset.view === target;
    btn.classList.toggle("active", active);
    if (active) {
      btn.setAttribute("aria-current", "page");
    } else {
      btn.removeAttribute("aria-current");
    }
  });
  if (updateHash && location.hash !== `#${target}`) {
    location.hash = target;
  }
  const query = currentHashQuery();
  try {
    await VIEWS[target]({ isActive, query });
  } catch (err) {
    if (isActive()) {
      notify(err?.message || "Erro inesperado ao carregar a tela.", "error");
    }
  }
}

navButtons.forEach((btn) => {
  btn.addEventListener("click", () => navigate(btn.dataset.view));
});

if (mobileMenuBtn) {
  mobileMenuBtn.addEventListener("click", () => {
    const isOpen = sidebar ? sidebar.classList.contains("is-open") : false;
    setMobileSidebarOpen(!isOpen);
  });
}

if (sidebarCloseBtn) {
  sidebarCloseBtn.addEventListener("click", () => setMobileSidebarOpen(false));
}

if (sidebarBackdrop) {
  sidebarBackdrop.addEventListener("click", () => setMobileSidebarOpen(false));
}

window.addEventListener("hashchange", () => {
  navigate(currentHashView(), false);
});

sessionChip.addEventListener("click", openSessionDialog);
sessionCloseBtn.addEventListener("click", closeSessionDialog);

sessionForm.addEventListener("submit", (e) => {
  e.preventDefault();
  const prevSub = decodeJwtSession(getToken())?.sub;
  const value = sessionTokenInput.value.trim();
  setToken(value);
  if (!value) {
    clearConversationStorageForSubject(prevSub);
    updateApprovalsBadge(0);
  }
  updateSessionUi();
  closeSessionDialog();
  notify(value ? "Sessão JWT salva." : "Sessão JWT removida.", "ok");
  navigate(currentHashView(), false);
});

sessionClearBtn.addEventListener("click", () => {
  const prevSub = decodeJwtSession(getToken())?.sub;
  sessionTokenInput.value = "";
  setToken("");
  clearConversationStorageForSubject(prevSub);
  updateApprovalsBadge(0);
  updateSessionUi();
  closeSessionDialog();
  notify("Sessão JWT removida.", "ok");
  navigate(currentHashView(), false);
});

updateSessionUi();
navigate(currentHashView(), false);
