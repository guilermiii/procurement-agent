import {
  api,
  clearConversationStorageForSubject,
  clearSession,
  getCurrentSession,
  hasActiveSession,
  refreshSession,
} from "./api.js";
import { describeApproverRole, isPrivilegedSession } from "./domain.js";
import { el } from "./ui/dom.js";
import { createBannerController } from "./ui/feedback.js";
import { createManualOrderModal } from "./ui/manual-order-modal.js";
import { cleanupApprovalsListeners, renderApprovalsView } from "./views/approvals.js";
import { cleanupAssistantListeners, renderAssistantView } from "./views/assistant.js";
import { renderAuditView } from "./views/audit.js";
import { renderHomeView } from "./views/home.js";
import { renderLoginView } from "./views/login.js";
import { cleanupOrdersListeners, renderOrdersView } from "./views/orders.js";
import { renderResourcesView } from "./views/resources.js";
import { cleanupSuppliersListeners, renderSuppliersView } from "./views/suppliers.js";

const DT_FORMATTER = new Intl.DateTimeFormat("pt-BR", { dateStyle: "short", timeStyle: "medium" });
const LEADING_HASH_RE = /^#/;
const WHITESPACE_RE = /\s+/;
const PUBLIC_VIEWS = new Set(["home", "login"]);
const BACKOFFICE_VIEWS = new Set(["approvals", "resources", "suppliers", "audit"]);
const HOME_SECTION_ANCHORS = new Set(["como-funciona", "recursos", "governanca"]);
const VIEW_TITLES = {
  home: "Procurement Agent — Compras de TI com IA e Governança",
  login: "Entrar · Procurement Agent",
  assistant: "Assistente IA · Procurement Agent",
  orders: "Pedidos · Procurement Agent",
  approvals: "Aprovações · Procurement Agent",
  resources: "Orçamento & Estoque · Procurement Agent",
  suppliers: "Fornecedores & Catálogo · Procurement Agent",
  audit: "Auditoria · Procurement Agent",
};

const root = document.getElementById("app-root");
const publicRoot = document.getElementById("public-root");
const publicBannerWrap = document.getElementById("public-banner-wrap");
const banner = document.getElementById("banner");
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
const sessionCloseBtn = document.getElementById("session-close-btn");
const sessionHomeLink = document.getElementById("session-home-link");
const sessionLoginLink = document.getElementById("session-login-link");
const sessionLogoutBtn = document.getElementById("session-logout-btn");
const sessionPreview = document.getElementById("session-preview");
const approvalsBadge = document.getElementById("approvals-badge");
const navButtons = Array.from(document.querySelectorAll(".nav-btn"));

const { notify } = createBannerController({
  banner,
  bannerContent: document.getElementById("banner-content"),
  bannerDismiss: document.getElementById("banner-dismiss"),
});

let navigationSeq = 0;
let lastRenderedHash = null;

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

function avatarInitials(displayName, subject) {
  const clean = String(displayName || subject || "").trim();
  if (!clean || clean === "-") return "?";
  const parts = clean.split(WHITESPACE_RE).filter(Boolean);
  if (parts.length >= 2) {
    return `${parts[0][0]}${parts[1][0]}`.toUpperCase();
  }
  return clean.slice(0, 2).toUpperCase();
}

function formatProviderLabel(provider) {
  const code = String(provider || "").toUpperCase();
  if (code === "GITHUB") return "GitHub";
  if (code === "GOOGLE") return "Google";
  return code || "Federado";
}

function updateNavigationVisibility() {
  const session = getCurrentSession();
  const restrictOperational = hasActiveSession() && !isPrivilegedSession(session);
  navButtons.forEach((btn) => {
    const view = btn.dataset.view || "";
    btn.classList.toggle("hidden", restrictOperational && BACKOFFICE_VIEWS.has(view));
  });
  document.querySelectorAll(".nav-group").forEach((group) => {
    const hasVisibleItem = Array.from(group.querySelectorAll(".nav-btn")).some(
      (btn) => !btn.classList.contains("hidden"),
    );
    group.classList.toggle("hidden", !hasVisibleItem);
  });
}

function updateSessionUi() {
  const session = getCurrentSession();
  updateNavigationVisibility();
  sessionChip.classList.remove("session-chip--empty", "session-chip--active", "session-chip--expired");

  if (!session || session.isExpired) {
    sessionChip.classList.add("session-chip--empty");
    if (sessionAvatarText) sessionAvatarText.textContent = "?";
    sessionChipLabel.textContent = "Entrar";
    if (sessionChipSub) sessionChipSub.textContent = "GitHub ou Google";
    sessionPreview.classList.add("hidden");
    sessionPreview.replaceChildren();
    sessionLoginLink?.classList.remove("hidden");
    sessionLogoutBtn?.classList.add("hidden");
    return;
  }

  const roleLabel = session.role && session.role !== "-" ? describeApproverRole(session.role).label : "Autenticado";
  const subParts = [roleLabel];
  if (session.departmentId && session.departmentId !== "-") {
    subParts.push(session.departmentId);
  }
  subParts.push(formatProviderLabel(session.provider));

  sessionChip.classList.add("session-chip--active");
  if (sessionAvatarText) sessionAvatarText.textContent = avatarInitials(session.displayName, session.sub);
  sessionChipLabel.textContent = session.displayName || session.sub;
  if (sessionChipSub) sessionChipSub.textContent = subParts.join(" · ");

  sessionLoginLink?.classList.add("hidden");
  sessionLogoutBtn?.classList.remove("hidden");

  sessionPreview.classList.remove("hidden");
  sessionPreview.replaceChildren();
  const items = [
    ["Nome", session.displayName || session.sub],
    ["Usuário", session.sub],
    ["Provedor", formatProviderLabel(session.provider)],
    ["Papel", session.role !== "-" ? `${roleLabel} (${session.role})` : "Autenticado"],
    ["Depto", session.departmentId],
  ];
  if (session.email) {
    items.push(["E-mail", session.email]);
  }
  if (session.exp !== null) {
    const expDate = new Date(session.exp * 1000);
    items.push(["Expira em", Number.isNaN(expDate.getTime()) ? "Data inválida" : DT_FORMATTER.format(expDate)]);
  }
  for (const [k, v] of items) {
    sessionPreview.append(el("span", {}, [el("strong", { text: `${k}: ` }), document.createTextNode(String(v))]));
  }
}

function openSessionDialog() {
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

async function performLogout() {
  const prevSub = getCurrentSession()?.sub;
  try {
    await api.logout();
  } catch {
    // Always clear local state even if network fails.
  }
  clearSession();
  clearConversationStorageForSubject(prevSub);
  updateApprovalsBadge(0);
  updateSessionUi();
  closeSessionDialog();
  notify("Sessão encerrada.", "ok");
  navigate("home");
}

const currentHashView = () => {
  const raw = location.hash.replace(LEADING_HASH_RE, "").trim();
  const base = raw.split("?")[0].split("/")[0];
  if (base) return base;
  return hasActiveSession() ? "assistant" : "home";
};

const currentHashQuery = () => {
  const raw = location.hash.replace(LEADING_HASH_RE, "").trim();
  const qIdx = raw.indexOf("?");
  return qIdx >= 0 ? new URLSearchParams(raw.slice(qIdx + 1)) : new URLSearchParams();
};

function parseRouteInput(rawRoute) {
  const clean = String(rawRoute || "")
    .replace(LEADING_HASH_RE, "")
    .trim();
  const qIdx = clean.indexOf("?");
  const view = (qIdx >= 0 ? clean.slice(0, qIdx) : clean).split("/")[0];
  const queryString = qIdx >= 0 ? clean.slice(qIdx + 1) : "";
  return { view, queryString, query: new URLSearchParams(queryString) };
}

const manualOrderModal = createManualOrderModal({
  notify,
  navigate: (route) => navigate(route),
});

const VIEWS = {
  home: (ctx) =>
    renderHomeView(publicRoot, notify, openSessionDialog, {
      navigate: (route) => navigate(route),
      initialSection: ctx.initialSection || "",
    }),
  login: (ctx) =>
    renderLoginView(publicRoot, notify, openSessionDialog, {
      navigate: (route) => navigate(route),
      nextRoute: ctx.query.get("next") || "",
      errorCode: ctx.query.get("error") || "",
      isActive: ctx.isActive,
      onLogout: performLogout,
    }),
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

async function navigate(route, updateHash = true) {
  const parsed = parseRouteInput(route);
  const initialSection = HOME_SECTION_ANCHORS.has(parsed.view) ? parsed.view : "";
  const fallback = hasActiveSession() ? "assistant" : "home";
  let target = initialSection ? "home" : VIEWS[parsed.view] ? parsed.view : fallback;
  let redirectedFromRestricted = false;
  if (hasActiveSession() && !isPrivilegedSession(getCurrentSession()) && BACKOFFICE_VIEWS.has(target)) {
    target = "assistant";
    redirectedFromRestricted = true;
  }
  const isPublic = PUBLIC_VIEWS.has(target);
  const seq = ++navigationSeq;
  const isActive = () => seq === navigationSeq;
  cleanupAssistantListeners();
  cleanupApprovalsListeners();
  cleanupOrdersListeners();
  cleanupSuppliersListeners();
  setMobileSidebarOpen(false);
  updateNavigationVisibility();
  document.body.classList.toggle("is-public-route", isPublic);
  if (banner) {
    if (isPublic && publicBannerWrap && banner.parentElement !== publicBannerWrap) {
      publicBannerWrap.append(banner);
    } else if (!isPublic && mainContent && root && banner.parentElement !== mainContent) {
      mainContent.insertBefore(banner, root);
    }
  }
  if (mainContent) {
    mainContent.classList.toggle("main-content--assistant", target === "assistant");
  }
  document.title = VIEW_TITLES[target] || "Procurement Agent";

  navButtons.forEach((btn) => {
    const active = !isPublic && btn.dataset.view === target;
    btn.classList.toggle("active", active);
    if (active) {
      btn.setAttribute("aria-current", "page");
    } else {
      btn.removeAttribute("aria-current");
    }
  });
  const targetHash = initialSection
    ? `#${initialSection}`
    : !redirectedFromRestricted && parsed.queryString
      ? `#${target}?${parsed.queryString}`
      : `#${target}`;
  if (redirectedFromRestricted) {
    lastRenderedHash = "#assistant";
    if (location.hash !== "#assistant") {
      history.replaceState(null, "", "#assistant");
    }
    notify("Área gerencial restrita ao perfil de liderança.", "warn");
  } else if (updateHash && location.hash !== targetHash) {
    lastRenderedHash = targetHash;
    location.hash = targetHash;
  } else {
    lastRenderedHash = location.hash || "";
  }
  const query = redirectedFromRestricted ? new URLSearchParams() : updateHash ? parsed.query : currentHashQuery();
  try {
    await VIEWS[target]({ isActive, query, initialSection });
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
  const currentHash = location.hash || "";
  if (currentHash === lastRenderedHash) {
    return;
  }
  navigate(currentHash, false);
});

sessionChip.addEventListener("click", openSessionDialog);
sessionCloseBtn.addEventListener("click", closeSessionDialog);
if (sessionHomeLink) {
  sessionHomeLink.addEventListener("click", (e) => {
    e.preventDefault();
    closeSessionDialog();
    navigate("home");
  });
}
if (sessionLoginLink) {
  sessionLoginLink.addEventListener("click", (e) => {
    e.preventDefault();
    closeSessionDialog();
    navigate("login");
  });
}
if (sessionLogoutBtn) {
  sessionLogoutBtn.addEventListener("click", performLogout);
}

(async () => {
  await refreshSession();
  updateSessionUi();
  navigate(currentHashView(), false);
})();
