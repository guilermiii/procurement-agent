import { api, getToken } from "../api.js";
import {
  decodeJwtSession,
  describeBillingCycle,
  describeCatalogInclusionStatus,
  describeDataClassification,
  describeItemCategory,
  describeSupplierStatus,
  isMasterDataAdminSession,
} from "../domain.js";
import { buildTable, el, errorOrAuthBlock, formatMoney, skeletonLoader } from "../ui/dom.js";

const SEARCH_DEBOUNCE_MS = 150;

let activeSuppliersSearchTimer = null;

export function cleanupSuppliersListeners() {
  if (activeSuppliersSearchTimer) {
    clearTimeout(activeSuppliersSearchTimer);
    activeSuppliersSearchTimer = null;
  }
}

export async function renderSuppliersView(root, notify, onOpenSession, options = {}) {
  const isActive = options.isActive || (() => true);
  cleanupSuppliersListeners();
  root.replaceChildren();

  const session = decodeJwtSession(getToken());
  const isAdminUx = isMasterDataAdminSession(session);

  let suppliers = [];
  let catalogItems = [];
  let selectedId = null;
  let selectedQuotes = [];
  let loadingQuotes = false;
  let searchQuery = "";
  let editingQuoteId = null;
  let showNewSupplierForm = false;
  let showNewCatalogForm = false;
  let listSeq = 0;
  let quotesSeq = 0;
  let sidebarSearchEl = null;
  let sidebarListEl = null;
  let detailHostEl = null;

  const wrapper = el("div", { id: "suppliers-view" });
  const headerActions = el("div", { class: "actions" }, [
    isAdminUx
      ? el("button", {
          type: "button",
          class: "btn btn-secondary",
          text: "Novo item de catálogo",
          onclick: () => {
            showNewCatalogForm = !showNewCatalogForm;
            if (showNewCatalogForm) showNewSupplierForm = false;
            renderTopForms();
          },
        })
      : null,
    isAdminUx
      ? el("button", {
          type: "button",
          class: "btn btn-primary",
          text: "Novo fornecedor",
          onclick: () => {
            showNewSupplierForm = !showNewSupplierForm;
            if (showNewSupplierForm) showNewCatalogForm = false;
            renderTopForms();
          },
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
    el("h2", { text: "Fornecedores & Catálogo" }),
    headerActions,
  ]);
  const roleHint = !isAdminUx
    ? el("div", {
        class: "callout callout--info",
        text: "Modo consulta: criação e edição de fornecedores, catálogo e cotações exigem papel Diretor de TI (IT_DIRECTOR) ou Administrador (ADMIN) validado no servidor.",
      })
    : null;

  const topFormsHost = el("div", { id: "suppliers-top-forms" });
  const bodyHost = el("div", {});
  const inclusionQueueHost = el("div", { id: "catalog-inclusion-queue-host" });
  let inclusionRequests = [];
  let inclusionQueueError = null;
  wrapper.append(pageHeader, roleHint, topFormsHost, bodyHost, inclusionQueueHost);
  root.append(wrapper);

  function renderTopForms() {
    topFormsHost.replaceChildren();
    if (!isAdminUx) return;

    if (showNewSupplierForm) {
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

      const form = el("form", { id: "new-supplier-form", class: "inline-form-card" }, [
        el("div", { class: "card-header" }, [
          el("h3", { text: "Novo fornecedor" }),
          el("button", {
            type: "button",
            class: "btn btn-secondary",
            text: "Cancelar",
            onclick: () => {
              showNewSupplierForm = false;
              renderTopForms();
            },
          }),
        ]),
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
        el("div", { class: "actions" }, [
          el("button", { type: "submit", class: "btn btn-primary", text: "Salvar fornecedor" }),
        ]),
      ]);

      form.addEventListener("submit", async (e) => {
        e.preventDefault();
        const btn = form.querySelector('button[type="submit"]');
        btn.disabled = true;
        try {
          const created = await api.createSupplier({
            name: nameInput.value.trim(),
            status: statusSelect.value,
            infosecCertified: infosecCheck.checked,
            infosecExpiresAt: expiresInput.value || null,
            dpaSigned: dpaCheck.checked,
          });
          if (!isActive()) return;
          notify(`Fornecedor "${created.name}" criado com sucesso.`, "ok");
          showNewSupplierForm = false;
          selectedId = created.id;
          renderTopForms();
          await loadAll({ preserveSelection: true });
        } catch (err) {
          if (isActive()) {
            notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
          }
        } finally {
          btn.disabled = false;
        }
      });

      topFormsHost.append(form);
    }

    if (showNewCatalogForm) {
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

      const form = el("form", { id: "new-catalog-form", class: "inline-form-card" }, [
        el("div", { class: "card-header" }, [
          el("h3", { text: "Novo item de catálogo" }),
          el("button", {
            type: "button",
            class: "btn btn-secondary",
            text: "Cancelar",
            onclick: () => {
              showNewCatalogForm = false;
              renderTopForms();
            },
          }),
        ]),
        el("div", { class: "grid-2" }, [
          el("div", { class: "field" }, [
            el("label", { for: "new-catalog-name", text: "Nome do item" }),
            itemNameInput,
          ]),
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
        el("div", { class: "actions" }, [
          el("button", { type: "submit", class: "btn btn-primary", text: "Salvar item de catálogo" }),
        ]),
      ]);

      form.addEventListener("submit", async (e) => {
        e.preventDefault();
        const btn = form.querySelector('button[type="submit"]');
        btn.disabled = true;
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
          notify(`Item "${created.itemName}" cadastrado no catálogo.`, "ok");
          showNewCatalogForm = false;
          renderTopForms();
          await loadAll({ preserveSelection: true });
        } catch (err) {
          if (isActive()) {
            notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
          }
        } finally {
          btn.disabled = false;
        }
      });

      topFormsHost.append(form);
    }
  }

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
        priceCell = el("td", { class: "num", text: formatMoney(q.unitPrice) });
        deliveryCell = el("td", { class: "num", text: `${q.deliveryDays} dia(s)` });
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
        el("td", { class: "num", text: formatMoney(q.annualTcv) }),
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
      return el("div", { class: "approvals-detail" }, [
        el("div", { class: "empty-state" }, [
          el("h3", { text: "Nenhum fornecedor selecionado" }),
          el("p", { text: "Selecione um fornecedor à esquerda ou cadastre um novo." }),
        ]),
      ]);
    }

    const detailNodes = [
      el("div", { class: "detail-header" }, [
        el("div", {}, [
          el("h3", { class: "detail-title", text: supplier.name }),
          el("span", {
            class: "code-hint num",
            text: `ID #${supplier.id} · Validade InfoSec: ${supplier.infosecExpiresAt || "não definida"}`,
          }),
        ]),
        el("div", { class: "detail-badges" }, buildSupplierBadges(supplier)),
      ]),
    ];

    if (isAdminUx) {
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

      const complianceForm = el("form", { id: "supplier-compliance-form", class: "inline-form-card" }, [
        el("h3", { text: "Status e conformidade InfoSec / DPA" }),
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
        el("button", { type: "submit", class: "btn btn-primary", text: "Atualizar conformidade" }),
      ]);

      complianceForm.addEventListener("submit", async (e) => {
        e.preventDefault();
        const btn = complianceForm.querySelector('button[type="submit"]');
        btn.disabled = true;
        try {
          const updated = await api.updateSupplier(supplier.id, {
            status: editStatus.value,
            infosecCertified: editInfosec.checked,
            infosecExpiresAt: editExpires.value || null,
            clearInfosecExpiresAt: !editExpires.value,
            dpaSigned: editDpa.checked,
          });
          if (!isActive()) return;
          suppliers = suppliers.map((s) => (s.id === updated.id ? updated : s));
          notify(`Conformidade de "${updated.name}" atualizada.`, "ok");
          await loadQuotes(updated.id);
        } catch (err) {
          if (isActive()) {
            notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
          }
        } finally {
          btn.disabled = false;
        }
      });

      detailNodes.push(complianceForm);
    }

    const quotesSection = el("div", { class: "suppliers-quotes-section" }, [
      el("h3", {
        text: loadingQuotes
          ? "Produtos e cotações ofertados (...)"
          : `Produtos e cotações ofertados (${selectedQuotes.length})`,
      }),
      loadingQuotes ? skeletonLoader() : buildQuotesTable(),
    ]);

    if (isAdminUx) {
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
      const quoteForm = el("form", { id: "new-quote-form", class: "inline-form-card" }, [
        el("h3", { text: "Vincular produto / Nova cotação" }),
        el("div", { class: "field" }, [
          el("label", { for: "new-quote-item", text: "Item do catálogo" }),
          catalogSelect,
        ]),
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
        el("button", {
          type: "submit",
          class: "btn btn-primary",
          disabled: availableCatalog.length === 0 ? "" : undefined,
          text: "Vincular cotação",
        }),
      ]);

      quoteForm.addEventListener("submit", async (e) => {
        e.preventDefault();
        if (!catalogSelect.value) return;
        const btn = quoteForm.querySelector('button[type="submit"]');
        btn.disabled = true;
        try {
          await api.createSupplierQuote(supplier.id, {
            catalogItemId: Number(catalogSelect.value),
            unitPrice: Number(priceInput.value),
            deliveryDays: Number(daysInput.value),
          });
          if (!isActive()) return;
          notify("Cotação vinculada com sucesso (TCV e elegibilidade calculados no servidor).", "ok");
          await loadAll({ preserveSelection: true });
        } catch (err) {
          if (isActive()) {
            notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
          }
        } finally {
          btn.disabled = false;
        }
      });

      quotesSection.append(quoteForm);
    }

    detailNodes.push(quotesSection);
    return el("div", { class: "approvals-detail" }, detailNodes);
  }

  function ensureShellMounted() {
    if (sidebarSearchEl && sidebarListEl && detailHostEl && bodyHost.contains(sidebarSearchEl)) {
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
    bodyHost.replaceChildren(shell);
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
                el("span", { class: "muted num", text: `${s.quotesCount ?? 0} cot.` }),
              ]),
              el("div", { class: "approval-item-badges" }, buildSupplierBadges(s)),
            ],
          ),
        )
      : [el("p", { class: "muted", text: "Nenhum fornecedor encontrado." })];
    sidebarListEl.replaceChildren(...listNodes);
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
        el("section", { class: "card inclusion-queue-section" }, [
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
        el("section", { class: "card inclusion-queue-section" }, [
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
            .replace(/[^a-z0-9]+/g, "_")
            .replace(/^_|_$/g, ""),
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
          class: "btn btn-danger btn-sm",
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
          el("div", { class: "form-grid" }, [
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
          el("span", { class: "num", text: `Qtd: ${reqItem.estimatedQuantity ?? "-"}` }),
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
      el("section", { class: "card inclusion-queue-section" }, [
        header,
        el("div", { class: "inclusion-queue-grid" }, cards),
      ]),
    );
  }

  async function loadAll({ preserveSelection = false } = {}) {
    const seq = ++listSeq;
    bodyHost.replaceChildren(skeletonLoader());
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
    } catch (err) {
      if (!isActive() || seq !== listSeq) return;
      if (err?.status !== 401) {
        notify(err.message, "error", { ruleTriggered: err.ruleTriggered });
      }
      bodyHost.replaceChildren(errorOrAuthBlock(err, onOpenSession));
    }
  }

  await loadAll();
}
