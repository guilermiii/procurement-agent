import { api, getCurrentSession, hasActiveSession, newIdempotencyKey } from "../api.js";
import { describeOrderStatus, describeRuleTriggered, describeSupplierStatus, isPrivilegedSession } from "../domain.js";
import { el, formatMoney, notificationTypeForStatus, sessionIdentityNote } from "./dom.js";

function isRecoverableError(err) {
  const status = Number(err?.status ?? 0);
  return status === 0 || status === 408 || status >= 500 || err?.code === "TIMEOUT";
}

function formatSupplierOptionLabel(s) {
  const statusDesc = describeSupplierStatus(s.status);
  const infosecLabel = s.infosecValid ? "InfoSec OK" : s.infosecCertified ? "InfoSec vencido" : "Sem InfoSec";
  const dpaLabel = s.dpaSigned ? "DPA OK" : "Sem DPA";
  return `${s.name} — ${statusDesc.label} · ${infosecLabel} · ${dpaLabel}`;
}

export function createManualOrderModal({ notify, navigate }) {
  let catalogItems = [];
  let suppliers = [];
  let lookupsLoadedForToken = null;
  let lookupSeq = 0;
  let pendingOrderKey = newIdempotencyKey();
  let currentOnCreated = null;
  let lastTriggerEl = null;

  const dialog = el("dialog", {
    id: "manual-order-dialog",
    class: "session-dialog manual-order-dialog",
    "aria-labelledby": "manual-order-dialog-title",
  });

  const identityNoteHost = el("div", {});
  const requesterInput = el("input", {
    id: "direct-requester",
    type: "text",
    readonly: "",
    placeholder: "Derivado da sessão JWT",
  });
  const departmentInput = el("input", {
    id: "direct-department",
    type: "text",
    readonly: "",
    placeholder: "Derivado da sessão JWT",
  });

  const itemInput = el("input", {
    id: "direct-item",
    name: "itemName",
    list: "direct-item-list",
    autocomplete: "off",
    "aria-describedby": "direct-item-hint",
    required: true,
    placeholder: "ex: Notebook Dell",
  });
  const itemList = el("datalist", { id: "direct-item-list" });
  const itemHint = el("div", { id: "direct-item-hint", class: "lookup-hint hidden", "aria-live": "polite" });

  const qtyInput = el("input", {
    id: "direct-quantity",
    name: "quantity",
    type: "number",
    min: 1,
    max: 10000,
    value: 1,
    required: true,
  });

  const supplierSelect = el(
    "select",
    {
      id: "direct-supplier",
      name: "supplierId",
      "aria-describedby": "direct-supplier-hint",
    },
    [el("option", { value: "", text: "Seleção automática (melhor cotação)" })],
  );
  const supplierHint = el("div", { id: "direct-supplier-hint", class: "lookup-hint hidden", "aria-live": "polite" });

  const slaInput = el("input", {
    id: "direct-sla",
    name: "maxDeliveryDays",
    type: "number",
    min: 1,
  });

  const advancedSummary = el("summary", { text: "Opções avançadas (Fornecedor e Prazo SLA)" });
  const advancedDetails = el("details", { id: "manual-order-advanced", class: "disclosure" }, [
    advancedSummary,
    el("div", { class: "disclosure-body grid-2" }, [
      el("div", { class: "field" }, [
        el("label", { for: "direct-supplier", text: "Fornecedor (opcional)" }),
        supplierSelect,
        supplierHint,
      ]),
      el("div", { class: "field" }, [
        el("label", { for: "direct-sla", text: "Prazo máx. entrega (dias, opcional)" }),
        slaInput,
      ]),
    ]),
  ]);

  const feedbackHost = el("div", { id: "manual-order-feedback", class: "hidden", role: "alert" });
  const submitBtn = el("button", { type: "submit", class: "btn btn-primary", text: "Criar pedido estruturado" });
  const cancelBtn = el("button", {
    type: "button",
    class: "btn btn-secondary",
    text: "Cancelar",
    onclick: () => close(),
  });
  const closeIconBtn = el("button", {
    type: "button",
    class: "btn-icon",
    "aria-label": "Fechar formulário manual",
    text: "×",
    onclick: () => close(),
  });

  const form = el("form", { id: "order-form", class: "session-dialog-card manual-order-card" }, [
    el("div", { class: "card-header" }, [
      el("h2", { id: "manual-order-dialog-title", text: "Formulário manual de pedido" }),
      closeIconBtn,
    ]),
    identityNoteHost,
    el("div", { class: "grid-2" }, [
      el("div", { class: "field" }, [
        el("label", { for: "direct-requester", text: "Solicitante (JWT)" }),
        requesterInput,
      ]),
      el("div", { class: "field" }, [
        el("label", { for: "direct-department", text: "Departamento (JWT)" }),
        departmentInput,
      ]),
    ]),
    el("div", { class: "grid-2" }, [
      el("div", { class: "field" }, [el("label", { for: "direct-item", text: "Item" }), itemInput, itemList]),
      el("div", { class: "field" }, [el("label", { for: "direct-quantity", text: "Quantidade" }), qtyInput]),
    ]),
    itemHint,
    advancedDetails,
    feedbackHost,
    el("div", { class: "actions session-actions" }, [cancelBtn, submitBtn]),
  ]);

  dialog.append(form);
  if (!document.getElementById("manual-order-dialog")) {
    document.body.append(dialog);
  }

  function showInlineError(message, ruleTriggered) {
    feedbackHost.replaceChildren();
    const parts = [el("span", { text: message })];
    if (ruleTriggered) {
      const desc = describeRuleTriggered(ruleTriggered);
      parts.push(el("span", { class: "code-hint", text: `Regra: ${desc.label} (${desc.code})` }));
    }
    feedbackHost.append(el("div", { class: "callout callout--danger" }, parts));
    feedbackHost.classList.remove("hidden");
  }

  function clearInlineError() {
    feedbackHost.replaceChildren();
    feedbackHost.classList.add("hidden");
  }

  function updateItemLookupHint() {
    const needle = itemInput.value.trim().toLowerCase();
    const match = needle
      ? catalogItems.find(
          (c) =>
            String(c.itemName || "")
              .trim()
              .toLowerCase() === needle,
        )
      : null;
    if (!match) {
      itemHint.className = "lookup-hint hidden";
      itemHint.replaceChildren();
      return;
    }

    const badges = [];
    if (match.expenseType) {
      badges.push(el("span", { class: "badge", text: String(match.expenseType) }));
    }
    if (match.availableInternalQuantity !== null && match.availableInternalQuantity !== undefined) {
      if (match.availableInternalQuantity > 0) {
        badges.push(
          el("span", {
            class: "badge badge-warn",
            text: `Estoque interno: ${match.availableInternalQuantity}`,
          }),
        );
      } else {
        badges.push(el("span", { class: "badge", text: "Sem estoque interno" }));
      }
    }
    if (match.referenceUnitPrice !== null && match.referenceUnitPrice !== undefined) {
      badges.push(
        el("span", {
          class: "badge badge-ok tabular-nums",
          text: `Ref.: ${formatMoney(match.referenceUnitPrice)}`,
        }),
      );
    }
    if (!match.sanctioned) {
      badges.push(el("span", { class: "badge badge-danger", text: "Não homologado (Shadow IT)" }));
    }

    const noteText =
      match.referenceUnitPrice !== null && match.referenceUnitPrice !== undefined
        ? "Valor apenas informativo — preço final, elegibilidade e alçada são recalculados no servidor."
        : "Preço, disponibilidade e alçada são validados automaticamente no servidor.";

    itemHint.className = match.sanctioned ? "lookup-hint" : "lookup-hint lookup-hint--danger";
    itemHint.replaceChildren(
      el("div", { class: "lookup-hint-badges" }, badges),
      el("span", { class: "muted", text: noteText }),
    );
  }

  function updateSupplierLookupHint() {
    const selectedId = supplierSelect.value;
    const match = selectedId ? suppliers.find((s) => String(s.id) === selectedId) : null;
    if (!match) {
      supplierHint.className = "lookup-hint hidden";
      supplierHint.replaceChildren();
      return;
    }

    const statusDesc = describeSupplierStatus(match.status);
    const statusCls = statusDesc.tone === "ok" ? "badge badge-ok" : "badge badge-danger";
    const infosecCls = match.infosecValid ? "badge badge-ok" : "badge badge-warn";
    const infosecText = match.infosecValid
      ? "InfoSec válido"
      : match.infosecCertified
        ? "InfoSec vencido"
        : "Sem InfoSec";
    const dpaCls = match.dpaSigned ? "badge badge-ok" : "badge badge-warn";
    const dpaText = match.dpaSigned ? "DPA assinado" : "Sem DPA";

    supplierHint.className = match.status === "BLOCKED" ? "lookup-hint lookup-hint--danger" : "lookup-hint";
    supplierHint.replaceChildren(
      el("div", { class: "lookup-hint-badges" }, [
        el("span", { class: statusCls, text: statusDesc.label }),
        el("span", { class: infosecCls, text: infosecText }),
        el("span", { class: dpaCls, text: dpaText }),
      ]),
    );
  }

  function renderLookupOptions() {
    itemList.replaceChildren(
      ...catalogItems.map((item) => {
        const parts = [];
        if (item.expenseType) parts.push(item.expenseType);
        if (
          item.availableInternalQuantity !== null &&
          item.availableInternalQuantity !== undefined &&
          item.availableInternalQuantity > 0
        ) {
          parts.push(`Estoque: ${item.availableInternalQuantity}`);
        }
        if (item.referenceUnitPrice !== null && item.referenceUnitPrice !== undefined) {
          parts.push(`Ref. ${formatMoney(item.referenceUnitPrice)}`);
        }
        if (!item.sanctioned) parts.push("Não homologado");
        const optionLabel = parts.length ? `${item.itemName} — ${parts.join(" · ")}` : item.itemName;
        return el("option", { value: item.itemName, label: optionLabel });
      }),
    );

    const prevSupplier = supplierSelect.value;
    supplierSelect.replaceChildren(
      el("option", { value: "", text: "Seleção automática (melhor cotação)" }),
      ...suppliers.map((s) =>
        el("option", {
          value: String(s.id),
          text: formatSupplierOptionLabel(s),
        }),
      ),
    );
    if (prevSupplier && suppliers.some((s) => String(s.id) === prevSupplier)) {
      supplierSelect.value = prevSupplier;
    }
    updateItemLookupHint();
    updateSupplierLookupHint();
  }

  async function ensureLookups() {
    const sessionKey = getCurrentSession()?.sub || null;
    if (!hasActiveSession() || !sessionKey) {
      catalogItems = [];
      suppliers = [];
      lookupsLoadedForToken = null;
      renderLookupOptions();
      return;
    }
    const privileged = isPrivilegedSession(getCurrentSession());
    const cacheKey = `${sessionKey}:${privileged ? "priv" : "op"}`;
    advancedSummary.textContent = privileged
      ? "Opções avançadas (Fornecedor e Prazo SLA)"
      : "Opções avançadas (Prazo SLA)";
    supplierSelect.closest?.(".field")?.classList.toggle("hidden", !privileged);
    supplierHint.classList.toggle("hidden", !privileged || !supplierSelect.value);
    if (lookupsLoadedForToken === cacheKey && (catalogItems.length > 0 || suppliers.length > 0)) {
      renderLookupOptions();
      return;
    }
    const seq = ++lookupSeq;
    const requests = [api.listCatalog()];
    if (privileged) {
      requests.push(api.listSuppliers());
    }
    const results = await Promise.allSettled(requests);
    const catalogRes = results[0];
    const suppliersRes = privileged ? results[1] : { status: "fulfilled", value: [] };
    if (seq !== lookupSeq) return;
    catalogItems = catalogRes.status === "fulfilled" && Array.isArray(catalogRes.value) ? catalogRes.value : [];
    suppliers = suppliersRes.status === "fulfilled" && Array.isArray(suppliersRes.value) ? suppliersRes.value : [];
    if (catalogRes.status === "fulfilled" || (privileged && suppliersRes.status === "fulfilled")) {
      lookupsLoadedForToken = cacheKey;
    }
    const lookupErrors = [];
    if (catalogRes.status === "rejected" && catalogRes.reason?.status !== 401) {
      lookupErrors.push(`catálogo (${catalogRes.reason?.message || "erro"})`);
    }
    if (privileged && suppliersRes.status === "rejected" && suppliersRes.reason?.status !== 401) {
      lookupErrors.push(`fornecedores (${suppliersRes.reason?.message || "erro"})`);
    }
    if (lookupErrors.length) {
      notify(`Não foi possível carregar dados auxiliares: ${lookupErrors.join(", ")}.`, "warn");
    }
    supplierSelect.closest?.(".field")?.classList.toggle("hidden", !privileged);
    supplierHint.classList.toggle("hidden", !privileged || !supplierSelect.value);
    renderLookupOptions();
  }

  function applySessionIdentity() {
    const session = getCurrentSession();
    identityNoteHost.replaceChildren(sessionIdentityNote(session));
    requesterInput.value = session?.validFormat && session.sub !== "-" ? session.sub : "";
    departmentInput.value = session?.validFormat && session.departmentId !== "-" ? session.departmentId : "";
    return session;
  }

  function applyPrefill(prefill) {
    if (!prefill) {
      itemInput.value = "";
      qtyInput.value = "1";
      supplierSelect.value = "";
      slaInput.value = "";
      advancedDetails.open = false;
      updateItemLookupHint();
      updateSupplierLookupHint();
      return;
    }
    itemInput.value = prefill.itemName != null ? String(prefill.itemName) : "";
    qtyInput.value = prefill.quantity != null ? String(prefill.quantity) : "1";
    const hasAdvanced = prefill.supplierId != null || prefill.maxDeliveryDays != null;
    if (hasAdvanced) {
      advancedDetails.open = true;
    }
    supplierSelect.value = prefill.supplierId != null ? String(prefill.supplierId) : "";
    slaInput.value = prefill.maxDeliveryDays != null ? String(prefill.maxDeliveryDays) : "";
    updateItemLookupHint();
    updateSupplierLookupHint();
  }

  function restoreTriggerFocus() {
    const trigger = lastTriggerEl;
    lastTriggerEl = null;
    if (trigger && typeof trigger.focus === "function" && document.body.contains(trigger)) {
      trigger.focus();
    }
  }

  function close() {
    if (typeof dialog.close === "function" && dialog.open) {
      dialog.close();
    } else {
      dialog.removeAttribute("open");
      restoreTriggerFocus();
    }
  }

  dialog.addEventListener("close", () => {
    restoreTriggerFocus();
  });

  dialog.addEventListener("click", (e) => {
    if (e.target === dialog) {
      close();
    }
  });

  itemInput.addEventListener("input", updateItemLookupHint);
  supplierSelect.addEventListener("change", updateSupplierLookupHint);

  form.addEventListener("input", () => {
    pendingOrderKey = newIdempotencyKey();
    clearInlineError();
  });
  form.addEventListener("change", () => {
    pendingOrderKey = newIdempotencyKey();
  });

  form.addEventListener("submit", async (e) => {
    e.preventDefault();
    const formEl = e.currentTarget;
    const session = getCurrentSession();
    const derivedRequester = session?.validFormat && session.sub !== "-" ? session.sub : null;
    const derivedDepartment = session?.validFormat && session.departmentId !== "-" ? session.departmentId : null;
    const originalText = submitBtn.textContent;
    submitBtn.disabled = true;
    submitBtn.textContent = "Enviando...";
    clearInlineError();

    const fd = new FormData(formEl);
    const body = {
      requester: derivedRequester,
      department: derivedDepartment,
      itemName: String(fd.get("itemName") || "").trim(),
      quantity: Number(fd.get("quantity")),
      supplierId: fd.get("supplierId") ? Number(fd.get("supplierId")) : null,
      maxDeliveryDays: fd.get("maxDeliveryDays") ? Number(fd.get("maxDeliveryDays")) : null,
    };

    try {
      const order = await api.createOrder(body, pendingOrderKey);
      // Terminal success: rotate Idempotency-Key for next logical intention.
      pendingOrderKey = newIdempotencyKey();

      const statusDesc = describeOrderStatus(order.status);
      const bannerType = notificationTypeForStatus(order.status);
      const message =
        order.status === "REJECTED" && order.rejectionReason
          ? `Pedido #${order.id} rejeitado: ${order.rejectionReason}`
          : `Pedido #${order.id} processado (${statusDesc.label}).`;
      notify(message, bannerType, {
        ruleTriggered: order.status === "REJECTED" ? order.ruleTriggered : undefined,
      });

      if (order.status === "REJECTED") {
        showInlineError(order.rejectionReason || `Pedido #${order.id} rejeitado.`, order.ruleTriggered);
        if (typeof currentOnCreated === "function") {
          await currentOnCreated(order, { keepOpen: true });
        }
        return;
      }

      const onCreated = currentOnCreated;
      applyPrefill(null);
      close();
      if (typeof onCreated === "function") {
        await onCreated(order);
      } else if (typeof navigate === "function") {
        navigate("orders");
      }
    } catch (err) {
      const recoverable = isRecoverableError(err);
      if (!recoverable) {
        // Terminal 4xx response: rotate key for next logical submission, keep fields intact.
        pendingOrderKey = newIdempotencyKey();
      }
      showInlineError(err?.message || "Erro ao criar pedido.", err?.ruleTriggered);
      notify(err?.message || "Erro ao criar pedido.", "error", { ruleTriggered: err?.ruleTriggered });
    } finally {
      submitBtn.disabled = false;
      submitBtn.textContent = originalText;
    }
  });

  async function open({ prefill = null, onCreated = null } = {}) {
    lastTriggerEl = document.activeElement;
    currentOnCreated = typeof onCreated === "function" ? onCreated : null;
    pendingOrderKey = newIdempotencyKey();
    clearInlineError();
    applySessionIdentity();
    applyPrefill(prefill);

    if (!dialog.open) {
      if (typeof dialog.showModal === "function") {
        dialog.showModal();
      } else {
        dialog.setAttribute("open", "");
      }
    }
    itemInput.focus();

    await ensureLookups();
    if (prefill?.supplierId != null && suppliers.some((s) => String(s.id) === String(prefill.supplierId))) {
      supplierSelect.value = String(prefill.supplierId);
      updateSupplierLookupHint();
    }
  }

  return { open, close };
}
