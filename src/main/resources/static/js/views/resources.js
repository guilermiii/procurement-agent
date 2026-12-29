import { api, getToken } from "../api.js";
import { computeBudgetSegments, decodeJwtSession, describeExpenseType, describeInventoryType } from "../domain.js";
import { buildTable, el, emptyRow, errorOrAuthBlock, formatMoney, skeletonLoader } from "../ui/dom.js";

const ORDERS_DEFAULT_LIMIT = 100;
const PENDING_APPROVALS_LIMIT = 200;

export async function renderResourcesView(root, _notify, onOpenSession, options = {}) {
  const isActive = options.isActive || (() => true);
  root.replaceChildren();

  let lastTriggerEl = null;

  const policyDialog = el(
    "dialog",
    {
      id: "resources-policy-dialog",
      class: "session-dialog",
      "aria-labelledby": "resources-policy-title",
    },
    [
      el("div", { class: "session-dialog-card" }, [
        el("div", { class: "card-header" }, [
          el("h2", { id: "resources-policy-title", text: "Como funciona a checagem de estoque" }),
          el("button", {
            type: "button",
            class: "btn-icon",
            "aria-label": "Fechar explicação de estoque",
            text: "×",
            onclick: closePolicyDialog,
          }),
        ]),
        el("p", {
          class: "muted",
          text: "Antes de aprovar uma compra externa ou debitar o orçamento do departamento, a política interna verifica se já existe saldo disponível no estoque corporativo ou em pools de licenças.",
        }),
        el("div", { class: "disclosure-body policy-details" }, [
          el("p", { class: "policy-line" }, [
            el("strong", { text: "Regra técnica: " }),
            el("span", { class: "mono", text: "RN-03" }),
          ]),
          el("p", { class: "policy-line" }, [
            el("strong", { text: "Pools consultados: " }),
            el("span", { class: "mono", text: "HARDWARE_STOCK" }),
            document.createTextNode(" e "),
            el("span", { class: "mono", text: "SAAS_LICENSE_POOL" }),
          ]),
          el("p", { class: "policy-line" }, [
            el("strong", { text: "Resultado quando há saldo: " }),
            document.createTextNode("o pedido é bloqueado com "),
            el("span", { class: "mono", text: "INTERNAL_STOCK_OR_LICENSE_AVAILABLE" }),
            document.createTextNode(" indicando a origem interna disponível."),
          ]),
        ]),
        el("div", { class: "actions session-actions" }, [
          el("button", {
            type: "button",
            class: "btn btn-primary",
            text: "Entendi",
            onclick: closePolicyDialog,
          }),
        ]),
      ]),
    ],
  );

  function openPolicyDialog(triggerEl) {
    lastTriggerEl = triggerEl || document.activeElement;
    if (!policyDialog.open) {
      if (typeof policyDialog.showModal === "function") {
        policyDialog.showModal();
      } else {
        policyDialog.setAttribute("open", "");
      }
    }
  }

  function closePolicyDialog() {
    if (typeof policyDialog.close === "function" && policyDialog.open) {
      policyDialog.close();
    } else {
      policyDialog.removeAttribute("open");
      if (lastTriggerEl && typeof lastTriggerEl.focus === "function") {
        lastTriggerEl.focus();
      }
    }
  }

  policyDialog.addEventListener("close", () => {
    if (lastTriggerEl && typeof lastTriggerEl.focus === "function" && document.body.contains(lastTriggerEl)) {
      lastTriggerEl.focus();
    }
    lastTriggerEl = null;
  });

  policyDialog.addEventListener("click", (e) => {
    if (e.target === policyDialog) {
      closePolicyDialog();
    }
  });

  const kpiHost = el("div", { class: "kpi-grid" });
  const budgetsHost = el("div", {});
  const inventoryCard = el("div", { class: "card" });
  const header = el("div", { class: "page-header" }, [
    el("div", {}, [
      el("h2", { text: "Orçamento & Estoque" }),
      el("p", {
        class: "muted orders-subtitle",
        text: "Acompanhe saldo departamental CAPEX/OPEX e disponibilidade interna.",
      }),
    ]),
    el("div", { class: "actions" }, [
      el("button", {
        id: "resources-policy-btn",
        type: "button",
        class: "btn btn-secondary",
        text: "? Como funciona a checagem de estoque",
        onclick: (e) => openPolicyDialog(e.currentTarget),
      }),
      el("button", { type: "button", class: "btn btn-secondary", text: "Atualizar", onclick: loadAll }),
    ]),
  ]);

  root.append(header, kpiHost, budgetsHost, inventoryCard, policyDialog);
  let resourcesSeq = 0;

  function renderKpiCard(label, value, sub, dataKey) {
    return el("div", { class: "kpi-card" }, [
      el("div", { class: "kpi-label", text: label }),
      el("div", { class: "kpi-value tabular-nums", "data-kpi": dataKey, text: value }),
      sub ? el("div", { class: "kpi-sub", text: sub }) : null,
    ]);
  }

  function renderBudgetCard(budget) {
    const seg = computeBudgetSegments(budget);
    const expenseDesc = describeExpenseType(budget.expenseType);
    const badgeClass =
      seg.healthTone === "danger"
        ? "badge badge-danger"
        : seg.healthTone === "warn"
          ? "badge badge-warn"
          : "badge badge-ok";
    const utilClass = `util--${seg.healthTone}`;
    const barLabel = `${expenseDesc.label}: ${seg.usedPct}% utilizado (Gasto ${formatMoney(seg.spent)}, Reservado ${formatMoney(seg.reserved)}, Disponível ${formatMoney(seg.available)})`;

    const spentEl = el("div", {
      class: `seg-spent ${utilClass}`,
      title: `Gasto: ${formatMoney(seg.spent)}`,
    });
    spentEl.style.width = `${seg.spentPct.toFixed(2)}%`;

    const reservedEl = el("div", {
      class: "seg-reserved",
      title: `Reservado (Hold): ${formatMoney(seg.reserved)}`,
    });
    reservedEl.style.width = `${seg.reservedPct.toFixed(2)}%`;

    const availableEl = el("div", {
      class: "seg-available",
      title: `Disponível: ${formatMoney(seg.available)}`,
    });
    availableEl.style.width = `${seg.availablePct.toFixed(2)}%`;

    return el("div", { class: "budget-card", "data-expense-type": String(budget.expenseType || "") }, [
      el("div", { class: "budget-card-header" }, [
        el("div", {}, [
          el("h3", { class: "budget-card-title", text: expenseDesc.label }),
          el("span", { class: "code-hint", text: `Depto: ${budget.department || "-"} · ${expenseDesc.code || "-"}` }),
        ]),
        el("span", { class: badgeClass, text: `${seg.healthLabel} · ${seg.usedPct}%` }),
      ]),
      el("div", { class: "seg-bar seg-bar--thin", role: "img", "aria-label": barLabel }, [
        spentEl,
        reservedEl,
        availableEl,
      ]),
      el("div", { class: "bar-legend" }, [
        el("span", {}, [el("span", { class: `legend-dot legend-dot--${seg.healthTone}` }), "Gasto"]),
        el("span", {}, [el("span", { class: "legend-dot legend-dot--reserved" }), "Em reserva"]),
        el("span", {}, [el("span", { class: "legend-dot legend-dot--available" }), "Disponível"]),
      ]),
      el("div", { class: "budget-metrics" }, [
        el("div", {}, [
          el("div", { class: "budget-metric-label", text: "Orçamento total" }),
          el("div", { class: "budget-metric-value", text: formatMoney(budget.totalBudget) }),
        ]),
        el("div", {}, [
          el("div", { class: "budget-metric-label", text: "Disponível" }),
          el("div", { class: "budget-metric-value", text: formatMoney(budget.availableBudget) }),
        ]),
        el("div", {}, [
          el("div", { class: "budget-metric-label", text: "Gasto" }),
          el("div", { class: "budget-metric-value", text: formatMoney(budget.spentBudget) }),
        ]),
        el("div", {}, [
          el("div", { class: "budget-metric-label", text: "Em reserva" }),
          el("div", { class: "budget-metric-value", text: formatMoney(budget.reservedBudget) }),
        ]),
      ]),
    ]);
  }

  async function loadAll() {
    const seq = ++resourcesSeq;
    const session = decodeJwtSession(getToken());
    const department = session?.validFormat && session.departmentId !== "-" ? session.departmentId : undefined;

    kpiHost.replaceChildren(
      renderKpiCard("Orçamento disponível", "-", "Carregando...", "available-budget"),
      renderKpiCard("Em reserva", "-", "Carregando...", "reserved-budget"),
      renderKpiCard("Aguardando aprovação", "-", "Fila humana", "pending-orders"),
      renderKpiCard("Exceções / Rejeições", "-", "Rejeitados ou expirados", "exception-orders"),
    );
    budgetsHost.replaceChildren(el("div", { class: "card" }, [el("h2", { text: "CAPEX vs. OPEX" }), skeletonLoader()]));
    inventoryCard.replaceChildren(
      el("div", { class: "card-header" }, [el("h2", { text: "Estoque interno" })]),
      skeletonLoader(),
    );

    const [budgetsRes, invRes, ordersRes] = await Promise.allSettled([
      api.listBudgets(department),
      api.listInventory(),
      api.listOrders(),
    ]);
    if (!isActive() || seq !== resourcesSeq) return;

    let totalAvailable = null;
    let totalReserved = null;
    if (budgetsRes.status === "fulfilled") {
      const items = Array.isArray(budgetsRes.value) ? budgetsRes.value : [];
      totalAvailable = items.reduce((acc, b) => acc + (Number(b.availableBudget) || 0), 0);
      totalReserved = items.reduce((acc, b) => acc + (Number(b.reservedBudget) || 0), 0);

      const ordered = [...items].sort((a, b) => {
        const rank = (t) => (t === "CAPEX" ? 0 : t === "OPEX" ? 1 : 2);
        return rank(a.expenseType) - rank(b.expenseType);
      });

      if (ordered.length) {
        budgetsHost.replaceChildren(el("div", { class: "budget-grid" }, ordered.map(renderBudgetCard)));
      } else {
        budgetsHost.replaceChildren(
          el("div", { class: "card" }, [
            el("h2", { text: "CAPEX vs. OPEX" }),
            el("p", { class: "muted", text: "Nenhum orçamento cadastrado." }),
          ]),
        );
      }
    } else {
      budgetsHost.replaceChildren(
        el("div", { class: "card" }, [
          el("h2", { text: "Orçamento CAPEX vs. OPEX" }),
          errorOrAuthBlock(budgetsRes.reason, onOpenSession),
        ]),
      );
    }

    let pendingCount = "-";
    let exceptionCount = "-";
    if (ordersRes.status === "fulfilled") {
      const orders = Array.isArray(ordersRes.value) ? ordersRes.value : [];
      let pending = orders.filter((o) => String(o.status || "").includes("PENDING")).length;
      if (orders.length >= ORDERS_DEFAULT_LIMIT) {
        try {
          const pendingRows = await api.listOrders({
            status: "PENDING_APPROVAL",
            limit: PENDING_APPROVALS_LIMIT,
          });
          if (!isActive() || seq !== resourcesSeq) return;
          pending = (Array.isArray(pendingRows) ? pendingRows : []).filter((o) =>
            String(o.status || "").includes("PENDING"),
          ).length;
        } catch {
          // Keep count derived from loaded orders page if pending-status refresh fails.
        }
      }
      const exceptions = orders.filter((o) => {
        const st = String(o.status || "").toUpperCase();
        return st === "REJECTED" || st === "DENIED" || st === "APPROVAL_DENIED" || st === "EXPIRED";
      }).length;
      pendingCount = String(pending);
      exceptionCount = String(exceptions);
      if (typeof options.onPendingCountChange === "function") {
        options.onPendingCountChange(pending);
      }
    }

    kpiHost.replaceChildren(
      renderKpiCard(
        "Orçamento disponível",
        totalAvailable !== null ? formatMoney(totalAvailable) : "-",
        department ? `Departamento: ${department}` : "Todos os departamentos",
        "available-budget",
      ),
      renderKpiCard(
        "Em reserva",
        totalReserved !== null ? formatMoney(totalReserved) : "-",
        "Aguardando decisão humana",
        "reserved-budget",
      ),
      renderKpiCard("Aguardando aprovação", pendingCount, "Fila humana (global)", "pending-orders"),
      renderKpiCard(
        "Exceções / Rejeições",
        exceptionCount,
        "Rejeitados, negados ou expirados (global)",
        "exception-orders",
      ),
    );

    if (invRes.status === "fulfilled") {
      const items = Array.isArray(invRes.value) ? invRes.value : [];
      const rows = items.length
        ? items.map((i) => {
            const qty = Number(i.availableQuantity ?? 0);
            const hasStock = qty > 0;
            return el("tr", {}, [
              el("td", { class: "mono tabular-nums", text: `#${i.id}` }),
              el("td", { text: i.capabilityKey || "-" }),
              el("td", { text: describeInventoryType(i.inventoryType).label }),
              el("td", { class: "tabular-nums", text: `${qty}` }),
              el("td", {}, [
                el("span", { class: hasStock ? "badge badge-ok" : "badge badge-neutral" }, [
                  el("span", {
                    class: hasStock ? "status-dot status-dot--ok" : "status-dot",
                    "aria-hidden": "true",
                  }),
                  document.createTextNode(hasStock ? "Disponível" : "Esgotado"),
                ]),
              ]),
              el("td", { class: "muted", text: i.sourceReference || "-" }),
            ]);
          })
        : [emptyRow(6, "Nenhum item em estoque interno.")];
      inventoryCard.replaceChildren(
        el("div", { class: "card-header" }, [el("h2", { text: `Estoque interno (${items.length})` })]),
        buildTable(["ID", "Chave", "Tipo", "Qtd disponível", "Status", "Origem"], rows),
      );
    } else {
      inventoryCard.replaceChildren(
        el("div", { class: "card-header" }, [el("h2", { text: "Estoque interno" })]),
        errorOrAuthBlock(invRes.reason, onOpenSession),
      );
    }
  }

  await loadAll();
}
