import { api } from "../api.js";
import { describeAuditActor, describeRuleTriggered } from "../domain.js";
import {
  buildActorBadge,
  buildJustificationCell,
  buildTable,
  el,
  emptyRow,
  errorOrAuthBlock,
  formatDateTime,
  formatInt,
  formatUsd,
  ruleCell,
  skeletonLoader,
  statusBadge,
} from "../ui/dom.js";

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
  let lastTriggerEl = null;

  const titleEl = el("h2", { text: "Trilha de auditoria" });
  const kpiHost = el("div", { class: "kpi-grid" });

  const auditDrawer = el("dialog", {
    id: "audit-drawer",
    class: "drawer",
    "aria-labelledby": "audit-drawer-title",
  });

  function isDrawerOpen() {
    return Boolean(auditDrawer.open || auditDrawer.hasAttribute("open"));
  }

  function closeAuditDrawer() {
    if (typeof auditDrawer.close === "function" && auditDrawer.open) {
      auditDrawer.close();
    } else {
      auditDrawer.removeAttribute("open");
      if (lastTriggerEl && typeof lastTriggerEl.focus === "function" && document.body.contains(lastTriggerEl)) {
        lastTriggerEl.focus();
      }
      lastTriggerEl = null;
    }
  }

  auditDrawer.addEventListener("close", () => {
    if (lastTriggerEl && typeof lastTriggerEl.focus === "function" && document.body.contains(lastTriggerEl)) {
      lastTriggerEl.focus();
    }
    lastTriggerEl = null;
  });

  auditDrawer.addEventListener("click", (e) => {
    if (e.target === auditDrawer) {
      closeAuditDrawer();
    }
  });

  function openAuditDrawer(log, triggerEl) {
    lastTriggerEl = triggerEl || document.activeElement;
    const ruleDesc = describeRuleTriggered(log.ruleTriggered);
    const promptTokens = Number(log.promptTokens) || 0;
    const completionTokens = Number(log.completionTokens) || 0;
    const totalTokens = promptTokens + completionTokens;
    const closeBtn = el("button", {
      type: "button",
      class: "btn-icon",
      "aria-label": "Fechar detalhe de auditoria",
      text: "×",
      onclick: closeAuditDrawer,
    });

    const metaGrid = [
      ["ID do registro", `#${log.id}`],
      ["Pedido", log.purchaseOrderId != null ? `#${log.purchaseOrderId}` : "-"],
      ["Data/Hora", formatDateTime(log.createdAt)],
      ["Solicitante", log.requester || "-"],
      ["Fornecedor ID", log.supplierId != null ? `#${log.supplierId}` : "-"],
      ["Regra acionada", ruleDesc.code ? `${ruleDesc.label} (${ruleDesc.code})` : "-"],
      ["Prompt tokens", formatInt(promptTokens)],
      ["Completion tokens", formatInt(completionTokens)],
      ["Tokens totais", formatInt(totalTokens)],
      ["Custo estimado (USD)", log.estimatedCostUsd != null ? formatUsd(log.estimatedCostUsd) : "-"],
    ];

    auditDrawer.replaceChildren(
      el("div", { class: "drawer-header" }, [
        el("div", { class: "drawer-title-row" }, [
          el("h2", { id: "audit-drawer-title", text: `Auditoria #${log.id}` }),
          buildActorBadge(log),
          statusBadge(log.decision),
        ]),
        closeBtn,
      ]),
      el("div", { class: "drawer-body" }, [
        el("div", { class: "drawer-section" }, [
          el("h3", { text: "Justificativa" }),
          el("div", {
            class: "justification-body",
            text: String(log.agentJustification || "Nenhuma justificativa registrada."),
          }),
        ]),
        el("div", { class: "drawer-section" }, [
          el("h3", { text: "Metadados técnicos" }),
          el(
            "div",
            { class: "detail-grid" },
            metaGrid.map(([label, value]) =>
              el("div", {}, [
                el("div", { class: "detail-field-label", text: label }),
                el("div", { class: "detail-field-value tabular-nums", text: value }),
              ]),
            ),
          ),
        ]),
      ]),
    );

    if (!isDrawerOpen()) {
      if (typeof auditDrawer.showModal === "function") {
        auditDrawer.showModal();
      } else {
        auditDrawer.setAttribute("open", "");
      }
    }
    closeBtn.focus();
  }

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
        el("div", { class: "kpi-value tabular-nums", "data-kpi": key, text: value }),
      ]);

    kpiHost.replaceChildren(
      card("Registros exibidos", formatInt(logs.length), "audit-count"),
      card("Tokens totais", formatInt(totalTokens), "audit-tokens"),
      card("Custo estimado (USD)", formatUsd(totalCost), "audit-cost"),
      card("Decisões humanas", formatInt(humanCount), "audit-human"),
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
          const row = el(
            "tr",
            {
              class: "row-clickable ledger-row",
              tabindex: "0",
              onclick: (e) => {
                if (e.target.closest("button, a, details, summary")) return;
                openAuditDrawer(l, row);
              },
              onkeydown: (e) => {
                if (e.key === "Enter" || e.key === " ") {
                  e.preventDefault();
                  openAuditDrawer(l, row);
                }
              },
            },
            [
              el("td", { class: "mono tabular-nums", text: `#${l.id}` }),
              el("td", { class: "mono tabular-nums" }, [
                l.purchaseOrderId
                  ? el("button", {
                      type: "button",
                      class: "link-btn mono tabular-nums",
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
              el("td", { class: "tabular-nums", text: formatDateTime(l.createdAt) }),
              el("td", {}, [
                el("div", { class: "actor-cell" }, [
                  el("div", { class: "actions" }, [buildActorBadge(l), statusBadge(l.decision)]),
                  l.requester ? el("span", { class: "code-hint", text: `Solic.: ${l.requester}` }) : null,
                ]),
              ]),
              el("td", { class: "mono tabular-nums", text: l.supplierId != null ? `#${l.supplierId}` : "-" }),
              ruleCell(l.ruleTriggered),
              buildJustificationCell(l.agentJustification),
              el("td", {
                class: "tabular-nums",
                title: `Prompt: ${formatInt(promptTokens)} · Completion: ${formatInt(completionTokens)}`,
                text: formatInt(totalTokens),
              }),
              el("td", {
                class: "mono tabular-nums",
                text: l.estimatedCostUsd != null ? formatUsd(l.estimatedCostUsd) : "-",
              }),
            ],
          );
          return row;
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
  const header = el("div", { class: "page-header" }, [
    el("div", {}, [
      titleEl,
      el("p", {
        class: "muted orders-subtitle",
        text: "Clique em uma linha para inspecionar justificativa completa e metadados técnicos.",
      }),
    ]),
  ]);
  const card = el("div", { class: "card ledger-card" }, [el("div", { class: "toolbar" }, [filterForm]), bodyContainer]);
  root.append(header, kpiHost, card, auditDrawer);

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
