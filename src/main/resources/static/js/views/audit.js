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

  const titleEl = el("h2", { text: "Trilha de auditoria" });
  const kpiHost = el("div", { class: "kpi-grid" });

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
        el("div", { class: "kpi-value num", "data-kpi": key, text: value }),
      ]);

    kpiHost.replaceChildren(
      card("Registros exibidos", String(logs.length), "audit-count"),
      card("Tokens totais", String(totalTokens), "audit-tokens"),
      card("Custo estimado (USD)", formatUsd(totalCost), "audit-cost"),
      card("Decisões humanas", String(humanCount), "audit-human"),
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
          return el("tr", {}, [
            el("td", { class: "mono num", text: `#${l.id}` }),
            el("td", { class: "mono num" }, [
              l.purchaseOrderId
                ? el("button", {
                    type: "button",
                    class: "link-btn mono num",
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
            el("td", { class: "num", text: formatDateTime(l.createdAt) }),
            el("td", {}, [
              el("div", { class: "actor-cell" }, [
                el("div", { class: "actions" }, [buildActorBadge(l), statusBadge(l.decision)]),
                l.requester ? el("span", { class: "code-hint", text: `Solic.: ${l.requester}` }) : null,
              ]),
            ]),
            el("td", { class: "mono num", text: l.supplierId != null ? `#${l.supplierId}` : "-" }),
            ruleCell(l.ruleTriggered),
            buildJustificationCell(l.agentJustification),
            el("td", {
              class: "num",
              title: `Prompt: ${promptTokens} · Completion: ${completionTokens}`,
              text: String(totalTokens),
            }),
            el("td", { class: "mono num", text: l.estimatedCostUsd != null ? formatUsd(l.estimatedCostUsd) : "-" }),
          ]);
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
  const card = el("div", { class: "card" }, [
    el("div", { class: "card-header" }, [titleEl]),
    el("div", { class: "toolbar" }, [filterForm]),
    bodyContainer,
  ]);
  root.append(kpiHost, card);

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
