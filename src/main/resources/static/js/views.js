import { api, newIdempotencyKey } from "./api.js";
import {
  describeApproverRole,
  describeExpenseType,
  describeInventoryType,
  describeOrderStatus,
  describeRuleTriggered,
} from "./domain.js";

function el(tag, attrs = {}, children = []) {
  const node = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (k === "class") node.className = v;
    else if (k === "text") node.textContent = String(v ?? "");
    else if (k.startsWith("on") && typeof v === "function") node.addEventListener(k.slice(2), v);
    else if (v !== undefined && v !== null) node.setAttribute(k, String(v));
  }
  for (const child of children) {
    if (child !== null && child !== undefined) {
      node.append(child instanceof Node ? child : document.createTextNode(String(child)));
    }
  }
  return node;
}

function formatMoney(val) {
  if (val === null || val === undefined || Number.isNaN(Number(val))) return "-";
  return Number(val).toLocaleString("pt-BR", { style: "currency", currency: "BRL" });
}

function statusBadge(status) {
  const desc = describeOrderStatus(status);
  let cls = "badge";
  if (desc.tone === "ok") cls += " badge-ok";
  else if (desc.tone === "warn") cls += " badge-warn";
  else if (desc.tone === "danger") cls += " badge-danger";
  return el("span", { class: cls, title: desc.code || undefined, text: desc.label });
}

function ruleCell(code) {
  if (!code) return el("td", { class: "muted", text: "-" });
  const desc = describeRuleTriggered(code);
  return el("td", { title: desc.code }, [
    el("span", { text: desc.label }),
    el("span", { class: "code-hint", text: desc.code }),
  ]);
}

function labelWithCode(desc) {
  if (!desc.code) return el("span", { class: "muted", text: "-" });
  return el("span", { title: desc.code }, [
    el("span", { text: desc.label }),
    el("span", { class: "code-hint", text: desc.code }),
  ]);
}

function skeletonLoader() {
  return el("div", { class: "skeleton-list", "aria-busy": "true" }, [
    el("div", { class: "skeleton" }),
    el("div", { class: "skeleton skeleton--short" }),
    el("div", { class: "skeleton" }),
  ]);
}

function unauthorizedEmptyState(err, onOpenSession) {
  const nodes = [
    el("h3", { text: "Sessão necessária (401)" }),
    el("p", {
      text: err?.message || "Conecte um token Bearer JWT válido para visualizar e operar estes dados.",
    }),
  ];
  if (typeof onOpenSession === "function") {
    nodes.push(
      el("button", { type: "button", class: "btn btn-primary", text: "Conectar sessão", onclick: onOpenSession }),
    );
  }
  return el("div", { class: "empty-state" }, nodes);
}

function errorOrAuthBlock(err, onOpenSession) {
  if (err?.status === 401) {
    return unauthorizedEmptyState(err, onOpenSession);
  }
  return el("p", { class: "muted", text: `Erro ao carregar: ${err.message}` });
}

function buildTable(headers, rows) {
  const thead = el("thead", {}, [
    el(
      "tr",
      {},
      headers.map((h) => el("th", { text: h })),
    ),
  ]);
  const tbody = el("tbody", {}, rows);
  return el("div", { class: "table-wrap" }, [el("table", {}, [thead, tbody])]);
}

function emptyRow(colspan, text) {
  return el("tr", {}, [el("td", { colspan, class: "muted", text })]);
}

export async function renderOrdersView(root, notify, onOpenSession) {
  root.replaceChildren();
  const resultBox = el("div", { class: "card hidden" });

  // Direct order form
  const directForm = el("form", {}, [
    el("div", { class: "field" }, [
      el("label", { for: "direct-requester", text: "Solicitante" }),
      el("input", { id: "direct-requester", name: "requester", required: true, placeholder: "ex: ana.silva" }),
    ]),
    el("div", { class: "field" }, [
      el("label", { for: "direct-department", text: "Departamento" }),
      el("input", { id: "direct-department", name: "department", required: true, placeholder: "ex: TI" }),
    ]),
    el("div", { class: "field" }, [
      el("label", { for: "direct-item", text: "Item" }),
      el("input", { id: "direct-item", name: "itemName", required: true, placeholder: "ex: Notebook Dell" }),
    ]),
    el("div", { class: "grid-2" }, [
      el("div", { class: "field" }, [
        el("label", { for: "direct-quantity", text: "Quantidade" }),
        el("input", {
          id: "direct-quantity",
          name: "quantity",
          type: "number",
          min: 1,
          max: 10000,
          value: 1,
          required: true,
        }),
      ]),
      el("div", { class: "field" }, [
        el("label", { for: "direct-supplier", text: "ID Fornecedor (opcional)" }),
        el("input", { id: "direct-supplier", name: "supplierId", type: "number", min: 1 }),
      ]),
    ]),
    el("div", { class: "field" }, [
      el("label", { for: "direct-sla", text: "Prazo máx. entrega (dias, opcional)" }),
      el("input", { id: "direct-sla", name: "maxDeliveryDays", type: "number", min: 1 }),
    ]),
    el("button", { type: "submit", class: "btn btn-primary", text: "Criar pedido direto" }),
  ]);

  let directKey = newIdempotencyKey();
  directForm.addEventListener("input", () => {
    directKey = newIdempotencyKey();
  });
  directForm.addEventListener("submit", async (e) => {
    e.preventDefault();
    const btn = directForm.querySelector("button[type=submit]");
    btn.disabled = true;
    try {
      const fd = new FormData(directForm);
      const body = {
        requester: String(fd.get("requester") || "").trim(),
        department: String(fd.get("department") || "").trim(),
        itemName: String(fd.get("itemName") || "").trim(),
        quantity: Number(fd.get("quantity")),
        supplierId: fd.get("supplierId") ? Number(fd.get("supplierId")) : null,
        maxDeliveryDays: fd.get("maxDeliveryDays") ? Number(fd.get("maxDeliveryDays")) : null,
      };
      const order = await api.createOrder(body, directKey);
      const statusDesc = describeOrderStatus(order.status);
      const ruleDesc = describeRuleTriggered(order.ruleTriggered);
      notify(`Pedido #${order.id} processado (${statusDesc.label}).`, "ok");
      resultBox.classList.remove("hidden");
      resultBox.replaceChildren(
        el("h2", { text: `Resultado do pedido #${order.id}` }),
        el("p", {}, [
          "Status: ",
          statusBadge(order.status),
          el("span", { class: "num", text: ` · Total: ${formatMoney(order.totalAmount)}` }),
          ` · Regra: ${ruleDesc.label}`,
        ]),
        ruleDesc.code ? el("p", { class: "code-hint", text: `Código: ${ruleDesc.code}` }) : null,
      );
      directForm.reset();
      directKey = newIdempotencyKey();
      await loadOrdersTable();
    } catch (err) {
      notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
    } finally {
      btn.disabled = false;
    }
  });

  // Agent order form
  const agentForm = el("form", {}, [
    el("div", { class: "field" }, [
      el("label", { for: "agent-requester", text: "Solicitante" }),
      el("input", { id: "agent-requester", name: "requester", required: true, placeholder: "ex: ana.silva" }),
    ]),
    el("div", { class: "field" }, [
      el("label", { for: "agent-message", text: "Pedido em linguagem natural" }),
      el("textarea", {
        id: "agent-message",
        name: "message",
        required: true,
        placeholder: "Ex: Preciso comprar 2 monitores 27 polegadas para o time de engenharia.",
      }),
    ]),
    el("button", { type: "submit", class: "btn btn-primary", text: "Enviar ao agente IA" }),
  ]);

  let agentKey = newIdempotencyKey();
  agentForm.addEventListener("input", () => {
    agentKey = newIdempotencyKey();
  });
  agentForm.addEventListener("submit", async (e) => {
    e.preventDefault();
    const btn = agentForm.querySelector("button[type=submit]");
    btn.disabled = true;
    try {
      const fd = new FormData(agentForm);
      const resp = await api.createAgentOrder(
        {
          requester: String(fd.get("requester") || "").trim(),
          message: String(fd.get("message") || "").trim(),
        },
        agentKey,
      );
      const statusDesc = describeOrderStatus(resp.status);
      const ruleDesc = describeRuleTriggered(resp.ruleTriggered);
      notify(`Agente respondeu: ${statusDesc.label}.`, "ok");
      resultBox.classList.remove("hidden");
      resultBox.replaceChildren(
        el("h2", { text: `Resposta do agente (Pedido #${resp.purchaseOrderId ?? "-"})` }),
        el("p", {}, [
          "Status: ",
          statusBadge(resp.status),
          el("span", {
            class: "num",
            text: ` · Total: ${formatMoney(resp.totalAmount)} · Tokens: ${(resp.promptTokens || 0) + (resp.completionTokens || 0)}`,
          }),
        ]),
        ruleDesc.code ? el("p", { class: "code-hint", text: `Regra: ${ruleDesc.label} (${ruleDesc.code})` }) : null,
        el("p", { class: "muted", text: resp.justification || "" }),
      );
      agentForm.reset();
      agentKey = newIdempotencyKey();
      await loadOrdersTable();
    } catch (err) {
      notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
    } finally {
      btn.disabled = false;
    }
  });

  const formsGrid = el("div", { class: "grid-2" }, [
    el("div", { class: "card" }, [el("h2", { text: "Novo pedido (formulário direto)" }), directForm]),
    el("div", { class: "card" }, [el("h2", { text: "Novo pedido (agente IA)" }), agentForm]),
  ]);

  const listContainer = el("div", { class: "card" });

  async function loadOrdersTable() {
    listContainer.replaceChildren(
      el("div", { class: "card-header" }, [
        el("h2", { text: "Pedidos" }),
        el("button", { class: "btn btn-secondary", text: "Atualizar", onclick: loadOrdersTable }),
      ]),
      skeletonLoader(),
    );
    try {
      const orders = await api.listOrders();
      const rows = orders.length
        ? orders.map((o) =>
            el("tr", {}, [
              el("td", { class: "mono num", text: `#${o.id}` }),
              el("td", { text: o.itemName || "-" }),
              el("td", { class: "num", text: `${o.quantity ?? "-"}` }),
              el("td", { class: "num", text: formatMoney(o.totalAmount) }),
              el("td", { text: o.department || "-" }),
              el("td", {}, [statusBadge(o.status)]),
              ruleCell(o.ruleTriggered),
            ]),
          )
        : [emptyRow(7, "Nenhum pedido encontrado.")];
      listContainer.replaceChildren(
        el("div", { class: "card-header" }, [
          el("h2", { text: `Pedidos (${orders.length})` }),
          el("button", { class: "btn btn-secondary", text: "Atualizar", onclick: loadOrdersTable }),
        ]),
        buildTable(["ID", "Item", "Qtd", "Total", "Depto", "Status", "Regra"], rows),
      );
    } catch (err) {
      listContainer.replaceChildren(el("h2", { text: "Pedidos" }), errorOrAuthBlock(err, onOpenSession));
    }
  }

  root.append(formsGrid, resultBox, listContainer);
  await loadOrdersTable();
}

export async function renderApprovalsView(root, notify, onOpenSession) {
  root.replaceChildren();
  const card = el("div", { class: "card" });
  root.append(card);

  async function decide(orderId, approved) {
    const reason = prompt(approved ? "Justificativa (opcional):" : "Motivo da rejeição:");
    if (reason === null) return;
    try {
      const updated = await api.decideApproval(orderId, { approved, reason: reason.trim() });
      const statusDesc = describeOrderStatus(updated.status);
      notify(`Pedido #${orderId} atualizado para ${statusDesc.label}.`, "ok");
      await load();
    } catch (err) {
      notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
    }
  }

  async function load() {
    card.replaceChildren(el("h2", { text: "Aprovações pendentes" }), skeletonLoader());
    try {
      const orders = await api.listOrders();
      const pending = orders.filter((o) => String(o.status || "").includes("PENDING"));
      const rows = pending.length
        ? pending.map((o) =>
            el("tr", {}, [
              el("td", { class: "mono num", text: `#${o.id}` }),
              el("td", { text: o.itemName || "-" }),
              el("td", { text: o.requester || "-" }),
              el("td", { class: "num", text: formatMoney(o.totalAmount) }),
              el("td", {}, [labelWithCode(describeApproverRole(o.requiredApproverRole))]),
              el("td", {}, [statusBadge(o.status)]),
              el("td", {}, [
                el("div", { class: "actions" }, [
                  el("button", { class: "btn btn-ok", text: "Aprovar", onclick: () => decide(o.id, true) }),
                  el("button", { class: "btn btn-danger", text: "Rejeitar", onclick: () => decide(o.id, false) }),
                ]),
              ]),
            ]),
          )
        : [emptyRow(7, "Nenhum pedido aguardando aprovação humana.")];
      card.replaceChildren(
        el("div", { class: "card-header" }, [
          el("h2", { text: `Aprovações pendentes (${pending.length})` }),
          el("button", { class: "btn btn-secondary", text: "Atualizar", onclick: load }),
        ]),
        buildTable(["ID", "Item", "Solicitante", "Total", "Alçada", "Status", "Ações"], rows),
      );
    } catch (err) {
      card.replaceChildren(el("h2", { text: "Aprovações pendentes" }), errorOrAuthBlock(err, onOpenSession));
    }
  }

  await load();
}

export async function renderResourcesView(root, _notify, onOpenSession) {
  root.replaceChildren();
  const budgetsCard = el("div", { class: "card" }, [el("h2", { text: "Orçamento" }), skeletonLoader()]);
  const inventoryCard = el("div", { class: "card" }, [el("h2", { text: "Estoque interno" }), skeletonLoader()]);
  root.append(budgetsCard, inventoryCard);

  const [budgetsRes, invRes] = await Promise.allSettled([api.listBudgets(), api.listInventory()]);

  if (budgetsRes.status === "fulfilled") {
    const items = budgetsRes.value;
    const rows = items.length
      ? items.map((b) =>
          el("tr", {}, [
            el("td", { text: b.department }),
            el("td", {}, [labelWithCode(describeExpenseType(b.expenseType))]),
            el("td", { class: "num", text: formatMoney(b.totalBudget) }),
            el("td", { class: "num", text: formatMoney(b.reservedBudget) }),
            el("td", { class: "num", text: formatMoney(b.spentBudget) }),
            el("td", { class: "num", text: formatMoney(b.availableBudget) }),
          ]),
        )
      : [emptyRow(6, "Nenhum orçamento cadastrado.")];
    budgetsCard.replaceChildren(
      el("h2", { text: `Orçamento (${items.length})` }),
      buildTable(["Departamento", "Tipo", "Total", "Reservado", "Gasto", "Disponível"], rows),
    );
  } else {
    budgetsCard.replaceChildren(el("h2", { text: "Orçamento" }), errorOrAuthBlock(budgetsRes.reason, onOpenSession));
  }

  if (invRes.status === "fulfilled") {
    const items = invRes.value;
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
      el("h2", { text: `Estoque interno (${items.length})` }),
      buildTable(["ID", "Chave", "Tipo", "Qtd disponível", "Origem"], rows),
    );
  } else {
    inventoryCard.replaceChildren(
      el("h2", { text: "Estoque interno" }),
      errorOrAuthBlock(invRes.reason, onOpenSession),
    );
  }
}

export async function renderAuditView(root, notify, onOpenSession) {
  root.replaceChildren();
  const filterInput = el("input", { type: "number", min: 1, placeholder: "Filtrar por ID do pedido" });
  filterInput.style.width = "210px";
  const card = el("div", { class: "card" });
  root.append(card);

  async function load(orderId = "") {
    card.replaceChildren(el("h2", { text: "Trilha de auditoria" }), skeletonLoader());
    try {
      const logs = orderId ? await api.listOrderAudit(orderId) : await api.listAudit();
      const rows = logs.length
        ? logs.map((l) =>
            el("tr", {}, [
              el("td", { class: "mono num", text: `#${l.id}` }),
              el("td", { class: "mono num", text: l.purchaseOrderId ? `#${l.purchaseOrderId}` : "-" }),
              el("td", { text: l.requester || "-" }),
              el("td", {}, [statusBadge(l.decision)]),
              ruleCell(l.ruleTriggered),
              el("td", { class: "num", text: `${(l.promptTokens || 0) + (l.completionTokens || 0)}` }),
              el("td", {
                class: "mono num",
                text: l.estimatedCostUsd != null ? `$${Number(l.estimatedCostUsd).toFixed(5)}` : "-",
              }),
            ]),
          )
        : [emptyRow(7, "Nenhum registro de auditoria encontrado.")];
      const headerActions = el("div", { class: "actions" }, [
        filterInput,
        el("button", { class: "btn btn-secondary", text: "Filtrar", onclick: () => load(filterInput.value.trim()) }),
        el("button", {
          class: "btn btn-secondary",
          text: "Limpar",
          onclick: () => {
            filterInput.value = "";
            load("");
          },
        }),
      ]);
      card.replaceChildren(
        el("div", { class: "card-header" }, [
          el("h2", { text: `Trilha de auditoria (${logs.length})` }),
          headerActions,
        ]),
        buildTable(["ID", "Pedido", "Solicitante", "Decisão", "Regra", "Tokens", "Custo (USD)"], rows),
      );
    } catch (err) {
      if (err?.status !== 401) {
        notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
      }
      card.replaceChildren(el("h2", { text: "Trilha de auditoria" }), errorOrAuthBlock(err, onOpenSession));
    }
  }

  await load();
}
