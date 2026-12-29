import { clearConversationStorageForSubject, getToken, setToken } from "./api.js";
import { decodeJwtSession, describeApproverRole, describeRuleTriggered } from "./domain.js";
import {
  cleanupApprovalsListeners,
  cleanupOrdersListeners,
  cleanupSuppliersListeners,
  renderApprovalsView,
  renderAuditView,
  renderOrdersView,
  renderResourcesView,
  renderSuppliersView,
} from "./views.js";

const DT_FORMATTER = new Intl.DateTimeFormat("pt-BR", { dateStyle: "short", timeStyle: "medium" });

const root = document.getElementById("app-root");
const banner = document.getElementById("banner");
const bannerContent = document.getElementById("banner-content");
const bannerDismiss = document.getElementById("banner-dismiss");
const sessionChip = document.getElementById("session-chip");
const sessionChipLabel = document.getElementById("session-chip-label");
const sessionDialog = document.getElementById("session-dialog");
const sessionForm = document.getElementById("session-form");
const sessionTokenInput = document.getElementById("session-token-input");
const sessionClearBtn = document.getElementById("session-clear-btn");
const sessionCloseBtn = document.getElementById("session-close-btn");
const sessionPreview = document.getElementById("session-preview");
const approvalsBadge = document.getElementById("approvals-badge");
const navButtons = Array.from(document.querySelectorAll(".nav-btn"));

let bannerTimer = null;
let navigationSeq = 0;

function updateApprovalsBadge(count) {
  if (!approvalsBadge) return;
  const total = Number(count) || 0;
  approvalsBadge.textContent = String(total);
  approvalsBadge.classList.toggle("hidden", total <= 0);
}

function dismissBanner() {
  if (bannerTimer) {
    clearTimeout(bannerTimer);
    bannerTimer = null;
  }
  banner.classList.add("hidden");
}

function notify(message, type = "ok", options = {}) {
  bannerContent.replaceChildren();
  const main = document.createElement("span");
  main.textContent = message;
  bannerContent.append(main);

  if (options.ruleTriggered) {
    const desc = describeRuleTriggered(options.ruleTriggered);
    const ruleLine = document.createElement("span");
    ruleLine.className = "code-hint";
    ruleLine.textContent = `Regra: ${desc.label} (${desc.code})`;
    bannerContent.append(ruleLine);
  }

  banner.className = `banner ${type}`;
  banner.setAttribute("role", type === "error" ? "alert" : "status");
  banner.setAttribute("aria-live", type === "error" ? "assertive" : "polite");

  if (bannerTimer) {
    clearTimeout(bannerTimer);
    bannerTimer = null;
  }
  // Errors stay visible until explicitly dismissed by the user.
  if (type !== "error") {
    bannerTimer = setTimeout(dismissBanner, 5000);
  }
}

function updateSessionUi() {
  const token = getToken();
  const session = decodeJwtSession(token);
  sessionChip.classList.remove("session-chip--empty", "session-chip--active", "session-chip--expired");

  if (!session) {
    sessionChip.classList.add("session-chip--empty");
    sessionChipLabel.textContent = "Conectar sessão";
    sessionPreview.classList.add("hidden");
    sessionPreview.replaceChildren();
    return;
  }

  const roleLabel = session.role && session.role !== "-" ? describeApproverRole(session.role).label : "Sessão";
  const parts = [session.sub, roleLabel];
  if (session.departmentId && session.departmentId !== "-") {
    parts.push(session.departmentId);
  }
  if (!session.validFormat) {
    sessionChip.classList.add("session-chip--expired");
    sessionChipLabel.textContent = "Token inválido";
  } else if (session.isExpired) {
    sessionChip.classList.add("session-chip--expired");
    parts.push("Expirada");
    sessionChipLabel.textContent = parts.join(" · ");
  } else {
    sessionChip.classList.add("session-chip--active");
    parts.push("Ativa");
    sessionChipLabel.textContent = parts.join(" · ");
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
    const span = document.createElement("span");
    const strong = document.createElement("strong");
    strong.textContent = `${k}: `;
    span.append(strong, document.createTextNode(String(v)));
    sessionPreview.append(span);
  }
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

const LEADING_HASH_RE = /^#/;

const currentHashView = () => {
  const raw = location.hash.replace(LEADING_HASH_RE, "").trim();
  const base = raw.split("?")[0].split("/")[0];
  return base || "orders";
};

const currentHashQuery = () => {
  const raw = location.hash.replace(LEADING_HASH_RE, "").trim();
  const qIdx = raw.indexOf("?");
  return qIdx >= 0 ? new URLSearchParams(raw.slice(qIdx + 1)) : new URLSearchParams();
};

const VIEWS = {
  orders: (ctx) =>
    renderOrdersView(root, notify, openSessionDialog, {
      onPendingCountChange: updateApprovalsBadge,
      isActive: ctx.isActive,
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
  const target = VIEWS[view] ? view : "orders";
  const seq = ++navigationSeq;
  const isActive = () => seq === navigationSeq;
  cleanupApprovalsListeners();
  cleanupOrdersListeners();
  cleanupSuppliersListeners();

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

window.addEventListener("hashchange", () => {
  navigate(currentHashView(), false);
});

bannerDismiss.addEventListener("click", dismissBanner);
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
