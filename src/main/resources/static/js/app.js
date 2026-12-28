import { getToken, setToken } from "./api.js";
import { renderApprovalsView, renderAuditView, renderOrdersView, renderResourcesView } from "./views.js";

const root = document.getElementById("app-root");
const banner = document.getElementById("banner");
const jwtInput = document.getElementById("jwt-input");
const saveTokenBtn = document.getElementById("save-token-btn");
const navButtons = Array.from(document.querySelectorAll(".nav-btn"));

let bannerTimer = null;

function notify(message, type = "ok") {
  banner.textContent = message;
  banner.className = `banner ${type}`;
  if (bannerTimer) clearTimeout(bannerTimer);
  bannerTimer = setTimeout(() => banner.classList.add("hidden"), 5000);
}

const VIEWS = {
  orders: () => renderOrdersView(root, notify),
  approvals: () => renderApprovalsView(root, notify),
  resources: () => renderResourcesView(root, notify),
  audit: () => renderAuditView(root, notify),
};

async function navigate(view) {
  const target = VIEWS[view] ? view : "orders";
  navButtons.forEach((btn) => {
    btn.classList.toggle("active", btn.dataset.view === target);
  });
  location.hash = target;
  await VIEWS[target]();
}

navButtons.forEach((btn) => {
  btn.addEventListener("click", () => navigate(btn.dataset.view));
});

jwtInput.value = getToken();
saveTokenBtn.addEventListener("click", () => {
  setToken(jwtInput.value);
  notify(jwtInput.value.trim() ? "Token JWT salvo na sessão." : "Token JWT removido.", "ok");
  navigate(location.hash.replace("#", "") || "orders");
});

navigate(location.hash.replace("#", "") || "orders");
