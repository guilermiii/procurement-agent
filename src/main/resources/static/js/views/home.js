import { getCurrentSession, hasActiveSession } from "../api.js";
import { describeApproverRole } from "../domain.js";
import { el } from "../ui/dom.js";

const TRUST_METRICS = [
  { value: "R$ 500", label: "Auto-aprovação determinística", detail: "1 unidade dentro do orçamento" },
  { value: "24h", label: "Proteção Anti-Split e Hold TTL", detail: "Bloqueia fracionamento e libera reserva" },
  { value: "3", label: "Cotações mínimas homologadas", detail: "Com validação InfoSec e DPA" },
  { value: "100%", label: "Decisões auditadas", detail: "Trilha imutável no PostgreSQL" },
];

const WORKFLOW_STEPS = [
  {
    number: "01",
    title: "Descreva ou preencha o pedido",
    description:
      "Converse com o Assistente IA em linguagem natural com streaming de etapas ou use o formulário estruturado com Idempotency-Key.",
  },
  {
    number: "02",
    title: "Validação determinística no backend",
    description:
      "O motor de regras checa estoque interno, Shadow IT, conformidade InfoSec/DPA, saldo CAPEX/OPEX e janela antifragmentação de 24h.",
  },
  {
    number: "03",
    title: "Aprovação humana e trilha imutável",
    description:
      "Pedidos acima da alçada vão para a inbox N1/N2 com Budget Hold ativo, segregação de funções (SoD) e auditoria completa.",
  },
];

const PRODUCT_MODULES = [
  {
    view: "assistant",
    tag: "Solicitar",
    title: "Assistente IA guiado",
    description: "Conversas multi-turno com modo consulta sem efeito colateral, prévia determinística e streaming SSE.",
    iconPath: "M8 2l1.4 3.6L13 7l-3.6 1.4L8 12l-1.4-3.6L3 7l3.6-1.4L8 2z",
  },
  {
    view: "orders",
    tag: "Solicitar",
    title: "Gestão de Pedidos",
    description: "Tabela enxuta com filtros por status e despesa, modal idempotente e drawer com trilha de decisão.",
    iconPath: "M3 4h10M3 8h10M3 12h6",
  },
  {
    view: "approvals",
    tag: "Operação",
    title: "Inbox de Aprovações",
    description: "Master-detail ágil com atalhos J/K/A/R, alertas de SoD/alçada e expiração automática de reservas.",
    iconPath: "M2.5 8.5l3.2 3.2L13.5 4",
  },
  {
    view: "resources",
    tag: "Operação",
    title: "Orçamento & Estoque",
    description: "Visibilidade de saldo CAPEX/OPEX reservado vs disponível e reaproveitamento de estoque interno.",
    iconPath: "M3 12V7m5 5V4m5 8V9",
  },
  {
    view: "suppliers",
    tag: "Governança",
    title: "Fornecedores & Catálogo",
    description: "Cadastro mestre com status InfoSec/DPA, comparação de cotações e fila de inclusão no catálogo.",
    iconPath: "M2.5 6.5L8 3l5.5 3.5V13h-11V6.5z",
  },
  {
    view: "audit",
    tag: "Governança",
    title: "Auditoria imutável",
    description: "Ledger completo com regra acionada (RuleCode), ator, justificativa, tokens e custo estimado em USD.",
    iconPath: "M8 2L3 4v4c0 3 2.1 5.1 5 6 2.9-.9 5-3 5-6V4L8 2z",
  },
];

const DOA_ROWS = [
  { range: "Até R$ 500,00 (1 un.)", approver: "Aprovação automática", rule: "AUTO_APPROVAL_UP_TO_500", tone: "ok" },
  {
    range: "R$ 500,01 a R$ 2.000,00",
    approver: "Coordenador de TI (N0)",
    rule: "COORDINATOR_APPROVAL_UP_TO_2000",
    tone: "warn",
  },
  {
    range: "R$ 2.000,01 a R$ 5.000,00",
    approver: "Gestor de TI (N1)",
    rule: "MANAGER_APPROVAL_UP_TO_5000",
    tone: "warn",
  },
  {
    range: "R$ 5.000,01 a R$ 25.000,00",
    approver: "Diretor de TI (N2)",
    rule: "DIRECTOR_APPROVAL_UP_TO_25000",
    tone: "warn",
  },
  { range: "Acima de R$ 25.000,00", approver: "Bloqueado pela política", rule: "EXCEEDS_MAX_LIMIT", tone: "danger" },
];

const GUARDRAIL_ITEMS = [
  "Identidade (sub, department_id, roles) extraída exclusivamente do JWT no backend.",
  "Dinheiro, TCV, alçadas e SoD calculados com BigDecimal no serviço — nunca pelo LLM.",
  "Proteção contra prompt injection, homógrafos e IDOR em todas as leituras.",
  "Idempotency-Key obrigatória em mutações e streaming SSE com cancelamento seguro.",
];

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

function createModuleIcon(d) {
  const ns = "http://www.w3.org/2000/svg";
  const svg = document.createElementNS(ns, "svg");
  svg.setAttribute("width", "16");
  svg.setAttribute("height", "16");
  svg.setAttribute("viewBox", "0 0 16 16");
  svg.setAttribute("fill", "none");
  svg.setAttribute("aria-hidden", "true");
  const path = document.createElementNS(ns, "path");
  path.setAttribute("d", d);
  path.setAttribute("stroke", "currentColor");
  path.setAttribute("stroke-width", "1.5");
  path.setAttribute("stroke-linecap", "round");
  path.setAttribute("stroke-linejoin", "round");
  svg.append(path);
  return el("span", { class: "home-module-icon", "aria-hidden": "true" }, [svg]);
}

function buildProductPreview() {
  const preview = el("div", { class: "home-preview-shell", "aria-label": "Prévia visual do Procurement Agent" }, [
    el("div", { class: "home-preview-chrome" }, [
      el("div", { class: "home-preview-dots", "aria-hidden": "true" }, [
        el("span", { class: "home-preview-dot" }),
        el("span", { class: "home-preview-dot" }),
        el("span", { class: "home-preview-dot" }),
      ]),
      el("span", { class: "home-preview-url mono", text: "procurement-agent / #assistant" }),
      el("span", { class: "badge badge-ok" }, [
        el("span", { class: "status-dot status-dot--ok", "aria-hidden": "true" }),
        document.createTextNode("JWT stateless"),
      ]),
    ]),
    el("div", { class: "home-preview-grid" }, [
      el("aside", { class: "home-preview-rail", "aria-hidden": "true" }, [
        el("div", { class: "home-preview-rail-brand" }, [createBrandMark(), el("span", { text: "Procurement" })]),
        el("div", { class: "home-preview-rail-item is-active", text: "Assistente IA" }),
        el("div", { class: "home-preview-rail-item", text: "Pedidos" }),
        el("div", { class: "home-preview-rail-item", text: "Aprovações" }),
        el("div", { class: "home-preview-rail-item", text: "Orçamento" }),
        el("div", { class: "home-preview-rail-item", text: "Fornecedores" }),
        el("div", { class: "home-preview-rail-item", text: "Auditoria" }),
      ]),
      el("div", { class: "home-preview-chat" }, [
        el("div", { class: "home-preview-bubble home-preview-bubble--user" }, [
          el("span", { class: "home-preview-bubble-label", text: "Solicitante · Engenharia" }),
          el("p", { text: 'Preciso de 2 monitores Dell 27" para novos desenvolvedores.' }),
        ]),
        el("div", { class: "home-preview-bubble home-preview-bubble--steps" }, [
          el("div", { class: "home-preview-step" }, [
            el("span", { class: "status-dot status-dot--ok", "aria-hidden": "true" }),
            el("span", { text: "Estoque interno verificado · 0 disponíveis" }),
          ]),
          el("div", { class: "home-preview-step" }, [
            el("span", { class: "status-dot status-dot--ok", "aria-hidden": "true" }),
            el("span", { text: "Fornecedores InfoSec/DPA · 3 cotações ativas" }),
          ]),
          el("div", { class: "home-preview-step" }, [
            el("span", { class: "status-dot status-dot--warn", "aria-hidden": "true" }),
            el("span", { text: "Alçada calculada · Gestor de TI (N1)" }),
          ]),
        ]),
        el("div", { class: "home-preview-bubble home-preview-bubble--assistant" }, [
          el("span", { class: "home-preview-bubble-label", text: "Assistente IA · Prévia determinística" }),
          el("p", {
            text: "Menor cotação homologada encontrada por R$ 1.800,00/un. Total de R$ 3.600,00 (CAPEX) sujeito à aprovação de Gestor de TI.",
          }),
        ]),
      ]),
      el("div", { class: "home-preview-artifact" }, [
        el("div", { class: "home-preview-artifact-top" }, [
          el("span", { class: "home-preview-artifact-title", text: "Resumo da política" }),
          el("span", { class: "badge badge-warn" }, [
            el("span", { class: "status-dot status-dot--warn", "aria-hidden": "true" }),
            document.createTextNode("Aguardando aprovação"),
          ]),
        ]),
        el("div", { class: "home-preview-artifact-total tabular-nums", text: "R$ 3.600,00" }),
        el("div", { class: "home-preview-artifact-rows" }, [
          el("div", { class: "home-preview-kv" }, [
            el("span", { text: "Item" }),
            el("strong", { text: 'Monitor 27" × 2' }),
          ]),
          el("div", { class: "home-preview-kv" }, [el("span", { text: "Despesa" }), el("strong", { text: "CAPEX" })]),
          el("div", { class: "home-preview-kv" }, [
            el("span", { text: "Alçada" }),
            el("strong", { text: "IT_MANAGER" }),
          ]),
          el("div", { class: "home-preview-kv" }, [
            el("span", { text: "Reserva" }),
            el("strong", { text: "Budget Hold 24h" }),
          ]),
        ]),
        el("div", { class: "home-preview-budget" }, [
          el("div", { class: "home-preview-kv" }, [
            el("span", { text: "Orçamento TI (CAPEX)" }),
            el("span", { class: "tabular-nums", text: "62%" }),
          ]),
          el("div", { class: "home-preview-bar", "aria-hidden": "true" }, [
            el("span", { class: "home-preview-bar-fill" }),
          ]),
        ]),
        el("div", { class: "home-preview-rule mono", text: "MANAGER_APPROVAL_UP_TO_5000" }),
      ]),
    ]),
  ]);

  return el("div", { class: "home-preview-wrap" }, [preview]);
}

function preferredScrollBehavior() {
  return window.matchMedia?.("(prefers-reduced-motion: reduce)").matches ? "auto" : "smooth";
}

function buildSectionLink(targetId, label) {
  return el("a", {
    href: `#${targetId}`,
    class: "home-nav-link",
    text: label,
    onclick: (e) => {
      e.preventDefault();
      const target = document.getElementById(targetId);
      if (target) {
        target.scrollIntoView({ behavior: preferredScrollBehavior(), block: "start" });
      }
    },
  });
}

export function renderHomeView(container, _notify, _openSessionDialog, options = {}) {
  const navigate =
    options.navigate ||
    ((view) => {
      location.hash = view;
    });
  const session = getCurrentSession();
  const isAuthenticated = hasActiveSession();
  const roleLabel =
    isAuthenticated && session.role && session.role !== "-" ? describeApproverRole(session.role).label : "";
  const primaryRoute = isAuthenticated ? "assistant" : "login";
  const primaryCtaText = isAuthenticated ? "Abrir produto" : "Entrar no produto";

  const header = el("header", { class: "home-header" }, [
    el("div", { class: "home-container home-header-inner" }, [
      el(
        "a",
        {
          href: "#home",
          class: "brand home-brand-link",
          onclick: (e) => {
            e.preventDefault();
            window.scrollTo({ top: 0, behavior: preferredScrollBehavior() });
          },
        },
        [createBrandMark(), el("span", { class: "brand-title", text: "Procurement Agent" })],
      ),
      el("nav", { class: "home-nav", "aria-label": "Seções da página inicial" }, [
        buildSectionLink("como-funciona", "Como funciona"),
        buildSectionLink("recursos", "Recursos"),
        buildSectionLink("governanca", "Governança"),
      ]),
      el("div", { class: "home-header-actions" }, [
        isAuthenticated
          ? el("span", {
              class: "home-session-pill",
              text: `${session.sub}${roleLabel ? ` · ${roleLabel}` : ""}`,
            })
          : null,
        el("a", {
          href: `#${primaryRoute}`,
          class: "btn btn-primary home-header-btn",
          id: "home-header-cta",
          text: isAuthenticated ? "Abrir app" : "Entrar",
          onclick: (e) => {
            e.preventDefault();
            navigate(primaryRoute);
          },
        }),
      ]),
    ]),
  ]);

  const hero = el("section", { class: "home-hero", "aria-labelledby": "home-hero-title" }, [
    el("div", { class: "home-container" }, [
      el("div", { class: "home-hero-copy" }, [
        el("div", { class: "home-eyebrow" }, [
          el("span", { class: "home-eyebrow-dot", "aria-hidden": "true" }),
          document.createTextNode("Compras corporativas · IA com governança determinística"),
        ]),
        el("h1", {
          id: "home-hero-title",
          class: "home-hero-title",
          text: "Compras de TI com IA e regras que nunca alucinam.",
        }),
        el("p", {
          class: "home-hero-subtitle",
          text: "Solicite equipamentos e licenças em linguagem natural. O backend valida orçamento CAPEX/OPEX, estoque interno, cotações InfoSec e alçadas humanas antes de qualquer aprovação.",
        }),
        el("div", { class: "home-hero-actions" }, [
          el("button", {
            type: "button",
            id: "home-primary-cta",
            class: "btn btn-primary home-cta-lg",
            text: primaryCtaText,
            onclick: () => navigate(primaryRoute),
          }),
          el("button", {
            type: "button",
            class: "btn btn-secondary home-cta-lg",
            text: "Ver como funciona",
            onclick: () => {
              const target = document.getElementById("como-funciona");
              if (target) target.scrollIntoView({ behavior: preferredScrollBehavior(), block: "start" });
            },
          }),
        ]),
        el("div", { class: "home-trust-row" }, [
          el("span", { class: "home-trust-item", text: "OAuth2 / JWT Stateless" }),
          el("span", { class: "home-trust-sep", "aria-hidden": "true", text: "·" }),
          el("span", { class: "home-trust-item", text: "Aprovação HITL & SoD" }),
          el("span", { class: "home-trust-sep", "aria-hidden": "true", text: "·" }),
          el("span", { class: "home-trust-item", text: "Auditoria imutável" }),
        ]),
      ]),
      buildProductPreview(),
    ]),
  ]);

  const metrics = el("section", { class: "home-metrics", "aria-label": "Indicadores de governança" }, [
    el("div", { class: "home-container home-metrics-grid" }, [
      ...TRUST_METRICS.map((item) =>
        el("div", { class: "home-metric-card" }, [
          el("div", { class: "home-metric-value tabular-nums", text: item.value }),
          el("div", { class: "home-metric-label", text: item.label }),
          el("div", { class: "home-metric-detail", text: item.detail }),
        ]),
      ),
    ]),
  ]);

  const workflow = el("section", { id: "como-funciona", class: "home-section", "aria-labelledby": "workflow-title" }, [
    el("div", { class: "home-container" }, [
      el("div", { class: "home-section-head" }, [
        el("span", { class: "home-section-kicker", text: "Como funciona" }),
        el("h2", { id: "workflow-title", class: "home-section-title", text: "Do pedido à auditoria em 3 etapas" }),
        el("p", {
          class: "home-section-subtitle",
          text: "Experiência fluida para quem solicita, controle financeiro rigoroso para quem aprova e rastreabilidade total para compliance.",
        }),
      ]),
      el("div", { class: "home-steps-grid" }, [
        ...WORKFLOW_STEPS.map((step) =>
          el("article", { class: "home-step-card" }, [
            el("span", { class: "home-step-number mono", text: step.number }),
            el("h3", { class: "home-step-title", text: step.title }),
            el("p", { class: "home-step-desc", text: step.description }),
          ]),
        ),
      ]),
    ]),
  ]);

  const modules = el(
    "section",
    { id: "recursos", class: "home-section home-section--alt", "aria-labelledby": "modules-title" },
    [
      el("div", { class: "home-container" }, [
        el("div", { class: "home-section-head" }, [
          el("span", { class: "home-section-kicker", text: "Recursos" }),
          el("h2", {
            id: "modules-title",
            class: "home-section-title",
            text: "Seis módulos integrados em uma única experiência",
          }),
          el("p", {
            class: "home-section-subtitle",
            text: "Da conversa assistida à trilha imutável de auditoria — acesse cada área diretamente com sua sessão JWT.",
          }),
        ]),
        el("div", { class: "home-modules-grid" }, [
          ...PRODUCT_MODULES.map((mod) => {
            const targetRoute = isAuthenticated ? mod.view : `login?next=${mod.view}`;
            return el(
              "a",
              {
                href: `#${targetRoute}`,
                class: "home-module-card",
                onclick: (e) => {
                  e.preventDefault();
                  navigate(targetRoute);
                },
              },
              [
                el("div", { class: "home-module-top" }, [
                  createModuleIcon(mod.iconPath),
                  el("span", { class: "home-module-tag", text: mod.tag }),
                ]),
                el("h3", { class: "home-module-title", text: mod.title }),
                el("p", { class: "home-module-desc", text: mod.description }),
                el("span", { class: "home-module-link", text: isAuthenticated ? "Abrir módulo →" : "Acessar →" }),
              ],
            );
          }),
        ]),
      ]),
    ],
  );

  const governance = el("section", { id: "governanca", class: "home-section", "aria-labelledby": "governance-title" }, [
    el("div", { class: "home-container home-gov-grid" }, [
      el("div", { class: "home-gov-copy" }, [
        el("span", { class: "home-section-kicker", text: "Arquitetura de segurança" }),
        el("h2", {
          id: "governance-title",
          class: "home-section-title",
          text: "IA no diálogo. Regras de ferro no backend.",
        }),
        el("p", {
          class: "home-section-subtitle",
          text: "O modelo de linguagem interpreta a intenção, mas jamais define preços, identidade, alçada ou status transacional.",
        }),
        el("ul", { class: "home-guardrail-list" }, [
          ...GUARDRAIL_ITEMS.map((item) =>
            el("li", { class: "home-guardrail-item" }, [
              el("span", { class: "home-check-mark", "aria-hidden": "true", text: "✓" }),
              el("span", { text: item }),
            ]),
          ),
        ]),
      ]),
      el("div", { class: "home-doa-card" }, [
        el("div", { class: "home-doa-header" }, [
          el("h3", { text: "Matriz de Alçadas (DoA)" }),
          el("span", { class: "badge badge-neutral", text: "BigDecimal · server-side" }),
        ]),
        el("div", { class: "home-doa-list" }, [
          ...DOA_ROWS.map((row) =>
            el("div", { class: "home-doa-row" }, [
              el("div", {}, [
                el("div", { class: "home-doa-range tabular-nums", text: row.range }),
                el("span", { class: "code-hint", text: row.rule }),
              ]),
              el("span", { class: `badge badge-${row.tone}` }, [
                el("span", { class: `status-dot status-dot--${row.tone}`, "aria-hidden": "true" }),
                document.createTextNode(row.approver),
              ]),
            ]),
          ),
        ]),
      ]),
    ]),
  ]);

  const closingCta = el("section", { class: "home-cta-band", "aria-labelledby": "home-cta-title" }, [
    el("div", { class: "home-container" }, [
      el("div", { class: "home-cta-card" }, [
        el("div", { class: "home-cta-copy" }, [
          el("h2", { id: "home-cta-title", text: "Pronto para operar compras com governança?" }),
          el("p", {
            text: "Conecte seu token Bearer JWT na tela de login para acessar o Assistente IA, pedidos, aprovações e auditoria.",
          }),
        ]),
        el("div", { class: "home-cta-actions" }, [
          el("button", {
            type: "button",
            class: "btn home-cta-inverted home-cta-lg",
            text: isAuthenticated ? "Ir para o Assistente IA" : "Entrar com JWT",
            onclick: () => navigate(primaryRoute),
          }),
          !isAuthenticated
            ? el("a", {
                href: "#orders",
                class: "btn home-cta-ghost home-cta-lg",
                text: "Explorar shell",
                onclick: (e) => {
                  e.preventDefault();
                  navigate("orders");
                },
              })
            : null,
        ]),
      ]),
    ]),
  ]);

  const footer = el("footer", { class: "home-footer" }, [
    el("div", { class: "home-container home-footer-inner" }, [
      el("div", { class: "brand" }, [
        createBrandMark(),
        el("span", { class: "brand-title", text: "Procurement Agent" }),
      ]),
      el("p", {
        class: "home-footer-note",
        text: "Front-end HTML5/CSS/ES Modules · Spring Boot OAuth2 Resource Server · CSP estrita sem dependências externas.",
      }),
      el("a", {
        href: isAuthenticated ? "#assistant" : "#login",
        class: "home-nav-link",
        text: isAuthenticated ? "Gerenciar sessão" : "Entrar",
        onclick: (e) => {
          e.preventDefault();
          navigate(isAuthenticated ? "assistant" : "login");
        },
      }),
    ]),
  ]);

  const page = el("div", { class: "home-page" }, [
    header,
    el("main", { id: "home-main" }, [hero, metrics, workflow, modules, governance, closingCta]),
    footer,
  ]);

  container.replaceChildren(page);
  if (options.initialSection) {
    const section = document.getElementById(options.initialSection);
    if (section) {
      section.scrollIntoView({ behavior: preferredScrollBehavior(), block: "start" });
    }
  }
}
