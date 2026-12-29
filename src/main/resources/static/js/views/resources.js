import { api, getToken } from "../api.js";
import { computeBudgetSegments, decodeJwtSession, describeExpenseType, describeInventoryType } from "../domain.js";
import { buildTable, el, emptyRow, errorOrAuthBlock, formatMoney, labelWithCode, skeletonLoader } from "../ui/dom.js";

const ORDERS_DEFAULT_LIMIT = 100;
const PENDING_APPROVALS_LIMIT = 200;

export async function renderResourcesView(root, _notify, onOpenSession, options = {}) {
  const isActive = options.isActive || (() => true);
  root.replaceChildren();

  const kpiHost = el("div", { class: "kpi-grid" });
  const budgetsHost = el("div", {});
  const inventoryCard = el("div", { class: "card" });
  const header = el("div", { class: "page-header" }, [
    el("h2", { text: "Orçamento & Estoque" }),
    el("button", { type: "button", class: "btn btn-secondary", text: "Atualizar", onclick: loadAll }),
  ]);
  const rn03Note = el("div", { class: "callout callout--info" }, [
    el("strong", { text: "Regra de Estoque Interno (RN-03): " }),
    "Antes de aprovar qualquer compra externa ou debitar o orçamento, a política verifica o pool interno (",
    el("span", { class: "mono", text: "HARDWARE_STOCK" }),
    " e ",
    el("span", { class: "mono", text: "SAAS_LICENSE_POOL" }),
    "). Se houver saldo suficiente, o pedido é rejeitado com ",
    el("span", { class: "mono", text: "INTERNAL_STOCK_OR_LICENSE_AVAILABLE" }),
    " indicando a origem disponível.",
  ]);

  root.append(header, kpiHost, budgetsHost, rn03Note, inventoryCard);
  let resourcesSeq = 0;

  function renderKpiCard(label, value, sub, dataKey) {
    return el("div", { class: "kpi-card" }, [
      el("div", { class: "kpi-label", text: label }),
      el("div", { class: "kpi-value num", "data-kpi": dataKey, text: value }),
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

    return el("div", { class: "budget-card", "data-expense-type": String(budget.expenseType || "") }, [
      el("div", { class: "budget-card-header" }, [
        el("div", {}, [
          el("h3", { class: "budget-card-title", text: expenseDesc.label }),
          el("span", { class: "code-hint", text: `Depto: ${budget.department || "-"} · ${expenseDesc.code || "-"}` }),
        ]),
        el("span", { class: badgeClass, text: `${seg.healthLabel} · ${seg.usedPct}%` }),
      ]),
      el("div", { class: "seg-bar", role: "img", "aria-label": barLabel }, [
        el("div", {
          class: `seg-spent ${utilClass}`,
          style: `width: ${seg.spentPct.toFixed(2)}%`,
          title: `Gasto: ${formatMoney(seg.spent)}`,
        }),
        el("div", {
          class: "seg-reserved",
          style: `width: ${seg.reservedPct.toFixed(2)}%`,
          title: `Reservado (Hold): ${formatMoney(seg.reserved)}`,
        }),
        el("div", {
          class: "seg-available",
          style: `width: ${seg.availablePct.toFixed(2)}%`,
          title: `Disponível: ${formatMoney(seg.available)}`,
        }),
      ]),
      el("div", { class: "bar-legend" }, [
        el("span", {}, [el("span", { class: `legend-dot legend-dot--${seg.healthTone}` }), "Gasto"]),
        el("span", {}, [el("span", { class: "legend-dot legend-dot--reserved" }), "Reservado (Hold)"]),
        el("span", {}, [el("span", { class: "legend-dot legend-dot--available" }), "Disponível"]),
      ]),
      el("div", { class: "budget-metrics" }, [
        el("div", {}, [
          el("div", { class: "budget-metric-label", text: "Orçamento Total" }),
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
          el("div", { class: "budget-metric-label", text: "Reservado (Hold)" }),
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
      renderKpiCard("Orçamento Disponível", "-", "Carregando...", "available-budget"),
      renderKpiCard("Reservado / Hold", "-", "Carregando...", "reserved-budget"),
      renderKpiCard("Pedidos Pendentes", "-", "Fila humana", "pending-orders"),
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
        "Orçamento Disponível",
        totalAvailable !== null ? formatMoney(totalAvailable) : "-",
        department ? `Departamento: ${department}` : "Todos os departamentos",
        "available-budget",
      ),
      renderKpiCard(
        "Reservado / Hold",
        totalReserved !== null ? formatMoney(totalReserved) : "-",
        "Aguardando decisão humana",
        "reserved-budget",
      ),
      renderKpiCard("Pedidos Pendentes", pendingCount, "Aguardando aprovação (global)", "pending-orders"),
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
        ? items.map((i) =>
            el("tr", {}, [
              el("td", { class: "mono num", text: `#${i.id}` }),
              el("td", { text: i.capabilityKey || "-" }),
              el("td", {}, [labelWithCode(describeInventoryType(i.inventoryType))]),
              el("td", { class: "num", text: `${i.availableQuantity ?? 0}` }),
              el("td", { class: "muted", text: i.sourceReference || "-" }),
            ]),
          )
        : [emptyRow(5, "Nenhum item em estoque interno.")];
      inventoryCard.replaceChildren(
        el("div", { class: "card-header" }, [el("h2", { text: `Estoque interno (${items.length})` })]),
        buildTable(["ID", "Chave", "Tipo", "Qtd disponível", "Origem"], rows),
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
