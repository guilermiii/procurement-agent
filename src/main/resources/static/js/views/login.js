import { api, getCurrentSession, hasActiveSession } from "../api.js";
import { describeApproverRole } from "../domain.js";
import { el } from "../ui/dom.js";

const ALLOWED_NEXT_ROUTES = new Set(["assistant", "orders", "approvals", "resources", "suppliers", "audit"]);

const ERROR_MESSAGES = {
  oauth_failed: "Não foi possível concluir a autenticação com o provedor selecionado. Tente novamente.",
  account_disabled: "Sua conta federada está desativada neste ambiente. Entre em contato com o administrador.",
};

const ACCESS_ROLES = [
  {
    role: "Solicitante",
    code: "ROLE_EMPLOYEE",
    access: "Cria pedidos, usa Assistente IA e consulta próprios registros.",
  },
  {
    role: "Coordenador de TI",
    code: "ROLE_IT_COORDINATOR",
    access: "Decide aprovações N0 (R$ 500,01 a R$ 2.000,00) e consulta gestão em leitura global.",
  },
  {
    role: "Gestor de TI",
    code: "ROLE_IT_MANAGER",
    access: "Decide aprovações N0/N1 (até R$ 5.000,00) com verificação de SoD.",
  },
  {
    role: "Diretor de TI",
    code: "ROLE_IT_DIRECTOR",
    access: "Decide N0/N1/N2 (até R$ 25.000,00) e gerencia catálogo e fornecedores.",
  },
  { role: "Admin", code: "ROLE_ADMIN", access: "Gere cadastros mestres e consulta telemetria operacional." },
];

function resolveNextRoute(rawNext) {
  const candidate = String(rawNext || "")
    .trim()
    .toLowerCase();
  return ALLOWED_NEXT_ROUTES.has(candidate) ? candidate : "assistant";
}

function createBrandMark() {
  const ns = "http://www.w3.org/2000/svg";
  const svg = document.createElementNS(ns, "svg");
  svg.setAttribute("width", "14");
  svg.setAttribute("height", "14");
  svg.setAttribute("viewBox", "0 0 16 16");
  svg.setAttribute("fill", "none");
  svg.setAttribute("aria-hidden", "true");
  const path = document.createElementNS(ns, "path");
  path.setAttribute("d", "M3 3h10v10H3V3zm2.5 3.5h5M5.5 9.5h3");
  path.setAttribute("stroke", "currentColor");
  path.setAttribute("stroke-width", "1.5");
  path.setAttribute("stroke-linecap", "round");
  svg.append(path);
  return el("span", { class: "brand-mark", "aria-hidden": "true" }, [svg]);
}

function createGitHubIcon() {
  const ns = "http://www.w3.org/2000/svg";
  const svg = document.createElementNS(ns, "svg");
  svg.setAttribute("width", "18");
  svg.setAttribute("height", "18");
  svg.setAttribute("viewBox", "0 0 24 24");
  svg.setAttribute("fill", "currentColor");
  svg.setAttribute("aria-hidden", "true");
  const path = document.createElementNS(ns, "path");
  path.setAttribute(
    "d",
    "M12 .5C5.65.5.5 5.65.5 12c0 5.08 3.29 9.39 7.86 10.91.58.11.79-.25.79-.55 0-.27-.01-1.17-.02-2.12-3.2.7-3.88-1.36-3.88-1.36-.52-1.33-1.28-1.69-1.28-1.69-1.04-.71.08-.7.08-.7 1.15.08 1.76 1.18 1.76 1.18 1.02 1.76 2.69 1.25 3.34.96.1-.74.4-1.25.73-1.54-2.55-.29-5.24-1.28-5.24-5.68 0-1.26.45-2.28 1.18-3.09-.12-.29-.51-1.46.11-3.05 0 0 .97-.31 3.17 1.18a11 11 0 0 1 5.77 0c2.2-1.49 3.17-1.18 3.17-1.18.62 1.59.23 2.76.11 3.05.74.81 1.18 1.83 1.18 3.09 0 4.41-2.69 5.38-5.25 5.67.41.36.78 1.06.78 2.13 0 1.54-.01 2.78-.01 3.16 0 .31.21.67.8.55A11.51 11.51 0 0 0 23.5 12C23.5 5.65 18.35.5 12 .5z",
  );
  svg.append(path);
  return svg;
}

function createGoogleIcon() {
  const ns = "http://www.w3.org/2000/svg";
  const svg = document.createElementNS(ns, "svg");
  svg.setAttribute("width", "18");
  svg.setAttribute("height", "18");
  svg.setAttribute("viewBox", "0 0 24 24");
  svg.setAttribute("fill", "none");
  svg.setAttribute("aria-hidden", "true");
  const p1 = document.createElementNS(ns, "path");
  p1.setAttribute(
    "d",
    "M21.8 12.23c0-.71-.06-1.4-.18-2.05H12v3.88h5.5a4.7 4.7 0 0 1-2.04 3.08v2.56h3.3c1.93-1.78 3.04-4.4 3.04-7.47z",
  );
  p1.setAttribute("fill", "#4285F4");
  const p2 = document.createElementNS(ns, "path");
  p2.setAttribute(
    "d",
    "M12 22c2.76 0 5.07-.91 6.76-2.48l-3.3-2.56c-.92.61-2.08.98-3.46.98-2.66 0-4.92-1.8-5.73-4.22H2.86v2.64A10 10 0 0 0 12 22z",
  );
  p2.setAttribute("fill", "#34A853");
  const p3 = document.createElementNS(ns, "path");
  p3.setAttribute(
    "d",
    "M6.27 13.72A6 6 0 0 1 5.95 12c0-.6.1-1.18.32-1.72V7.64H2.86A10 10 0 0 0 2 12c0 1.61.39 3.14 1.06 4.36l3.21-2.64z",
  );
  p3.setAttribute("fill", "#FBBC05");
  const p4 = document.createElementNS(ns, "path");
  p4.setAttribute(
    "d",
    "M12 6.06c1.5 0 2.85.52 3.91 1.53l2.93-2.93C17.07 3 14.76 2 12 2a10 10 0 0 0-9.14 5.64l3.41 2.64C7.08 7.86 9.34 6.06 12 6.06z",
  );
  p4.setAttribute("fill", "#EA4335");
  svg.append(p1, p2, p3, p4);
  return svg;
}

function buildProviderButton({ id, label, icon, href, enabled, loading }) {
  const statusText = loading ? "Verificando..." : enabled ? null : "Não configurado";
  if (enabled && !loading) {
    return el("a", { id, href, class: `btn sso-btn sso-btn--${id.replace("login-", "").replace("-btn", "")}` }, [
      icon,
      el("span", { class: "sso-btn-label", text: label }),
    ]);
  }
  return el(
    "button",
    {
      id,
      type: "button",
      class: "btn sso-btn sso-btn--disabled",
      disabled: "disabled",
      "aria-disabled": "true",
    },
    [
      icon,
      el("span", { class: "sso-btn-label", text: label }),
      statusText ? el("span", { class: "badge badge-neutral sso-btn-status", text: statusText }) : null,
    ],
  );
}

export async function renderLoginView(container, _notify, _openSessionDialog, options = {}) {
  const navigate =
    options.navigate ||
    ((view) => {
      location.hash = view;
    });
  const onLogout = options.onLogout || (() => navigate("home"));
  const isActive = typeof options.isActive === "function" ? options.isActive : () => true;
  const nextRoute = resolveNextRoute(options.nextRoute);
  const errorCode = String(options.errorCode || "").trim();
  const errorMessage = ERROR_MESSAGES[errorCode] || "";
  const session = getCurrentSession();
  const isAuthenticated = hasActiveSession();

  const providersHost = el("div", { id: "login-providers", class: "sso-providers" });
  const providerHint = el("p", {
    id: "login-provider-hint",
    class: "login-field-hint",
    text: "Carregando provedores disponíveis...",
  });

  function renderProviders(state, loading = false) {
    const githubEnabled = Boolean(state?.github);
    const googleEnabled = Boolean(state?.google);
    providersHost.replaceChildren(
      buildProviderButton({
        id: "login-github-btn",
        label: "Continuar com GitHub",
        icon: createGitHubIcon(),
        href: `/oauth2/authorization/github?next=${encodeURIComponent(nextRoute)}`,
        enabled: githubEnabled,
        loading,
      }),
      buildProviderButton({
        id: "login-google-btn",
        label: "Continuar com Google",
        icon: createGoogleIcon(),
        href: `/oauth2/authorization/google?next=${encodeURIComponent(nextRoute)}`,
        enabled: googleEnabled,
        loading,
      }),
    );

    if (loading) {
      providerHint.textContent = "Verificando provedores OAuth2 habilitados...";
    } else if (!githubEnabled && !googleEnabled) {
      providerHint.textContent =
        "Nenhum provedor federado está configurado neste ambiente (defina GITHUB_CLIENT_ID/SECRET ou GOOGLE_CLIENT_ID/SECRET).";
    } else {
      providerHint.textContent =
        "Você será redirecionado ao provedor escolhido e retornará automaticamente com cookie HttpOnly seguro.";
    }
  }

  renderProviders({ github: false, google: false }, true);

  const errorBanner = errorMessage
    ? el("div", {
        id: "login-error",
        class: "notice-bar notice-bar--danger login-alert",
        role: "alert",
        text: errorMessage,
      })
    : null;

  const activeSessionBanner = isAuthenticated
    ? el("div", { class: "login-active-session", id: "login-active-session" }, [
        el("div", { class: "login-active-session-info" }, [
          el("span", { class: "badge badge-ok" }, [
            el("span", { class: "status-dot status-dot--ok", "aria-hidden": "true" }),
            document.createTextNode("Sessão ativa"),
          ]),
          el("strong", { text: session.displayName || session.sub }),
          el("span", {
            class: "muted",
            text: `${session.departmentId !== "-" ? session.departmentId : "TI"} · ${
              session.role !== "-" ? describeApproverRole(session.role).label : "Autenticado"
            }`,
          }),
        ]),
        el("div", { class: "actions" }, [
          el("button", {
            type: "button",
            class: "btn btn-primary",
            text: `Continuar como ${session.displayName || session.sub}`,
            onclick: () => navigate(nextRoute),
          }),
          el("button", {
            type: "button",
            class: "btn btn-secondary",
            text: "Sair",
            onclick: () => onLogout(),
          }),
        ]),
      ])
    : null;

  const authCard = el("section", { class: "login-card", "aria-labelledby": "login-title" }, [
    el("a", {
      href: "#home",
      class: "login-back-link",
      text: "← Voltar para início",
      onclick: (e) => {
        e.preventDefault();
        navigate("home");
      },
    }),
    el("div", { class: "login-brand" }, [
      createBrandMark(),
      el("span", { class: "brand-title", text: "Procurement Agent" }),
    ]),
    el("h1", { id: "login-title", class: "login-title", text: "Acesse sua área de compras" }),
    el("p", {
      class: "login-subtitle",
      text: "Entre com sua conta corporativa GitHub ou Google via OAuth2 federado para acessar o Assistente IA, pedidos, aprovações e auditoria.",
    }),
    nextRoute !== "assistant"
      ? el("div", { class: "login-redirect-hint" }, [
          el("span", { text: "Após entrar, você será redirecionado para " }),
          el("strong", { text: `#${nextRoute}` }),
          el("span", { text: "." }),
        ])
      : null,
    errorBanner,
    activeSessionBanner,
    providersHost,
    providerHint,
    el("p", {
      class: "login-security-note",
      text: "Nenhum token fica exposto em URL, localStorage ou sessionStorage. A sessão usa cookie HttpOnly SameSite=Lax com proteção CSRF e RBAC no backend.",
    }),
  ]);

  const guidePanel = el("aside", { class: "login-guide", "aria-label": "Guia de acesso e permissões" }, [
    el("div", { class: "login-guide-inner" }, [
      el("span", { class: "home-section-kicker", text: "Login federado OAuth2" }),
      el("h2", { class: "login-guide-title", text: "Como funciona a segurança" }),
      el("p", {
        class: "login-guide-desc",
        text: "Identidade verificada pelo provedor (GitHub/Google) e provisionada automaticamente no backend em federated_users — sem senhas locais.",
      }),
      el("div", { class: "login-claims-box" }, [
        el("h3", { text: "Garantias de sessão" }),
        el("div", { class: "login-claims-chips" }, [
          el("span", { class: "badge badge-neutral mono", text: "Cookie HttpOnly" }),
          el("span", { class: "badge badge-neutral mono", text: "SameSite=Lax" }),
          el("span", { class: "badge badge-neutral mono", text: "CSRF Origin" }),
          el("span", { class: "badge badge-neutral mono", text: "Stateless OAuth2" }),
        ]),
      ]),
      el("div", { class: "login-roles-list" }, [
        el("h3", { text: "Papéis e permissões" }),
        ...ACCESS_ROLES.map((item) =>
          el("div", { class: "login-role-row" }, [
            el("div", { class: "login-role-head" }, [
              el("strong", { text: item.role }),
              el("span", { class: "code-hint", text: item.code }),
            ]),
            el("p", { text: item.access }),
          ]),
        ),
      ]),
    ]),
  ]);

  const page = el("div", { class: "login-page" }, [el("main", { class: "login-shell" }, [authCard, guidePanel])]);

  container.replaceChildren(page);

  try {
    const providers = await api.getAuthProviders();
    if (!isActive()) return;
    renderProviders(providers, false);
  } catch {
    if (!isActive()) return;
    renderProviders({ github: false, google: false }, false);
    providerHint.textContent = "Não foi possível consultar os provedores de login no momento.";
  }
}
