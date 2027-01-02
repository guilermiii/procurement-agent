import { api, getCurrentSession } from "../api.js";
import {
  describeApproverRole,
  describeBudgetState,
  describeExpenseType,
  describeRuleTriggered,
  isPrivilegedSession,
} from "../domain.js";
import {
  buildActorBadge,
  buildOrderStepper,
  buildTable,
  el,
  emptyRow,
  errorOrAuthBlock,
  formatDateTime,
  formatMoney,
  formatUsd,
  notificationTypeForStatus,
  skeletonLoader,
  statusBadge,
} from "../ui/dom.js";

const ORDERS_DEFAULT_LIMIT = 100;
const PENDING_APPROVALS_LIMIT = 200;
const SEARCH_DEBOUNCE_MS = 150;

const STATUS_TABS = [
  { value: "", label: "Todos" },
  { value: "PENDING_APPROVAL", label: "Pendentes" },
  { value: "APPROVED", label: "Aprovados" },
  { value: "REJECTED", label: "Rejeitados" },
];

let activeOrdersKeyHandler = null;
let activeOrdersSearchTimer = null;

export function cleanupOrdersListeners() {
  if (activeOrdersSearchTimer) {
    clearTimeout(activeOrdersSearchTimer);
    activeOrdersSearchTimer = null;
  }
  if (activeOrdersKeyHandler) {
    document.removeEventListener("keydown", activeOrdersKeyHandler);
    activeOrdersKeyHandler = null;
  }
}

export async function renderOrdersView(root, notify, onOpenSession, options = {}) {
  const isActive = options.isActive || (() => true);
  const navigate = typeof options.navigate === "function" ? options.navigate : () => {};
  const openManualOrderModal = typeof options.openManualOrderModal === "function" ? options.openManualOrderModal : null;
  cleanupOrdersListeners();
  root.replaceChildren();

  let allOrders = [];
  let searchQuery = "";
  let statusFilter = "";
  let expenseFilter = "";
  let detailSeq = 0;
  let tableSeq = 0;
  let lastTriggerEl = null;

  const resultBox = el("div", { class: "card result-card hidden", "aria-live": "polite" });
  const drawer = el("dialog", {
    id: "order-drawer",
    class: "drawer",
    "aria-labelledby": "order-drawer-title",
  });

  function renderUnifiedResult(order) {
    if (!order) {
      resultBox.className = "card result-card hidden";
      resultBox.replaceChildren();
      return;
    }
    const ruleDesc = describeRuleTriggered(order.ruleTriggered);
    const expenseDesc = describeExpenseType(order.expenseType);
    const budgetDesc = describeBudgetState(order.budgetState);
    const roleDesc = describeApproverRole(order.requiredApproverRole);
    const tone = notificationTypeForStatus(order.status);
    const toneClass =
      tone === "error" ? "result-card--danger" : tone === "warn" ? "result-card--warn" : "result-card--ok";

    resultBox.className = `card result-card ${toneClass}`;
    resultBox.replaceChildren(
      el("div", { class: "card-header" }, [
        el("h2", { text: `Resultado do pedido #${order.id}` }),
        statusBadge(order.status),
      ]),
      el("div", { class: "result-meta-grid" }, [
        el("div", {}, [
          el("div", { class: "detail-field-label", text: "Classificação" }),
          el("div", { class: "detail-field-value", text: expenseDesc.label || "-" }),
        ]),
        el("div", {}, [
          el("div", { class: "detail-field-label", text: "Orçamento" }),
          el("div", { class: "detail-field-value", text: budgetDesc.label || "-" }),
        ]),
        el("div", {}, [
          el("div", { class: "detail-field-label", text: "Alçada" }),
          el("div", { class: "detail-field-value", text: roleDesc.label || "-" }),
        ]),
        el("div", {}, [
          el("div", { class: "detail-field-label", text: "Total" }),
          el("div", { class: "detail-field-value tabular-nums", text: formatMoney(order.totalAmount) }),
        ]),
      ]),
      order.rejectionReason ? el("p", { class: "result-reason", text: order.rejectionReason }) : null,
      ruleDesc?.code ? el("span", { class: "code-hint", text: `Regra: ${ruleDesc.label} (${ruleDesc.code})` }) : null,
      order.id != null && isPrivilegedSession(getCurrentSession())
        ? el("div", { class: "actions orders-result-actions" }, [
            el("a", {
              class: "btn btn-secondary btn-link",
              href: `#audit?orderId=${encodeURIComponent(order.id)}`,
              text: "Ver trilha de auditoria",
            }),
          ])
        : null,
    );
  }

  // Page header
  const header = el("div", { class: "page-header orders-page-header" }, [
    el("div", {}, [
      el("h2", { text: "Pedidos" }),
      el("p", {
        class: "muted orders-subtitle",
        text: "Acompanhe solicitações, orçamentos e decisões de aprovação.",
      }),
    ]),
    el("div", { class: "actions" }, [
      el("button", {
        id: "orders-manual-btn",
        type: "button",
        class: "btn btn-secondary",
        text: "Formulário manual",
        onclick: () => {
          if (openManualOrderModal) {
            openManualOrderModal({
              onCreated: async (order) => {
                renderUnifiedResult(order);
                await loadOrdersTable({ isPostSubmitReload: true });
              },
            });
          }
        },
      }),
      el("button", {
        id: "orders-new-assistant-btn",
        type: "button",
        class: "btn btn-primary",
        text: "+ Nova solicitação",
        onclick: () => navigate("assistant"),
      }),
    ]),
  ]);

  // Lateral Order Detail Drawer (native modal <dialog>)
  function isDrawerOpen() {
    return Boolean(drawer.open || drawer.hasAttribute("open"));
  }

  function restoreTriggerFocus() {
    const trigger = lastTriggerEl;
    lastTriggerEl = null;
    if (trigger && typeof trigger.focus === "function" && document.body.contains(trigger)) {
      trigger.focus();
    }
  }

  function closeDrawer() {
    detailSeq += 1;
    if (typeof drawer.close === "function" && drawer.open) {
      drawer.close();
    } else {
      drawer.removeAttribute("open");
      restoreTriggerFocus();
    }
  }

  drawer.addEventListener("close", () => {
    detailSeq += 1;
    restoreTriggerFocus();
  });

  drawer.addEventListener("click", (e) => {
    if (e.target === drawer) {
      closeDrawer();
    }
  });

  function makeDrawerCloseBtn() {
    return el("button", {
      type: "button",
      class: "btn-icon",
      "aria-label": "Fechar detalhe do pedido",
      text: "×",
      onclick: closeDrawer,
    });
  }

  async function openOrderDrawer(orderId, triggerEl = null) {
    const seq = ++detailSeq;
    lastTriggerEl = triggerEl || document.activeElement;
    const loadingCloseBtn = makeDrawerCloseBtn();
    drawer.replaceChildren(
      el("div", { class: "drawer-header" }, [
        el("h2", { id: "order-drawer-title", text: `Detalhe do pedido #${orderId}` }),
        loadingCloseBtn,
      ]),
      el("div", { class: "drawer-body" }, [skeletonLoader()]),
    );
    if (!isDrawerOpen()) {
      if (typeof drawer.showModal === "function") {
        drawer.showModal();
      } else {
        drawer.setAttribute("open", "");
      }
    }
    loadingCloseBtn.focus();

    const privileged = isPrivilegedSession(getCurrentSession());
    const [orderRes, auditRes] = await Promise.allSettled([
      api.getOrder(orderId),
      privileged ? api.listOrderAudit(orderId) : Promise.resolve([]),
    ]);
    if (!isActive() || seq !== detailSeq) return;

    if (orderRes.status !== "fulfilled") {
      const errCloseBtn = makeDrawerCloseBtn();
      drawer.replaceChildren(
        el("div", { class: "drawer-header" }, [
          el("h2", { id: "order-drawer-title", text: `Detalhe do pedido #${orderId}` }),
          errCloseBtn,
        ]),
        el("div", { class: "drawer-body" }, [errorOrAuthBlock(orderRes.reason, onOpenSession)]),
      );
      errCloseBtn.focus();
      return;
    }

    const order = orderRes.value;
    const ruleDesc = describeRuleTriggered(order.ruleTriggered);
    const expenseDesc = describeExpenseType(order.expenseType);
    const budgetDesc = describeBudgetState(order.budgetState);
    const reqRoleDesc = describeApproverRole(order.requiredApproverRole);
    const appRoleDesc = describeApproverRole(order.approvedRole);

    const gridItems = [
      ["Solicitante", order.requester || "-"],
      ["Departamento", order.department || "-"],
      ["Time beneficiário", order.beneficiaryTeam || "-"],
      ["Item", order.itemName || "-"],
      ["Quantidade", `${order.quantity ?? "-"}`],
      ["Preço unit.", formatMoney(order.unitPrice)],
      ["Total", formatMoney(order.totalAmount)],
      ["Classificação", expenseDesc.code ? expenseDesc.label : "-"],
      ["Orçamento", budgetDesc.code ? budgetDesc.label : "-"],
      ["Fornecedor", order.supplierId != null ? `#${order.supplierId}` : "-"],
      ["Alçada", reqRoleDesc.code ? `${reqRoleDesc.label}` : "-"],
      ["Decidido por", order.approvedBy || "-"],
      ["Papel decisor", appRoleDesc.code ? `${appRoleDesc.label}` : "-"],
      ["Hold expira em", formatDateTime(order.holdExpiresAt)],
      ["Criado em", formatDateTime(order.createdAt)],
    ];

    let totalTokensSummary = 0;
    let totalCostSummary = 0;
    let auditSectionBody;
    if (auditRes.status === "fulfilled") {
      const logs = Array.isArray(auditRes.value) ? auditRes.value : [];
      if (!logs.length) {
        auditSectionBody = el("p", { class: "muted", text: "Nenhum registro de auditoria para este pedido." });
      } else {
        auditSectionBody = el(
          "div",
          { class: "drawer-audit-list" },
          logs.map((log) => {
            const logRule = describeRuleTriggered(log.ruleTriggered);
            const totalTokens = (log.promptTokens || 0) + (log.completionTokens || 0);
            totalTokensSummary += totalTokens;
            totalCostSummary += Number(log.estimatedCostUsd || 0);
            return el("div", { class: "drawer-audit-item" }, [
              el("div", { class: "drawer-audit-top" }, [
                el("div", { class: "actions" }, [buildActorBadge(log), statusBadge(log.decision)]),
                el("span", { class: "muted tabular-nums", text: formatDateTime(log.createdAt) }),
              ]),
              el("div", {}, [
                el("strong", { text: logRule.label }),
                logRule.code ? el("span", { class: "code-hint", text: logRule.code }) : null,
              ]),
              log.agentJustification
                ? el("details", { class: "justification-details" }, [
                    el("summary", { text: "Ver justificativa" }),
                    el("div", { class: "justification-body", text: String(log.agentJustification) }),
                  ])
                : null,
              el("div", {
                class: "muted tabular-nums",
                text: `Tokens: ${totalTokens} · Custo: ${log.estimatedCostUsd != null ? formatUsd(log.estimatedCostUsd) : "-"}`,
              }),
            ]);
          }),
        );
      }
    } else {
      auditSectionBody = el("p", {
        class: "muted",
        text: `Não foi possível carregar o histórico de auditoria: ${auditRes.reason?.message || "erro"}`,
      });
    }

    const techDetails = el("details", { id: "order-tech-details", class: "disclosure drawer-section" }, [
      el("summary", { text: privileged ? "Detalhes técnicos e auditoria" : "Detalhes do pedido" }),
      el("div", { class: "disclosure-body" }, [
        el("div", { class: "detail-grid" }, [
          el("div", {}, [
            el("div", { class: "detail-field-label", text: "Regra acionada" }),
            el("div", {
              class: "detail-field-value mono",
              text: ruleDesc.code ? `${ruleDesc.label} (${ruleDesc.code})` : "-",
            }),
          ]),
          privileged
            ? el("div", {}, [
                el("div", { class: "detail-field-label", text: "Códigos técnicos" }),
                el("div", {
                  class: "detail-field-value mono",
                  text: [expenseDesc.code, budgetDesc.code].filter(Boolean).join(" · ") || "-",
                }),
              ])
            : null,
          privileged
            ? el("div", {}, [
                el("div", { class: "detail-field-label", text: "Tokens" }),
                el("div", { class: "detail-field-value tabular-nums", text: String(totalTokensSummary) }),
              ])
            : null,
          privileged
            ? el("div", {}, [
                el("div", { class: "detail-field-label", text: "Custo estimado (USD)" }),
                el("div", { class: "detail-field-value tabular-nums", text: formatUsd(totalCostSummary) }),
              ])
            : null,
          el("div", {}, [
            el("div", { class: "detail-field-label", text: "Atualizado em" }),
            el("div", { class: "detail-field-value tabular-nums", text: formatDateTime(order.updatedAt) }),
          ]),
        ]),
        privileged
          ? el("div", { class: "drawer-section" }, [
              el("div", { class: "card-header" }, [
                el("h3", { text: "Histórico de auditoria" }),
                el("a", {
                  class: "btn btn-secondary btn-link",
                  href: `#audit?orderId=${encodeURIComponent(order.id)}`,
                  text: "Ver trilha de auditoria",
                }),
              ]),
              auditSectionBody,
            ])
          : null,
      ]),
    ]);

    const loadedCloseBtn = makeDrawerCloseBtn();
    drawer.replaceChildren(
      el("div", { class: "drawer-header" }, [
        el("div", { class: "drawer-title-row" }, [
          el("h2", { id: "order-drawer-title", text: `Detalhe do pedido #${order.id}` }),
          statusBadge(order.status),
        ]),
        loadedCloseBtn,
      ]),
      el("div", { class: "drawer-body" }, [
        buildOrderStepper(order.status, order.approvedBy),
        order.rejectionReason
          ? el("div", { class: "callout callout--danger", text: `Motivo / Observação: ${order.rejectionReason}` })
          : null,
        el(
          "div",
          { class: "detail-grid" },
          gridItems.map(([label, value]) =>
            el("div", {}, [
              el("div", { class: "detail-field-label", text: label }),
              el("div", { class: "detail-field-value tabular-nums", text: value }),
            ]),
          ),
        ),
        techDetails,
      ]),
    );
    loadedCloseBtn.focus();
  }

  activeOrdersKeyHandler = (event) => {
    if (!document.body.contains(drawer)) {
      cleanupOrdersListeners();
      return;
    }
    const sessionDialog = document.getElementById("session-dialog");
    const manualDialog = document.getElementById("manual-order-dialog");
    if (sessionDialog?.open || manualDialog?.open) return;
    if (event.key === "Escape" && isDrawerOpen()) {
      event.preventDefault();
      closeDrawer();
    }
  };
  document.addEventListener("keydown", activeOrdersKeyHandler);

  // Filter Toolbar (single line)
  const listTitleEl = el("h3", { class: "orders-count-title", text: "Pedidos" });
  const searchInput = el("input", {
    id: "orders-search",
    type: "search",
    class: "toolbar-search",
    placeholder: "Buscar por item, solicitante ou #ID...",
    "aria-label": "Buscar pedidos",
  });

  const statusTabButtons = STATUS_TABS.map((tab) =>
    el("button", {
      type: "button",
      class: tab.value === "" ? "pill-tab is-active" : "pill-tab",
      "data-status": tab.value,
      "aria-pressed": tab.value === "" ? "true" : "false",
      text: tab.label,
      onclick: () => {
        statusFilter = tab.value;
        syncStatusTabs();
        renderOrdersTable();
      },
    }),
  );
  const statusTabsHost = el(
    "div",
    { id: "orders-status-tabs", class: "pill-tabs", role: "group", "aria-label": "Filtrar por status" },
    statusTabButtons,
  );

  function syncStatusTabs() {
    for (const btn of statusTabButtons) {
      const active = btn.dataset.status === statusFilter;
      btn.classList.toggle("is-active", active);
      btn.setAttribute("aria-pressed", String(active));
    }
  }

  const expenseSelect = el(
    "select",
    { id: "orders-expense-filter", class: "toolbar-select", "aria-label": "Filtrar por classificação" },
    [
      el("option", { value: "", text: "Todas classificações" }),
      el("option", { value: "OPEX", text: "Custeio (OPEX)" }),
      el("option", { value: "CAPEX", text: "Investimento (CAPEX)" }),
    ],
  );

  const clearFiltersBtn = el("button", {
    type: "button",
    class: "btn btn-secondary",
    text: "Limpar filtros",
    onclick: () => {
      if (activeOrdersSearchTimer) {
        clearTimeout(activeOrdersSearchTimer);
        activeOrdersSearchTimer = null;
      }
      searchQuery = "";
      statusFilter = "";
      expenseFilter = "";
      searchInput.value = "";
      expenseSelect.value = "";
      syncStatusTabs();
      renderOrdersTable();
    },
  });

  searchInput.addEventListener("input", () => {
    if (activeOrdersSearchTimer) {
      clearTimeout(activeOrdersSearchTimer);
    }
    activeOrdersSearchTimer = setTimeout(() => {
      activeOrdersSearchTimer = null;
      if (!isActive() || !document.body.contains(searchInput)) return;
      searchQuery = searchInput.value.trim().toLowerCase();
      renderOrdersTable();
    }, SEARCH_DEBOUNCE_MS);
  });

  expenseSelect.addEventListener("change", () => {
    expenseFilter = expenseSelect.value;
    renderOrdersTable();
  });

  const tableHost = el("div", {});
  const listContainer = el("div", { class: "card" }, [
    el("div", { class: "card-header" }, [
      listTitleEl,
      el("button", {
        type: "button",
        class: "btn btn-secondary",
        text: "Atualizar",
        onclick: () => loadOrdersTable(),
      }),
    ]),
    el("div", { class: "toolbar orders-toolbar" }, [searchInput, statusTabsHost, expenseSelect, clearFiltersBtn]),
    tableHost,
  ]);

  function getFilteredOrders() {
    return allOrders.filter((o) => {
      if (statusFilter && String(o.status || "").toUpperCase() !== statusFilter) return false;
      if (expenseFilter && String(o.expenseType || "").toUpperCase() !== expenseFilter) return false;
      if (searchQuery) {
        const hay = [o.id, o.itemName, o.requester, o.department, o.beneficiaryTeam, o.ruleTriggered, o.approvedBy]
          .filter((v) => v !== null && v !== undefined)
          .join(" ")
          .toLowerCase();
        if (!hay.includes(searchQuery)) return false;
      }
      return true;
    });
  }

  function renderOrdersTable() {
    const filtered = getFilteredOrders();
    const isFiltered = Boolean(searchQuery || statusFilter || expenseFilter);
    listTitleEl.textContent = isFiltered
      ? `Pedidos (${filtered.length} de ${allOrders.length})`
      : `Pedidos (${allOrders.length})`;

    const rows = filtered.length
      ? filtered.map((o) => {
          const budgetDesc = o.budgetState ? describeBudgetState(o.budgetState) : null;
          const row = el(
            "tr",
            {
              class: "row-clickable",
              tabindex: "0",
              onclick: (e) => {
                if (e.target.closest("a")) return;
                openOrderDrawer(o.id, row);
              },
              onkeydown: (e) => {
                if (e.key === "Enter" || e.key === " ") {
                  e.preventDefault();
                  openOrderDrawer(o.id, row);
                }
              },
            },
            [
              // 1. Pedido (item + #ID · Qtd)
              el("td", {}, [
                el("div", { class: "orders-cell-main", text: o.itemName || "-" }),
                el("div", {
                  class: "orders-cell-sub mono tabular-nums",
                  text: `#${o.id} · Qtd ${o.quantity ?? "-"}`,
                }),
              ]),
              // 2. Solicitante (nome + beneficiaryTeam opcional)
              el("td", {}, [
                el("div", { class: "orders-cell-main", text: o.requester || "-" }),
                o.beneficiaryTeam ? el("div", { class: "orders-cell-sub", text: String(o.beneficiaryTeam) }) : null,
              ]),
              // 3. Total (tabular-nums, right-aligned)
              el("td", { class: "col-num tabular-nums orders-cell-total", text: formatMoney(o.totalAmount) }),
              // 4. Orçamento (CAPEX/OPEX + estado resumido)
              el("td", {}, [
                el("div", { class: "orders-budget-cell" }, [
                  o.expenseType
                    ? el("span", {
                        class: "badge",
                        title: describeExpenseType(o.expenseType).label,
                        text: String(o.expenseType),
                      })
                    : null,
                  budgetDesc
                    ? el("span", { class: "orders-cell-sub", text: budgetDesc.label })
                    : el("span", { class: "muted", text: "-" }),
                ]),
              ]),
              // 5. Status (pill com ponto colorido)
              el("td", {}, [statusBadge(o.status)]),
              // 6. Data
              el("td", { class: "tabular-nums orders-cell-date", text: formatDateTime(o.createdAt) }),
            ],
          );
          return row;
        })
      : [emptyRow(6, "Nenhum pedido encontrado.")];

    const table = buildTable(["Pedido", "Solicitante", "Total", "Orçamento", "Status", "Data"], rows);
    const totalTh = table.querySelector("thead th:nth-child(3)");
    if (totalTh) {
      totalTh.className = "col-num";
    }
    tableHost.replaceChildren(table);
  }

  async function loadOrdersTable({ isPostSubmitReload = false } = {}) {
    const seq = ++tableSeq;
    tableHost.replaceChildren(skeletonLoader());
    try {
      const orders = await api.listOrders();
      if (!isActive() || seq !== tableSeq) return;
      allOrders = Array.isArray(orders) ? orders : [];
      if (typeof options.onPendingCountChange === "function") {
        let pendingCount = allOrders.filter((o) => String(o.status || "").includes("PENDING")).length;
        if (allOrders.length >= ORDERS_DEFAULT_LIMIT) {
          try {
            const pendingRows = await api.listOrders({
              status: "PENDING_APPROVAL",
              limit: PENDING_APPROVALS_LIMIT,
            });
            if (!isActive() || seq !== tableSeq) return;
            pendingCount = (Array.isArray(pendingRows) ? pendingRows : []).filter((o) =>
              String(o.status || "").includes("PENDING"),
            ).length;
          } catch {
            // Keep count derived from loaded orders page if pending-status refresh fails.
          }
        }
        options.onPendingCountChange(pendingCount);
      }
      renderOrdersTable();
    } catch (err) {
      if (!isActive() || seq !== tableSeq) return;
      if (typeof options.onPendingCountChange === "function") {
        options.onPendingCountChange(0);
      }
      if (isPostSubmitReload) {
        notify(`Pedido processado, mas falhou ao atualizar a lista: ${err.message}`, "warn");
      }
      tableHost.replaceChildren(errorOrAuthBlock(err, onOpenSession));
    }
  }

  root.append(header, resultBox, listContainer, drawer);
  await loadOrdersTable();
}
