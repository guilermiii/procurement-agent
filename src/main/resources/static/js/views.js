import { api, newIdempotencyKey } from "./api.js";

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
  const s = String(status || "-");
  let cls = "badge";
  if (s.includes("APPROVED")) cls += " badge-ok";
  else if (s.includes("PENDING")) cls += " badge-warn";
  else if (s.includes("REJECTED") || s.includes("DENIED")) cls += " badge-danger";
  return el("span", { class: cls, text: s });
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

export async function renderOrdersView(root, notify) {
  root.replaceChildren();
  const resultBox = el("div", { class: "card hidden" });

  // Direct order form
  const directForm = el("form", {}, [
    el("div", { class: "field" }, [
      el("label", { text: "Solicitante" }),
      el("input", { name: "requester", required: true, placeholder: "ex: ana.silva" }),
    ]),
    el("div", { class: "field" }, [
      el("label", { text: "Departamento" }),
      el("input", { name: "department", required: true, placeholder: "ex: TI" }),
    ]),
    el("div", { class: "field" }, [
      el("label", { text: "Item" }),
      el("input", { name: "itemName", required: true, placeholder: "ex: Notebook Dell" }),
    ]),
    el("div", { class: "grid-2" }, [
      el("div", { class: "field" }, [
        el("label", { text: "Quantidade" }),
        el("input", { name: "quantity", type: "number", min: 1, max: 10000, value: 1, required: true }),
      ]),
      el("div", { class: "field" }, [
        el("label", { text: "ID Fornecedor (opcional)" }),
        el("input", { name: "supplierId", type: "number", min: 1 }),
      ]),
    ]),
    el("div", { class: "field" }, [
      el("label", { text: "Prazo máx. entrega (dias, opcional)" }),
      el("input", { name: "maxDeliveryDays", type: "number", min: 1 }),
    ]),
    el("button", { type: "submit", class: "btn btn-primary", text: "Criar pedido direto" }),
  ]);

  let directKey = newIdempotencyKey();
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
      notify(`Pedido #${order.id} processado (${order.status}).`, "ok");
      resultBox.classList.remove("hidden");
      resultBox.replaceChildren(
        el("h2", { text: `Resultado do pedido #${order.id}` }),
        el("p", {}, [
          "Status: ",
          statusBadge(order.status),
          ` · Total: ${formatMoney(order.totalAmount)} · Regra: ${order.ruleTriggered || "-"}`,
        ]),
      );
      directForm.reset();
      directKey = newIdempotencyKey();
      await loadOrdersTable();
    } catch (err) {
      notify(err.message, "error");
    } finally {
      btn.disabled = false;
    }
  });

  // Agent order form
  const agentForm = el("form", {}, [
    el("div", { class: "field" }, [
      el("label", { text: "Solicitante" }),
      el("input", { name: "requester", required: true, placeholder: "ex: ana.silva" }),
    ]),
    el("div", { class: "field" }, [
      el("label", { text: "Pedido em linguagem natural" }),
      el("textarea", {
        name: "message",
        required: true,
        placeholder: "Ex: Preciso comprar 2 monitores 27 polegadas para o time de engenharia.",
      }),
    ]),
    el("button", { type: "submit", class: "btn btn-primary", text: "Enviar ao agente IA" }),
  ]);

  let agentKey = newIdempotencyKey();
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
      notify(`Agente respondeu: ${resp.status}.`, "ok");
      resultBox.classList.remove("hidden");
      resultBox.replaceChildren(
        el("h2", { text: `Resposta do agente (Pedido #${resp.purchaseOrderId ?? "-"})` }),
        el("p", {}, [
          "Status: ",
          statusBadge(resp.status),
          ` · Total: ${formatMoney(resp.totalAmount)} · Tokens: ${resp.promptTokens + resp.completionTokens}`,
        ]),
        el("p", { class: "muted", text: resp.justification || "" }),
      );
      agentForm.reset();
      agentKey = newIdempotencyKey();
      await loadOrdersTable();
    } catch (err) {
      notify(err.message, "error");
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
      el("p", { class: "muted", text: "Carregando..." }),
    );
    try {
      const orders = await api.listOrders();
      const rows = orders.length
        ? orders.map((o) =>
            el("tr", {}, [
              el("td", { class: "mono", text: `#${o.id}` }),
              el("td", { text: o.itemName || "-" }),
              el("td", { text: `${o.quantity ?? "-"}` }),
              el("td", { text: formatMoney(o.totalAmount) }),
              el("td", { text: o.department || "-" }),
              el("td", {}, [statusBadge(o.status)]),
              el("td", { class: "muted", text: o.ruleTriggered || "-" }),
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
      listContainer.replaceChildren(
        el("h2", { text: "Pedidos" }),
        el("p", { class: "muted", text: `Erro ao carregar: ${err.message}` }),
      );
    }
  }

  root.append(formsGrid, resultBox, listContainer);
  await loadOrdersTable();
}

export async function renderApprovalsView(root, notify) {
  root.replaceChildren();
  const card = el("div", { class: "card" });
  root.append(card);

  async function decide(orderId, approved) {
    const reason = prompt(approved ? "Justificativa (opcional):" : "Motivo da rejeição:");
    if (reason === null) return;
    try {
      const updated = await api.decideApproval(orderId, { approved, reason: reason.trim() });
      notify(`Pedido #${orderId} atualizado para ${updated.status}.`, "ok");
      await load();
    } catch (err) {
      notify(err.message, "error");
    }
  }

  async function load() {
    card.replaceChildren(
      el("h2", { text: "Aprovações pendentes" }),
      el("p", { class: "muted", text: "Carregando..." }),
    );
    try {
      const orders = await api.listOrders();
      const pending = orders.filter((o) => String(o.status || "").includes("PENDING"));
      const rows = pending.length
        ? pending.map((o) =>
            el("tr", {}, [
              el("td", { class: "mono", text: `#${o.id}` }),
              el("td", { text: o.itemName || "-" }),
              el("td", { text: o.requester || "-" }),
              el("td", { text: formatMoney(o.totalAmount) }),
              el("td", { text: o.requiredApproverRole || "-" }),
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
      card.replaceChildren(
        el("h2", { text: "Aprovações pendentes" }),
        el("p", { class: "muted", text: `Erro: ${err.message}` }),
      );
    }
  }

  await load();
}

export async function renderResourcesView(root) {
  root.replaceChildren();
  const budgetsCard = el("div", { class: "card" }, [
    el("h2", { text: "Orçamento" }),
    el("p", { class: "muted", text: "Carregando..." }),
  ]);
  const inventoryCard = el("div", { class: "card" }, [
    el("h2", { text: "Estoque interno" }),
    el("p", { class: "muted", text: "Carregando..." }),
  ]);
  root.append(budgetsCard, inventoryCard);

  const [budgetsRes, invRes] = await Promise.allSettled([api.listBudgets(), api.listInventory()]);

  if (budgetsRes.status === "fulfilled") {
    const items = budgetsRes.value;
    const rows = items.length
      ? items.map((b) =>
          el("tr", {}, [
            el("td", { text: b.department }),
            el("td", { text: b.expenseType }),
            el("td", { text: formatMoney(b.totalBudget) }),
            el("td", { text: formatMoney(b.reservedBudget) }),
            el("td", { text: formatMoney(b.spentBudget) }),
            el("td", { text: formatMoney(b.availableBudget) }),
          ]),
        )
      : [emptyRow(6, "Nenhum orçamento cadastrado.")];
    budgetsCard.replaceChildren(
      el("h2", { text: `Orçamento (${items.length})` }),
      buildTable(["Departamento", "Tipo", "Total", "Reservado", "Gasto", "Disponível"], rows),
    );
  } else {
    budgetsCard.replaceChildren(
      el("h2", { text: "Orçamento" }),
      el("p", { class: "muted", text: `Erro: ${budgetsRes.reason.message}` }),
    );
  }

  if (invRes.status === "fulfilled") {
    const items = invRes.value;
    const rows = items.length
      ? items.map((i) =>
          el("tr", {}, [
            el("td", { class: "mono", text: `#${i.id}` }),
            el("td", { text: i.capabilityKey || "-" }),
            el("td", { text: i.inventoryType || "-" }),
            el("td", { text: `${i.availableQuantity ?? 0}` }),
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
      el("p", { class: "muted", text: `Erro: ${invRes.reason.message}` }),
    );
  }
}

export async function renderAuditView(root, notify) {
  root.replaceChildren();
  const filterInput = el("input", { type: "number", min: 1, placeholder: "Filtrar por ID do pedido" });
  filterInput.style.width = "210px";
  const card = el("div", { class: "card" });
  root.append(card);

  async function load(orderId = "") {
    card.replaceChildren(el("h2", { text: "Trilha de auditoria" }), el("p", { class: "muted", text: "Carregando..." }));
    try {
      const logs = orderId ? await api.listOrderAudit(orderId) : await api.listAudit();
      const rows = logs.length
        ? logs.map((l) =>
            el("tr", {}, [
              el("td", { class: "mono", text: `#${l.id}` }),
              el("td", { class: "mono", text: l.purchaseOrderId ? `#${l.purchaseOrderId}` : "-" }),
              el("td", { text: l.requester || "-" }),
              el("td", { text: l.decision || "-" }),
              el("td", { class: "muted", text: l.ruleTriggered || "-" }),
              el("td", { text: `${(l.promptTokens || 0) + (l.completionTokens || 0)}` }),
              el("td", {
                class: "mono",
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
      notify(err.message, "error");
      card.replaceChildren(
        el("h2", { text: "Trilha de auditoria" }),
        el("p", { class: "muted", text: `Erro: ${err.message}` }),
      );
    }
  }

  await load();
}
