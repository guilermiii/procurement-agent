import { api, getToken } from "../api.js";
import {
  decodeJwtSession,
  describeBillingCycle,
  describeCatalogInclusionStatus,
  describeDataClassification,
  describeItemCategory,
  describeRuleTriggered,
  describeSupplierStatus,
  isMasterDataAdminSession,
} from "../domain.js";
import { buildTable, el, emptyRow, errorOrAuthBlock, formatMoney, skeletonLoader } from "../ui/dom.js";

const SEARCH_DEBOUNCE_MS = 150;
const NON_ALNUM_RE = /[^a-z0-9]+/g;
const TRIM_UNDERSCORE_RE = /^_|_$/g;

let activeSuppliersSearchTimer = null;

export function cleanupSuppliersListeners() {
  if (activeSuppliersSearchTimer) {
    clearTimeout(activeSuppliersSearchTimer);
    activeSuppliersSearchTimer = null;
  }
}

function openNativeDialog(dialog) {
  if (!dialog.open) {
    if (typeof dialog.showModal === "function") {
      dialog.showModal();
    } else {
      dialog.setAttribute("open", "");
    }
  }
}

function closeNativeDialog(dialog) {
  if (typeof dialog.close === "function" && dialog.open) {
    dialog.close();
  } else {
    dialog.removeAttribute("open");
  }
}

export async function renderSuppliersView(root, notify, onOpenSession, options = {}) {
  const isActive = options.isActive || (() => true);
  cleanupSuppliersListeners();
  root.replaceChildren();

  const session = decodeJwtSession(getToken());
  const isAdminUx = isMasterDataAdminSession(session);

  let activeTab = "suppliers"; // "suppliers" | "catalog" | "inclusion"
  let suppliers = [];
  let catalogItems = [];
  let inclusionRequests = [];
  let inclusionQueueError = null;
  let selectedId = null;
  let selectedQuotes = [];
  let loadingQuotes = false;
  let searchQuery = "";
  let editingQuoteId = null;
  let listSeq = 0;
  let quotesSeq = 0;
  let sidebarSearchEl = null;
  let sidebarListEl = null;
  let detailHostEl = null;

  const wrapper = el("div", { id: "suppliers-view" });
  const modalHost = el("div", { id: "suppliers-modal-host" });

  function buildModalShell(id, title, formEl) {
    const dialog = el("dialog", { id, class: "session-dialog manual-order-dialog", "aria-label": title });
    const inlineFeedback = el("div", { class: "modal-inline-feedback hidden", role: "alert" });
    const clearError = () => {
      inlineFeedback.replaceChildren();
      inlineFeedback.classList.add("hidden");
    };
    const showError = (message, ruleTriggered) => {
      const parts = [el("span", { text: message || "Erro ao processar solicitação." })];
      if (ruleTriggered) {
        const desc = describeRuleTriggered(ruleTriggered);
        parts.push(el("span", { class: "code-hint", text: `Regra: ${desc.label} (${desc.code})` }));
      }
      inlineFeedback.replaceChildren(el("div", { class: "callout callout--danger" }, parts));
      inlineFeedback.classList.remove("hidden");
    };
    formEl.addEventListener("input", clearError);
    formEl.addEventListener("change", clearError);
    dialog.addEventListener("click", (e) => {
      if (e.target === dialog) closeNativeDialog(dialog);
    });
    const card = el("div", { class: "session-dialog-card manual-order-card" }, [
      el("div", { class: "card-header" }, [
        el("h2", { text: title }),
        el("button", {
          type: "button",
          class: "btn-icon",
          "aria-label": `Fechar ${title}`,
          text: "×",
          onclick: () => closeNativeDialog(dialog),
        }),
      ]),
      inlineFeedback,
      formEl,
    ]);
    dialog.append(card);
    modalHost.replaceChildren(dialog);
    openNativeDialog(dialog);
    return { dialog, showError, clearError };
  }

  function openNewSupplierModal() {
    if (!isAdminUx) return;
    const nameInput = el("input", { id: "new-supplier-name", name: "name", required: true, maxlength: 150 });
    const statusSelect = el("select", { id: "new-supplier-status", name: "status" }, [
      el("option", { value: "ACTIVE", text: "Homologado (ACTIVE)" }),
      el("option", { value: "BLOCKED", text: "Bloqueado (BLOCKED)" }),
    ]);
    const infosecCheck = el("input", {
      id: "new-supplier-infosec",
      name: "infosecCertified",
      type: "checkbox",
      checked: "",
    });
    const expiresInput = el("input", { id: "new-supplier-expires", name: "infosecExpiresAt", type: "date" });
    const dpaCheck = el("input", { id: "new-supplier-dpa", name: "dpaSigned", type: "checkbox" });
    const submitBtn = el("button", { type: "submit", class: "btn btn-primary", text: "Salvar fornecedor" });
    let modal = null;

    const form = el("form", { id: "new-supplier-form" }, [
      el("div", { class: "grid-2" }, [
        el("div", { class: "field" }, [el("label", { for: "new-supplier-name", text: "Nome" }), nameInput]),
        el("div", { class: "field" }, [el("label", { for: "new-supplier-status", text: "Status" }), statusSelect]),
      ]),
      el("div", { class: "grid-2" }, [
        el("div", { class: "field" }, [
          el("label", { for: "new-supplier-expires", text: "Validade InfoSec (opcional)" }),
          expiresInput,
        ]),
        el("div", { class: "checkbox-row" }, [
          el("label", { class: "checkbox-label" }, [infosecCheck, document.createTextNode("Certificado InfoSec")]),
          el("label", { class: "checkbox-label" }, [dpaCheck, document.createTextNode("DPA assinado")]),
        ]),
      ]),
      el("div", { class: "actions session-actions" }, [
        el("button", {
          type: "button",
          class: "btn btn-secondary",
          text: "Cancelar",
          onclick: () => closeNativeDialog(modal.dialog),
        }),
        submitBtn,
      ]),
    ]);

    form.addEventListener("submit", async (e) => {
      e.preventDefault();
      modal.clearError();
      submitBtn.disabled = true;
      try {
        const created = await api.createSupplier({
          name: nameInput.value.trim(),
          status: statusSelect.value,
          infosecCertified: infosecCheck.checked,
          infosecExpiresAt: expiresInput.value || null,
          dpaSigned: dpaCheck.checked,
        });
        if (!isActive()) return;
        closeNativeDialog(modal.dialog);
        notify(`Fornecedor "${created.name}" criado com sucesso.`, "ok");
        selectedId = created.id;
        activeTab = "suppliers";
        await loadAll({ preserveSelection: true });
      } catch (err) {
        if (isActive()) {
          modal.showError(err.message, err.ruleTriggered);
          notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
        }
      } finally {
        submitBtn.disabled = false;
      }
    });

    modal = buildModalShell("supplier-create-dialog", "Novo fornecedor", form);
    nameInput.focus();
  }

  function openNewCatalogModal() {
    if (!isAdminUx) return;
    const itemNameInput = el("input", { id: "new-catalog-name", name: "itemName", required: true, maxlength: 200 });
    const categorySelect = el(
      "select",
      { id: "new-catalog-category", name: "category" },
      ["HARDWARE", "PERIPHERAL", "SAAS", "CLOUD", "SERVICE"].map((c) =>
        el("option", { value: c, text: `${describeItemCategory(c).label} (${c})` }),
      ),
    );
    const capabilityInput = el("input", {
      id: "new-catalog-capability",
      name: "capabilityKey",
      required: true,
      maxlength: 100,
      placeholder: "ex: project-tracking",
    });
    const billingSelect = el(
      "select",
      { id: "new-catalog-billing", name: "billingCycle" },
      ["ONE_TIME", "MONTHLY", "ANNUAL"].map((b) =>
        el("option", { value: b, text: `${describeBillingCycle(b).label} (${b})` }),
      ),
    );
    const dataClassSelect = el(
      "select",
      { id: "new-catalog-data-class", name: "dataClassification" },
      ["PUBLIC", "INTERNAL", "CONFIDENTIAL", "RESTRICTED_PII"].map((d) =>
        el("option", { value: d, text: `${describeDataClassification(d).label} (${d})` }),
      ),
    );
    const sanctionedCheck = el("input", {
      id: "new-catalog-sanctioned",
      name: "sanctioned",
      type: "checkbox",
      checked: "",
    });
    const submitBtn = el("button", { type: "submit", class: "btn btn-primary", text: "Salvar item de catálogo" });
    let modal = null;

    const form = el("form", { id: "new-catalog-form" }, [
      el("div", { class: "grid-2" }, [
        el("div", { class: "field" }, [el("label", { for: "new-catalog-name", text: "Nome do item" }), itemNameInput]),
        el("div", { class: "field" }, [
          el("label", { for: "new-catalog-capability", text: "Capability key" }),
          capabilityInput,
        ]),
      ]),
      el("div", { class: "grid-2" }, [
        el("div", { class: "field" }, [
          el("label", { for: "new-catalog-category", text: "Categoria" }),
          categorySelect,
        ]),
        el("div", { class: "field" }, [
          el("label", { for: "new-catalog-billing", text: "Ciclo de cobrança" }),
          billingSelect,
        ]),
      ]),
      el("div", { class: "grid-2" }, [
        el("div", { class: "field" }, [
          el("label", { for: "new-catalog-data-class", text: "Classificação de dados" }),
          dataClassSelect,
        ]),
        el("div", { class: "checkbox-row" }, [
          el("label", { class: "checkbox-label" }, [sanctionedCheck, document.createTextNode("Item homologado")]),
        ]),
      ]),
      el("div", { class: "actions session-actions" }, [
        el("button", {
          type: "button",
          class: "btn btn-secondary",
          text: "Cancelar",
          onclick: () => closeNativeDialog(modal.dialog),
        }),
        submitBtn,
      ]),
    ]);

    form.addEventListener("submit", async (e) => {
      e.preventDefault();
      modal.clearError();
      submitBtn.disabled = true;
      try {
        const created = await api.createCatalogItem({
          itemName: itemNameInput.value.trim(),
          category: categorySelect.value,
          capabilityKey: capabilityInput.value.trim(),
          billingCycle: billingSelect.value,
          dataClassification: dataClassSelect.value,
          sanctioned: sanctionedCheck.checked,
        });
        if (!isActive()) return;
        closeNativeDialog(modal.dialog);
        notify(`Item "${created.itemName}" cadastrado no catálogo.`, "ok");
        await loadAll({ preserveSelection: true });
      } catch (err) {
        if (isActive()) {
          modal.showError(err.message, err.ruleTriggered);
          notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
        }
      } finally {
        submitBtn.disabled = false;
      }
    });

    modal = buildModalShell("catalog-create-dialog", "Novo item de catálogo", form);
    itemNameInput.focus();
  }

  function openComplianceModal(supplier) {
    if (!isAdminUx || !supplier) return;
    const editStatus = el("select", { id: "edit-supplier-status", name: "status" }, [
      el("option", { value: "ACTIVE", text: "Homologado (ACTIVE)" }),
      el("option", { value: "BLOCKED", text: "Bloqueado (BLOCKED)" }),
    ]);
    editStatus.value = supplier.status;
    const editInfosec = el("input", { id: "edit-supplier-infosec", type: "checkbox" });
    editInfosec.checked = Boolean(supplier.infosecCertified);
    const editExpires = el("input", {
      id: "edit-supplier-expires",
      type: "date",
      value: supplier.infosecExpiresAt || "",
    });
    const editDpa = el("input", { id: "edit-supplier-dpa", type: "checkbox" });
    editDpa.checked = Boolean(supplier.dpaSigned);
    const submitBtn = el("button", { type: "submit", class: "btn btn-primary", text: "Atualizar conformidade" });
    let modal = null;

    const form = el("form", { id: "supplier-compliance-form" }, [
      el("div", { class: "grid-2" }, [
        el("div", { class: "field" }, [el("label", { for: "edit-supplier-status", text: "Status" }), editStatus]),
        el("div", { class: "field" }, [
          el("label", { for: "edit-supplier-expires", text: "Validade InfoSec" }),
          editExpires,
        ]),
      ]),
      el("div", { class: "checkbox-row" }, [
        el("label", { class: "checkbox-label" }, [editInfosec, document.createTextNode("Certificado InfoSec")]),
        el("label", { class: "checkbox-label" }, [editDpa, document.createTextNode("DPA assinado")]),
      ]),
      el("div", { class: "actions session-actions" }, [
        el("button", {
          type: "button",
          class: "btn btn-secondary",
          text: "Cancelar",
          onclick: () => closeNativeDialog(modal.dialog),
        }),
        submitBtn,
      ]),
    ]);

    form.addEventListener("submit", async (e) => {
      e.preventDefault();
      modal.clearError();
      submitBtn.disabled = true;
      try {
        const updated = await api.updateSupplier(supplier.id, {
          status: editStatus.value,
          infosecCertified: editInfosec.checked,
          infosecExpiresAt: editExpires.value || null,
          clearInfosecExpiresAt: !editExpires.value,
          dpaSigned: editDpa.checked,
        });
        if (!isActive()) return;
        closeNativeDialog(modal.dialog);
        suppliers = suppliers.map((s) => (s.id === updated.id ? updated : s));
        notify(`Conformidade de "${updated.name}" atualizada.`, "ok");
        await loadQuotes(updated.id);
      } catch (err) {
        if (isActive()) {
          modal.showError(err.message, err.ruleTriggered);
          notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
        }
      } finally {
        submitBtn.disabled = false;
      }
    });

    modal = buildModalShell("supplier-compliance-dialog", `Conformidade · ${supplier.name}`, form);
    editStatus.focus();
  }

  function openNewQuoteModal(supplier) {
    if (!isAdminUx || !supplier) return;
    const linkedItemIds = new Set(selectedQuotes.map((q) => q.catalogItemId));
    const availableCatalog = catalogItems.filter((item) => !linkedItemIds.has(item.id));
    const catalogSelect = el(
      "select",
      { id: "new-quote-item", name: "catalogItemId", required: true },
      availableCatalog.length
        ? availableCatalog.map((item) =>
            el("option", {
              value: String(item.id),
              text: `${item.itemName} (${describeItemCategory(item.category).label} · ${describeBillingCycle(item.billingCycle).label})`,
            }),
          )
        : [el("option", { value: "", text: "Todos os itens já estão vinculados" })],
    );
    const priceInput = el("input", {
      id: "new-quote-price",
      name: "unitPrice",
      type: "number",
      step: "0.01",
      min: "0.01",
      required: true,
      placeholder: "ex: 250.00",
    });
    const daysInput = el("input", {
      id: "new-quote-days",
      name: "deliveryDays",
      type: "number",
      step: "1",
      min: "0",
      value: "5",
      required: true,
    });
    const submitBtn = el("button", {
      type: "submit",
      class: "btn btn-primary",
      disabled: availableCatalog.length === 0 ? "" : undefined,
      text: "Vincular cotação",
    });
    let modal = null;

    const form = el("form", { id: "new-quote-form" }, [
      el("div", { class: "field" }, [el("label", { for: "new-quote-item", text: "Item do catálogo" }), catalogSelect]),
      el("div", { class: "grid-2" }, [
        el("div", { class: "field" }, [
          el("label", { for: "new-quote-price", text: "Preço unitário (R$)" }),
          priceInput,
        ]),
        el("div", { class: "field" }, [
          el("label", { for: "new-quote-days", text: "Prazo de entrega (dias)" }),
          daysInput,
        ]),
      ]),
      el("div", { class: "actions session-actions" }, [
        el("button", {
          type: "button",
          class: "btn btn-secondary",
          text: "Cancelar",
          onclick: () => closeNativeDialog(modal.dialog),
        }),
        submitBtn,
      ]),
    ]);

    form.addEventListener("submit", async (e) => {
      e.preventDefault();
      if (!catalogSelect.value) return;
      modal.clearError();
      submitBtn.disabled = true;
      try {
        await api.createSupplierQuote(supplier.id, {
          catalogItemId: Number(catalogSelect.value),
          unitPrice: Number(priceInput.value),
          deliveryDays: Number(daysInput.value),
        });
        if (!isActive()) return;
        closeNativeDialog(modal.dialog);
        notify("Cotação vinculada com sucesso (TCV e elegibilidade calculados no servidor).", "ok");
        await loadAll({ preserveSelection: true });
      } catch (err) {
        if (isActive()) {
          modal.showError(err.message, err.ruleTriggered);
          notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
        }
      } finally {
        submitBtn.disabled = false;
      }
    });

    modal = buildModalShell("quote-create-dialog", `Nova cotação · ${supplier.name}`, form);
    priceInput.focus();
  }

  const headerActions = el("div", { class: "actions" }, [
    isAdminUx
      ? el("button", {
          type: "button",
          class: "btn btn-secondary",
          text: "+ Novo item de catálogo",
          onclick: openNewCatalogModal,
        })
      : null,
    isAdminUx
      ? el("button", {
          type: "button",
          class: "btn btn-primary",
          text: "+ Novo fornecedor",
          onclick: openNewSupplierModal,
        })
      : null,
    el("button", {
      type: "button",
      class: "btn btn-secondary",
      text: "Atualizar",
      onclick: () => loadAll({ preserveSelection: true }),
    }),
  ]);

  const pageHeader = el("div", { class: "page-header" }, [
    el("div", {}, [
      el("h2", { text: "Fornecedores & Catálogo" }),
      el("p", {
        class: "muted orders-subtitle",
        text: "Gerencie fornecedores homologados, itens de catálogo e solicitações fora do catálogo.",
      }),
    ]),
    headerActions,
  ]);

  const roleHint = !isAdminUx
    ? el("div", {
        class: "notice-bar",
        text: "Modo consulta: criação e edição de fornecedores, catálogo e cotações exigem papel Diretor de TI (IT_DIRECTOR) ou Administrador (ADMIN) validado no servidor.",
      })
    : null;

  const tabsHost = el("div", {
    id: "suppliers-tabs",
    class: "tabs suppliers-underline-tabs",
    role: "tablist",
    "aria-label": "Seções de fornecedores e catálogo",
  });

  const suppliersTabPanel = el("div", { id: "suppliers-panel-suppliers", role: "tabpanel" });
  const catalogTabPanel = el("div", { id: "suppliers-panel-catalog", role: "tabpanel", class: "hidden" });
  const inclusionQueueHost = el("div", { id: "catalog-inclusion-queue-host", role: "tabpanel", class: "hidden" });

  function switchTab(nextTab) {
    activeTab = nextTab;
    renderTabs();
    suppliersTabPanel.classList.toggle("hidden", activeTab !== "suppliers");
    catalogTabPanel.classList.toggle("hidden", activeTab !== "catalog");
    inclusionQueueHost.classList.toggle("hidden", activeTab !== "inclusion");
  }

  function renderTabs() {
    const makeTab = (id, label, extraNode = null) => {
      const selected = activeTab === id;
      return el(
        "button",
        {
          type: "button",
          class: "tab-btn",
          role: "tab",
          "data-suppliers-tab": id,
          "aria-selected": selected ? "true" : "false",
          onclick: () => switchTab(id),
        },
        [document.createTextNode(label), extraNode],
      );
    };

    const inclusionErrorDot = inclusionQueueError
      ? el("span", {
          class: "status-dot status-dot--danger tab-error-dot",
          title: "Erro ao carregar fila fora do catálogo",
          "aria-label": "erro",
        })
      : null;

    tabsHost.replaceChildren(
      makeTab("suppliers", `Fornecedores (${suppliers.length})`),
      makeTab("catalog", `Catálogo (${catalogItems.length})`),
      makeTab("inclusion", `Fora do catálogo (${inclusionRequests.length})`, inclusionErrorDot),
    );
  }

  wrapper.append(
    ...[pageHeader, roleHint, tabsHost, suppliersTabPanel, catalogTabPanel, inclusionQueueHost, modalHost].filter(
      Boolean,
    ),
  );
  root.append(wrapper);

  function filteredSuppliers() {
    if (!searchQuery) return suppliers;
    return suppliers.filter((s) =>
      String(s.name || "")
        .toLowerCase()
        .includes(searchQuery),
    );
  }

  function buildSupplierBadges(s) {
    const statusDesc = describeSupplierStatus(s.status);
    const infosecCls = s.infosecValid ? "badge badge-ok" : "badge badge-warn";
    const infosecText = s.infosecValid ? "InfoSec OK" : s.infosecCertified ? "InfoSec vencido" : "Sem InfoSec";
    const dpaCls = s.dpaSigned ? "badge badge-ok" : "badge badge-warn";
    const dpaText = s.dpaSigned ? "DPA OK" : "Sem DPA";
    return [
      el("span", { class: statusDesc.tone === "ok" ? "badge badge-ok" : "badge badge-danger", text: statusDesc.label }),
      el("span", { class: infosecCls, text: infosecText }),
      el("span", { class: dpaCls, text: dpaText }),
    ];
  }

  function buildQuotesTable() {
    if (!selectedQuotes.length) {
      return el("p", { class: "muted", text: "Nenhuma cotação vinculada a este fornecedor." });
    }

    const rows = selectedQuotes.map((q) => {
      const catDesc = describeItemCategory(q.category);
      const billingDesc = describeBillingCycle(q.billingCycle);
      const dataDesc = describeDataClassification(q.dataClassification);
      const isEditing = isAdminUx && editingQuoteId === q.id;

      let priceCell;
      let deliveryCell;
      let actionsCell;

      if (isEditing) {
        const priceInput = el("input", {
          type: "number",
          step: "0.01",
          min: "0.01",
          value: String(q.unitPrice),
          "aria-label": `Preço unitário de ${q.itemName}`,
        });
        const daysInput = el("input", {
          type: "number",
          step: "1",
          min: "0",
          value: String(q.deliveryDays),
          "aria-label": `Prazo em dias de ${q.itemName}`,
        });
        priceCell = el("td", {}, [priceInput]);
        deliveryCell = el("td", {}, [daysInput]);
        const saveBtn = el("button", {
          type: "button",
          class: "btn btn-primary",
          text: "Salvar",
          onclick: async () => {
            const rawPrice = priceInput.value.trim();
            const rawDays = daysInput.value.trim();
            const nextPrice = Number(rawPrice);
            const nextDays = Number(rawDays);
            if (!rawPrice || !Number.isFinite(nextPrice) || nextPrice <= 0) {
              notify("Informe um preço unitário válido maior que zero.", "error");
              priceInput.focus();
              return;
            }
            if (!rawDays || !Number.isInteger(nextDays) || nextDays < 0) {
              notify("Informe um prazo de entrega inteiro maior ou igual a zero.", "error");
              daysInput.focus();
              return;
            }
            saveBtn.disabled = true;
            try {
              await api.updateSupplierQuote(selectedId, q.id, {
                unitPrice: nextPrice,
                deliveryDays: nextDays,
              });
              if (!isActive()) return;
              editingQuoteId = null;
              notify(`Cotação de "${q.itemName}" atualizada.`, "ok");
              await loadQuotes(selectedId);
            } catch (err) {
              if (isActive()) {
                notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
              }
            } finally {
              saveBtn.disabled = false;
            }
          },
        });
        actionsCell = el("td", {}, [
          el("div", { class: "actions" }, [
            saveBtn,
            el("button", {
              type: "button",
              class: "btn btn-secondary",
              text: "Cancelar",
              onclick: () => {
                editingQuoteId = null;
                renderDetail();
              },
            }),
          ]),
        ]);
      } else {
        priceCell = el("td", { class: "tabular-nums", text: formatMoney(q.unitPrice) });
        deliveryCell = el("td", {
          class: "tabular-nums nowrap-cell",
          text: q.deliveryDays === 1 ? "1 dia" : `${q.deliveryDays} dias`,
        });
        actionsCell = el("td", {}, [
          isAdminUx
            ? el("button", {
                type: "button",
                class: "btn btn-secondary",
                text: "Editar",
                onclick: () => {
                  editingQuoteId = q.id;
                  renderDetail();
                },
              })
            : el("span", { class: "muted", text: "-" }),
        ]);
      }

      return el("tr", {}, [
        el("td", {}, [
          el("span", { text: q.itemName }),
          el("span", { class: "code-hint", text: catDesc.label }),
          !q.sanctioned ? el("span", { class: "badge badge-danger", text: "Não homologado" }) : null,
        ]),
        el("td", { text: billingDesc.label }),
        el("td", {}, [
          el("span", {
            class: dataDesc.tone === "neutral" ? "badge" : `badge badge-${dataDesc.tone}`,
            text: dataDesc.label,
          }),
        ]),
        priceCell,
        el("td", { class: "tabular-nums", text: formatMoney(q.annualTcv) }),
        deliveryCell,
        el("td", {}, [
          el("span", {
            class: q.infosecEligible ? "badge badge-ok" : "badge badge-danger",
            text: q.infosecEligible ? "Elegível" : "Inelegível InfoSec",
          }),
        ]),
        actionsCell,
      ]);
    });

    return buildTable(["Item", "Ciclo", "Dados", "Preço unit.", "TCV anual", "Prazo", "InfoSec", "Ações"], rows);
  }

  function renderDetailPane(supplier) {
    if (!supplier) {
      return el("div", { class: "approvals-detail approvals-detail--padded" }, [
        el("div", { class: "empty-state" }, [
          el("h3", { text: "Nenhum fornecedor selecionado" }),
          el("p", { text: "Selecione um fornecedor à esquerda ou cadastre um novo." }),
        ]),
      ]);
    }

    const detailActions = isAdminUx
      ? el("div", { class: "actions" }, [
          el("button", {
            type: "button",
            class: "btn btn-secondary btn-sm",
            text: "Editar conformidade",
            onclick: () => openComplianceModal(supplier),
          }),
          el("button", {
            type: "button",
            class: "btn btn-primary btn-sm",
            text: "+ Vincular cotação",
            onclick: () => openNewQuoteModal(supplier),
          }),
        ])
      : null;

    const quotesSection = el("div", { class: "suppliers-quotes-section" }, [
      el("h3", {
        text: loadingQuotes
          ? "Produtos e cotações ofertados (...)"
          : `Produtos e cotações ofertados (${selectedQuotes.length})`,
      }),
      loadingQuotes ? skeletonLoader() : buildQuotesTable(),
    ]);

    return el("div", { class: "approvals-detail approvals-detail--padded" }, [
      el("div", { class: "detail-header" }, [
        el("div", {}, [
          el("h3", { class: "detail-title", text: supplier.name }),
          el("span", {
            class: "code-hint tabular-nums",
            text: `ID #${supplier.id} · Validade InfoSec: ${supplier.infosecExpiresAt || "não definida"}`,
          }),
        ]),
        el("div", { class: "detail-badges" }, buildSupplierBadges(supplier)),
      ]),
      detailActions,
      quotesSection,
    ]);
  }

  function ensureShellMounted() {
    if (sidebarSearchEl && sidebarListEl && detailHostEl && suppliersTabPanel.contains(sidebarSearchEl)) {
      return;
    }
    sidebarSearchEl = el("input", {
      id: "suppliers-search",
      type: "search",
      placeholder: "Buscar fornecedor...",
      "aria-label": "Buscar fornecedor",
      value: searchQuery,
    });
    sidebarSearchEl.addEventListener("input", () => {
      if (activeSuppliersSearchTimer) {
        clearTimeout(activeSuppliersSearchTimer);
      }
      activeSuppliersSearchTimer = setTimeout(() => {
        activeSuppliersSearchTimer = null;
        if (!isActive() || !sidebarListEl || !document.body.contains(sidebarSearchEl)) return;
        searchQuery = sidebarSearchEl.value.trim().toLowerCase();
        renderSupplierList();
      }, SEARCH_DEBOUNCE_MS);
    });
    sidebarListEl = el("div", { class: "approvals-list", role: "listbox", "aria-label": "Fornecedores" });
    detailHostEl = el("div", {});
    const shell = el("div", { class: "approvals-shell" }, [
      el("div", { class: "suppliers-sidebar" }, [sidebarSearchEl, sidebarListEl]),
      detailHostEl,
    ]);
    suppliersTabPanel.replaceChildren(shell);
  }

  function renderSupplierList() {
    if (!sidebarListEl) return;
    const visible = filteredSuppliers();
    const listNodes = visible.length
      ? visible.map((s) =>
          el(
            "button",
            {
              type: "button",
              role: "option",
              class: "approval-item",
              "data-supplier-id": String(s.id),
              "aria-selected": s.id === selectedId ? "true" : "false",
              onclick: () => {
                if (selectedId === s.id) return;
                selectedId = s.id;
                editingQuoteId = null;
                loadQuotes(s.id);
              },
            },
            [
              el("div", { class: "approval-item-top" }, [
                el("span", { class: "approval-item-title", text: s.name }),
                el("span", { class: "muted tabular-nums", text: `${s.quotesCount ?? 0} cot.` }),
              ]),
              el("div", { class: "approval-item-badges" }, buildSupplierBadges(s)),
            ],
          ),
        )
      : [el("p", { class: "muted", text: "Nenhum fornecedor encontrado." })];
    sidebarListEl.replaceChildren(...listNodes);
  }

  function renderCatalogTab() {
    const rows = catalogItems.length
      ? catalogItems.map((item) =>
          el("tr", {}, [
            el("td", { class: "orders-cell-main", text: item.itemName || "-" }),
            el("td", { text: describeItemCategory(item.category).label }),
            el("td", { class: "mono muted", text: item.capabilityKey || "-" }),
            el("td", { text: describeBillingCycle(item.billingCycle).label }),
            el("td", { text: describeDataClassification(item.dataClassification).label }),
            el("td", {}, [
              el("span", {
                class: item.sanctioned ? "badge badge-ok" : "badge badge-danger",
                text: item.sanctioned ? "Homologado" : "Shadow IT",
              }),
            ]),
          ]),
        )
      : [emptyRow(6, "Nenhum item cadastrado no catálogo.")];

    catalogTabPanel.replaceChildren(
      el("div", { class: "card" }, [buildTable(["Item", "Categoria", "Capability", "Ciclo", "Dados", "Status"], rows)]),
    );
  }

  function renderDetail() {
    if (!detailHostEl) return;
    const selected = suppliers.find((s) => s.id === selectedId) || null;
    detailHostEl.replaceChildren(renderDetailPane(selected));
  }

  function renderShell() {
    ensureShellMounted();
    renderSupplierList();
    renderDetail();
  }

  async function loadQuotes(supplierId) {
    const seq = ++quotesSeq;
    selectedQuotes = [];
    loadingQuotes = true;
    renderShell();
    try {
      const data = await api.listSupplierQuotes(supplierId);
      if (!isActive() || seq !== quotesSeq) return;
      selectedQuotes = Array.isArray(data) ? data : [];
      loadingQuotes = false;
      renderDetail();
    } catch (err) {
      if (!isActive() || seq !== quotesSeq) return;
      selectedQuotes = [];
      loadingQuotes = false;
      if (err?.status !== 401) {
        notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
      }
      renderDetail();
    }
  }

  function renderInclusionQueue() {
    const header = el("div", { class: "section-header" }, [
      el("h3", { text: "Solicitações de inclusão no catálogo" }),
      el("span", {
        class: "muted",
        text: isAdminUx
          ? "Homologar cria o item com 0 cotações (exige 3 cotações ACTIVE antes de compra)."
          : "Suas solicitações de itens ainda não homologados.",
      }),
    ]);

    if (inclusionQueueError) {
      inclusionQueueHost.replaceChildren(
        el("section", { class: "card" }, [
          header,
          el("div", {
            class: "callout callout--danger",
            role: "alert",
            text: `Erro ao carregar solicitações de inclusão: ${inclusionQueueError.message || "erro inesperado."}`,
          }),
        ]),
      );
      return;
    }

    if (!Array.isArray(inclusionRequests) || inclusionRequests.length === 0) {
      inclusionQueueHost.replaceChildren(
        el("section", { class: "card" }, [
          header,
          el("p", { class: "muted", text: "Nenhuma solicitação de inclusão encontrada." }),
        ]),
      );
      return;
    }

    const cards = inclusionRequests.map((reqItem) => {
      const st = describeCatalogInclusionStatus(reqItem.status);
      const actionHost = el("div", { class: "inclusion-triage-actions" });

      if (isAdminUx && reqItem.status === "PENDING_TRIAGE") {
        const tid = `incl-triage-${reqItem.id}`;
        const capInput = el("input", {
          id: `${tid}-cap`,
          type: "text",
          placeholder: "ex.: os_windows_server",
          maxlength: 100,
          value: String(reqItem.itemName || "")
            .toLowerCase()
            .replace(NON_ALNUM_RE, "_")
            .replace(TRIM_UNDERSCORE_RE, ""),
        });
        const catSelect = el("select", { id: `${tid}-cat` }, [
          el("option", { value: "SAAS", text: "SaaS" }),
          el("option", { value: "HARDWARE", text: "Hardware" }),
          el("option", { value: "PERIPHERAL", text: "Periférico" }),
          el("option", { value: "CLOUD", text: "Cloud" }),
          el("option", { value: "SERVICE", text: "Serviço" }),
        ]);
        const cycleSelect = el("select", { id: `${tid}-cycle` }, [
          el("option", { value: "ANNUAL", text: "Anual" }),
          el("option", { value: "MONTHLY", text: "Mensal" }),
          el("option", { value: "ONE_TIME", text: "Único" }),
        ]);
        const dataSelect = el("select", { id: `${tid}-data` }, [
          el("option", { value: "INTERNAL", text: "Interno" }),
          el("option", { value: "PUBLIC", text: "Público" }),
          el("option", { value: "CONFIDENTIAL", text: "Confidencial" }),
          el("option", { value: "RESTRICTED_PII", text: "Restrito (PII)" }),
        ]);
        const notesInput = el("input", {
          id: `${tid}-notes`,
          type: "text",
          placeholder: "Observações de triagem (opcional)",
          maxlength: 1000,
        });
        let approveBtn;
        let rejectBtn;
        const setTriageDisabled = (disabled) => {
          approveBtn.disabled = disabled;
          rejectBtn.disabled = disabled;
        };
        approveBtn = el("button", {
          type: "button",
          class: "btn btn-primary btn-sm",
          text: "Homologar item",
          onclick: async () => {
            setTriageDisabled(true);
            try {
              await api.triageCatalogInclusionRequest(reqItem.id, {
                decision: "APPROVED",
                triageNotes: notesInput.value.trim() || null,
                category: catSelect.value,
                capabilityKey: capInput.value.trim(),
                billingCycle: cycleSelect.value,
                dataClassification: dataSelect.value,
                sanctioned: true,
              });
              if (!isActive()) return;
              notify(`Solicitação #${reqItem.id} homologada no catálogo.`, "ok");
              await loadAll({ preserveSelection: true });
            } catch (err) {
              if (!isActive()) return;
              setTriageDisabled(false);
              notify(err?.message || "Erro ao homologar solicitação.", "error", {
                ruleTriggered: err?.ruleTriggered,
              });
            }
          },
        });
        rejectBtn = el("button", {
          type: "button",
          class: "btn btn-danger-outline btn-sm",
          text: "Rejeitar",
          onclick: async () => {
            setTriageDisabled(true);
            try {
              await api.triageCatalogInclusionRequest(reqItem.id, {
                decision: "REJECTED",
                triageNotes: notesInput.value.trim() || null,
              });
              if (!isActive()) return;
              notify(`Solicitação #${reqItem.id} rejeitada.`, "ok");
              await loadAll({ preserveSelection: true });
            } catch (err) {
              if (!isActive()) return;
              setTriageDisabled(false);
              notify(err?.message || "Erro ao rejeitar solicitação.", "error", {
                ruleTriggered: err?.ruleTriggered,
              });
            }
          },
        });

        actionHost.append(
          el("div", { class: "grid-2" }, [
            el("div", { class: "field" }, [el("label", { for: `${tid}-cat`, text: "Categoria" }), catSelect]),
            el("div", { class: "field" }, [el("label", { for: `${tid}-cap`, text: "Capability key" }), capInput]),
            el("div", { class: "field" }, [el("label", { for: `${tid}-cycle`, text: "Ciclo" }), cycleSelect]),
            el("div", { class: "field" }, [el("label", { for: `${tid}-data`, text: "Dados" }), dataSelect]),
          ]),
          el("div", { class: "field" }, [el("label", { for: `${tid}-notes`, text: "Observações" }), notesInput]),
          el("div", { class: "actions" }, [approveBtn, rejectBtn]),
        );
      }

      return el("div", { class: "chat-struct-card inclusion-request-card" }, [
        el("div", { class: "chat-struct-card-header" }, [
          el("strong", { text: `#${reqItem.id} · ${reqItem.itemName}` }),
          el("span", { class: `badge badge-${st.tone}`, text: st.label }),
        ]),
        el("div", { class: "chat-struct-card-row" }, [
          el("span", { text: `Solicitante: ${reqItem.requesterSub || "-"} (${reqItem.department || "-"})` }),
          el("span", { class: "tabular-nums", text: `Qtd: ${reqItem.estimatedQuantity ?? "-"}` }),
        ]),
        reqItem.editionOrVersion
          ? el("div", { class: "muted", text: `Edição/versão: ${reqItem.editionOrVersion}` })
          : null,
        reqItem.beneficiaryTeam
          ? el("div", { class: "muted", text: `Time beneficiário: ${reqItem.beneficiaryTeam}` })
          : null,
        el("p", { class: "chat-bubble-text", text: reqItem.justification || "-" }),
        reqItem.triageNotes
          ? el("div", { class: "muted", text: `Triagem (${reqItem.decidedBy || "-"}): ${reqItem.triageNotes}` })
          : null,
        reqItem.createdCatalogItemId
          ? el("div", {
              class: "muted",
              text: `Item de catálogo criado: #${reqItem.createdCatalogItemId} (requer 3 cotações ACTIVE para compra).`,
            })
          : null,
        actionHost,
      ]);
    });

    inclusionQueueHost.replaceChildren(
      el("section", { class: "card" }, [header, el("div", { class: "inclusion-queue-grid" }, cards)]),
    );
  }

  async function loadAll({ preserveSelection = false } = {}) {
    const seq = ++listSeq;
    suppliersTabPanel.replaceChildren(skeletonLoader());
    renderTabs();
    try {
      const [supList, catList, reqResult] = await Promise.all([
        api.listSuppliers(),
        api.listCatalog(),
        api.listCatalogInclusionRequests().then(
          (data) => ({ ok: true, data }),
          (err) => ({ ok: false, err }),
        ),
      ]);
      if (!isActive() || seq !== listSeq) return;
      suppliers = Array.isArray(supList) ? supList : [];
      catalogItems = Array.isArray(catList) ? catList : [];
      if (reqResult.ok) {
        inclusionRequests = Array.isArray(reqResult.data) ? reqResult.data : [];
        inclusionQueueError = null;
      } else {
        inclusionRequests = [];
        inclusionQueueError = reqResult.err?.status === 401 ? null : reqResult.err;
      }
      renderTabs();
      renderCatalogTab();
      renderInclusionQueue();
      if (!preserveSelection || !suppliers.some((s) => s.id === selectedId)) {
        selectedId = suppliers[0]?.id ?? null;
      }
      if (selectedId != null) {
        await loadQuotes(selectedId);
      } else {
        selectedQuotes = [];
        renderShell();
      }
      switchTab(activeTab);
    } catch (err) {
      if (!isActive() || seq !== listSeq) return;
      if (err?.status !== 401) {
        notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
      }
      suppliersTabPanel.replaceChildren(errorOrAuthBlock(err, onOpenSession));
      switchTab("suppliers");
    }
  }

  await loadAll();
}
