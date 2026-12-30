import { clearConversationStorageForSubject, getToken, setToken } from "../api.js";
import { decodeJwtSession, describeApproverRole } from "../domain.js";
import { el, formatDateTime } from "../ui/dom.js";

const SAMPLE_JWT_SNIPPET = `node -e '
const crypto = require("crypto");
const secret = process.env.JWT_SECRET;
if (!secret) throw new Error("Defina JWT_SECRET");
const enc = (o) => Buffer.from(JSON.stringify(o)).toString("base64url");
const h = enc({ alg: "HS256", typ: "JWT" });
const p = enc({
  sub: "joao",
  roles: ["ROLE_IT_MANAGER"],
  department_id: "TI",
  exp: Math.floor(Date.now() / 1000) + 3600
});
const sig = crypto.createHmac("sha256", secret).update(h + "." + p).digest("base64url");
console.log(h + "." + p + "." + sig);
'`;

const ACCESS_ROLES = [
  { role: "Solicitante", code: "JWT válido", access: "Cria pedidos, usa Assistente IA e consulta próprios registros." },
  {
    role: "Gestor de TI",
    code: "ROLE_IT_MANAGER",
    access: "Decide aprovações N1 (até R$ 5.000,00) com verificação de SoD.",
  },
  {
    role: "Diretor de TI",
    code: "ROLE_IT_DIRECTOR",
    access: "Decide N1/N2 (até R$ 25.000,00) e gerencia catálogo e fornecedores.",
  },
  { role: "Admin", code: "ROLE_ADMIN", access: "Gere cadastros mestres e consulta telemetria operacional." },
];

const ALLOWED_NEXT_ROUTES = new Set(["assistant", "orders", "approvals", "resources", "suppliers", "audit"]);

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

function formatExpirationClaim(expSeconds) {
  if (expSeconds === null) {
    return "Sem claim exp";
  }
  const expDate = new Date(expSeconds * 1000);
  if (Number.isNaN(expDate.getTime())) {
    return "Data inválida";
  }
  return formatDateTime(expDate.toISOString());
}

function buildPreviewContent(tokenValue) {
  const clean = String(tokenValue || "").trim();
  if (!clean) {
    return null;
  }
  const session = decodeJwtSession(clean);
  if (!session) {
    return null;
  }
  if (!session.validFormat) {
    return {
      tone: "danger",
      badge: "Formato inválido",
      summary: "O token precisa estar no formato header.payload.signature em Base64URL.",
      rows: [],
      session,
    };
  }
  const roleDesc = session.role && session.role !== "-" ? describeApproverRole(session.role).label : "Padrão";
  const rows = [
    ["Usuário (sub)", session.sub],
    ["Papel principal", session.role !== "-" ? `${roleDesc} (${session.role})` : "Autenticado padrão"],
    ["Departamento", session.departmentId],
    ["Expiração", formatExpirationClaim(session.exp)],
  ];
  if (session.isExpired) {
    return {
      tone: "danger",
      badge: "Token expirado",
      summary: "A claim exp indica que este JWT já expirou. Emita um novo token para entrar.",
      rows,
      session,
    };
  }
  return {
    tone: "ok",
    badge: "Formato válido · Ativo",
    summary: "Pronto para autenticação na API. A assinatura será validada pelo servidor.",
    rows,
    session,
  };
}

export function renderLoginView(container, notify, _openSessionDialog, options = {}) {
  const navigate =
    options.navigate ||
    ((view) => {
      location.hash = view;
    });
  const onSessionChange = options.onSessionChange || (() => {});
  const nextRoute = resolveNextRoute(options.nextRoute);
  const currentSession = decodeJwtSession(getToken());
  const hasActiveSession = Boolean(currentSession?.validFormat && !currentSession.isExpired);

  const errorBox = el("div", {
    id: "login-error",
    class: "notice-bar notice-bar--danger login-alert hidden",
    role: "alert",
  });
  const previewBox = el("div", {
    id: "login-token-preview",
    class: "login-preview hidden",
    "aria-live": "polite",
  });

  const tokenInput = el("textarea", {
    id: "login-token-input",
    class: "mono login-token-input",
    rows: "5",
    placeholder: "Cole seu token Bearer JWT (eyJhbGciOi...)",
    autocomplete: "off",
    spellcheck: "false",
    "aria-describedby": "login-token-hint login-error",
  });

  const submitBtn = el("button", {
    type: "submit",
    id: "login-submit-btn",
    class: "btn btn-primary login-submit-btn",
    text: "Entrar no produto",
  });

  function showError(message) {
    if (!message) {
      errorBox.classList.add("hidden");
      errorBox.textContent = "";
      return;
    }
    errorBox.textContent = message;
    errorBox.classList.remove("hidden");
  }

  function renderPreview(value) {
    const info = buildPreviewContent(value);
    if (!info) {
      previewBox.classList.add("hidden");
      previewBox.replaceChildren();
      return null;
    }
    previewBox.className = `login-preview login-preview--${info.tone}`;
    previewBox.replaceChildren(
      el("div", { class: "login-preview-head" }, [
        el("span", { class: "login-preview-title", text: "Prévia local das claims (UX)" }),
        el("span", { class: `badge badge-${info.tone}` }, [
          el("span", { class: `status-dot status-dot--${info.tone}`, "aria-hidden": "true" }),
          document.createTextNode(info.badge),
        ]),
      ]),
      el("p", { class: "login-preview-summary", text: info.summary }),
    );
    if (info.rows.length > 0) {
      previewBox.append(
        el(
          "dl",
          { class: "login-preview-grid" },
          info.rows.map(([label, val]) =>
            el("div", { class: "login-preview-item" }, [
              el("dt", { text: label }),
              el("dd", { class: "tabular-nums", text: String(val) }),
            ]),
          ),
        ),
      );
    }
    return info.session;
  }

  tokenInput.addEventListener("input", () => {
    showError("");
    renderPreview(tokenInput.value);
  });

  const clearInputBtn = el("button", {
    type: "button",
    class: "link-btn login-inline-action",
    text: "Limpar",
    onclick: () => {
      tokenInput.value = "";
      showError("");
      renderPreview("");
      tokenInput.focus();
    },
  });

  const form = el(
    "form",
    {
      id: "login-form",
      class: "login-form",
      novalidate: "novalidate",
      onsubmit: (e) => {
        e.preventDefault();
        const raw = tokenInput.value.trim();
        if (!raw) {
          showError("Cole um token Bearer JWT para continuar.");
          tokenInput.focus();
          return;
        }
        const session = renderPreview(raw);
        if (!session?.validFormat) {
          showError("Token JWT com formato inválido. Verifique se possui header, payload e assinatura.");
          tokenInput.focus();
          return;
        }
        if (session.isExpired) {
          showError("Este token JWT já expirou. Informe um token ativo para acessar o produto.");
          tokenInput.focus();
          return;
        }
        const prevSub = decodeJwtSession(getToken())?.sub;
        const subjectChanged = Boolean(prevSub && prevSub !== session.sub);
        if (subjectChanged) {
          clearConversationStorageForSubject(prevSub);
        }
        setToken(raw);
        onSessionChange({ subjectChanged });
        notify(`Sessão iniciada como ${session.sub}.`, "ok");
        navigate(nextRoute);
      },
    },
    [
      el("div", { class: "field login-field" }, [
        el("div", { class: "login-label-row" }, [
          el("label", { for: "login-token-input", text: "Token Bearer JWT" }),
          clearInputBtn,
        ]),
        tokenInput,
        el("p", {
          id: "login-token-hint",
          class: "login-field-hint",
          text: "Cole o token emitido pelo seu provedor OAuth2/OIDC ou pelo ambiente local HS256.",
        }),
      ]),
      errorBox,
      previewBox,
      submitBtn,
      el("p", {
        class: "login-security-note",
        text: "Armazenado apenas em sessionStorage nesta aba. A decodificação local serve exclusivamente para UX — toda validação criptográfica e RBAC ocorre no backend.",
      }),
    ],
  );

  const activeSessionBanner = hasActiveSession
    ? el("div", { class: "login-active-session", id: "login-active-session" }, [
        el("div", { class: "login-active-session-info" }, [
          el("span", { class: "badge badge-ok" }, [
            el("span", { class: "status-dot status-dot--ok", "aria-hidden": "true" }),
            document.createTextNode("Sessão ativa"),
          ]),
          el("strong", { text: currentSession.sub }),
          el("span", {
            class: "muted",
            text: `${currentSession.departmentId !== "-" ? currentSession.departmentId : "Depto padrão"} · ${
              currentSession.role !== "-" ? describeApproverRole(currentSession.role).label : "Autenticado"
            }`,
          }),
        ]),
        el("div", { class: "actions" }, [
          el("button", {
            type: "button",
            class: "btn btn-primary",
            text: `Continuar como ${currentSession.sub}`,
            onclick: () => navigate(nextRoute),
          }),
          el("button", {
            type: "button",
            class: "btn btn-secondary",
            text: "Encerrar",
            onclick: () => {
              clearConversationStorageForSubject(currentSession.sub);
              setToken("");
              onSessionChange({ subjectChanged: true });
              notify("Sessão encerrada.", "ok");
              renderLoginView(container, notify, _openSessionDialog, options);
              document.getElementById("login-token-input")?.focus();
            },
          }),
        ]),
      ])
    : null;

  const copyStatus = el("span", { class: "login-copy-status", "aria-live": "polite" });
  const copyBtn = el("button", {
    type: "button",
    class: "btn btn-secondary login-copy-btn",
    text: "Copiar comando",
    onclick: async () => {
      try {
        await navigator.clipboard.writeText(SAMPLE_JWT_SNIPPET);
        copyStatus.textContent = "Copiado!";
      } catch {
        copyStatus.textContent = "Selecione e copie manualmente.";
      }
    },
  });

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
      text: "Autenticação stateless via Bearer JWT para acessar Assistente IA, pedidos, aprovações, orçamentos e auditoria.",
    }),
    nextRoute !== "assistant"
      ? el("div", { class: "login-redirect-hint" }, [
          el("span", { text: "Após entrar, você será redirecionado para " }),
          el("strong", { text: `#${nextRoute}` }),
          el("span", { text: "." }),
        ])
      : null,
    activeSessionBanner,
    form,
  ]);

  const guidePanel = el("aside", { class: "login-guide", "aria-label": "Guia de acesso e permissões" }, [
    el("div", { class: "login-guide-inner" }, [
      el("span", { class: "home-section-kicker", text: "Acesso seguro" }),
      el("h2", { class: "login-guide-title", text: "Como funciona a autenticação" }),
      el("p", {
        class: "login-guide-desc",
        text: "Este ambiente opera como OAuth2 Resource Server stateless. Não armazenamos senhas no front-end nem embutimos chaves secretas no navegador.",
      }),
      el("div", { class: "login-claims-box" }, [
        el("h3", { text: "Claims esperadas no payload" }),
        el("div", { class: "login-claims-chips" }, [
          el("span", { class: "badge badge-neutral mono", text: "sub" }),
          el("span", { class: "badge badge-neutral mono", text: "department_id" }),
          el("span", { class: "badge badge-neutral mono", text: "roles / scope" }),
          el("span", { class: "badge badge-neutral mono", text: "exp" }),
        ]),
      ]),
      el("details", { class: "disclosure login-snippet-details" }, [
        el("summary", { text: "Gerar token local de desenvolvimento (HS256)" }),
        el("div", { class: "disclosure-body" }, [
          el("p", {
            class: "login-snippet-note",
            text: "Use a mesma variável JWT_SECRET configurada na sua instância local do backend.",
          }),
          el("pre", { class: "login-code-block mono" }, [el("code", { text: SAMPLE_JWT_SNIPPET })]),
          el("div", { class: "login-copy-row" }, [copyBtn, copyStatus]),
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
}
