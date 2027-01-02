const { test, expect } = require("@playwright/test");

function makeJwt(payload) {
  const header = Buffer.from(JSON.stringify({ alg: "HS256", typ: "JWT" })).toString("base64url");
  const body = Buffer.from(JSON.stringify(payload)).toString("base64url");
  return `${header}.${body}.signature`;
}

const SAMPLE_JWT = makeJwt({
  sub: "joao",
  roles: ["ROLE_IT_MANAGER"],
  department_id: "TI",
  exp: Math.floor(Date.now() / 1000) + 3600,
});

const EXPIRED_JWT = makeJwt({
  sub: "maria",
  roles: ["IT_DIRECTOR"],
  department_id: "TI",
  exp: Math.floor(Date.now() / 1000) - 60,
});

const SINGULAR_ROLE_JWT = makeJwt({
  sub: "patricia",
  role: "IT_DIRECTOR",
  department: "FINANCEIRO",
  exp: Math.floor(Date.now() / 1000) + 3600,
});

function jwtToSessionPayload(token) {
  const parts = String(token || "").split(".");
  if (parts.length !== 3) {
    return null;
  }
  try {
    const payload = JSON.parse(Buffer.from(parts[1], "base64url").toString("utf-8"));
    if (!payload || typeof payload !== "object" || Array.isArray(payload)) {
      return null;
    }
    const exp = typeof payload.exp === "number" ? payload.exp : null;
    if (exp !== null && exp * 1000 <= Date.now()) {
      return null;
    }
    const rawRoles = Array.isArray(payload.roles)
      ? payload.roles
      : typeof payload.scope === "string"
        ? payload.scope.split(/[\s,]+/)
        : [];
    const roles = rawRoles
      .map((r) =>
        String(r)
          .trim()
          .toUpperCase()
          .replace(/^ROLE_/, ""),
      )
      .filter(Boolean);
    const primaryRole = roles.includes("IT_DIRECTOR")
      ? "IT_DIRECTOR"
      : roles.includes("IT_MANAGER")
        ? "IT_MANAGER"
        : roles.includes("IT_COORDINATOR")
          ? "IT_COORDINATOR"
          : roles[0] || "-";
    return {
      authenticated: true,
      sub: payload.sub || "-",
      displayName: payload.name || payload.sub || "-",
      email: payload.email || "",
      provider: payload.provider || "GITHUB",
      departmentId: payload.department_id || "-",
      roles,
      primaryRole,
      expiresAt: exp !== null ? new Date(exp * 1000).toISOString() : null,
    };
  } catch {
    return null;
  }
}

async function connectSession(page, token) {
  const session = jwtToSessionPayload(token);
  await page.route("**/api/auth/me", (route) => {
    if (!session) {
      return route.fulfill({
        status: 401,
        contentType: "application/problem+json",
        body: JSON.stringify({ status: 401, detail: "Sessão expirada" }),
      });
    }
    return route.fulfill({
      status: 200,
      contentType: "application/json",
      body: JSON.stringify(session),
    });
  });
  await page.route("**/api/auth/logout", (route) => route.fulfill({ status: 204 }));
  await page.reload();
}

const PUBLIC_ROUTE_CLASS_RE = /is-public-route/;
const LOGIN_HASH_RE = /#login$/;
const LOGIN_ORDERS_HASH_RE = /#login\?next=orders$/;
const ASSISTANT_HASH_RE = /#assistant$/;
const HOME_HASH_RE = /#home$/;

const MARIA_USER_JWT = makeJwt({
  sub: "maria",
  roles: ["ROLE_EMPLOYEE"],
  department_id: "TI",
  exp: Math.floor(Date.now() / 1000) + 3600,
});

test.describe("Procurement Agent Minimalist Frontend E2E", () => {
  test("1. Federated session chip: displays server session metadata, hides JWT inputs, and logs out via POST /api/auth/logout", async ({
    page,
  }) => {
    let logoutCalls = 0;
    await page.route("**/api/**", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/auth/me", (route) =>
      route.fulfill({
        status: 401,
        contentType: "application/problem+json",
        body: JSON.stringify({ status: 401, detail: "Não autenticado" }),
      }),
    );

    await page.goto("/#assistant");
    await expect(page.locator("#session-chip")).toContainText("Entrar");
    await expect(page.locator("#session-token-input")).toHaveCount(0);

    await connectSession(page, SAMPLE_JWT);
    await page.route("**/api/auth/logout", (route) => {
      logoutCalls += 1;
      return route.fulfill({ status: 204 });
    });
    await expect(page.locator("#session-chip")).toContainText("joao");
    await expect(page.locator("#session-chip")).toContainText("Gestor de TI");
    await expect(page.locator("#session-chip")).toContainText("TI");
    await expect(page.locator("#session-chip")).toContainText("GitHub");

    await page.click("#session-chip");
    await expect(page.locator("#session-preview")).toContainText("Expira em:");
    await expect(page.locator("#session-preview")).toContainText("GitHub");
    await expect(page.locator("#session-token-input")).toHaveCount(0);
    await page.click("#session-logout-btn");

    expect(logoutCalls).toBe(1);
    await expect(page).toHaveURL(HOME_HASH_RE);
    await expect(page.locator("body")).toHaveClass(PUBLIC_ROUTE_CLASS_RE);
  });

  test("2. Hash navigation supports deep-link, aria-current, and browser back/forward", async ({ page }) => {
    await page.route("**/api/**", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );

    await page.goto("/#audit");
    await expect(page).toHaveURL(/#audit$/);
    await expect(page.locator('.nav-btn[data-view="audit"]')).toHaveAttribute("aria-current", "page");

    await page.click('.nav-btn[data-view="resources"]');
    await expect(page).toHaveURL(/#resources$/);
    await expect(page.locator('.nav-btn[data-view="resources"]')).toHaveAttribute("aria-current", "page");

    await page.goBack();
    await expect(page).toHaveURL(/#audit$/);
    await expect(page.locator('.nav-btn[data-view="audit"]')).toHaveAttribute("aria-current", "page");

    await page.goForward();
    await expect(page).toHaveURL(/#resources$/);
    await expect(page.locator('.nav-btn[data-view="resources"]')).toHaveAttribute("aria-current", "page");
  });

  test("2b. Mobile sidebar drawer toggles via Menu button and closes on route selection (390x844)", async ({
    page,
  }) => {
    await page.setViewportSize({ width: 390, height: 844 });
    await page.route("**/api/**", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );

    await page.goto("/#assistant");
    const sidebar = page.locator("#sidebar");
    const menuBtn = page.locator("#mobile-menu-btn");
    await expect(menuBtn).toBeVisible();
    await expect(sidebar).not.toHaveClass(/is-open/);

    await menuBtn.click();
    await expect(sidebar).toHaveClass(/is-open/);
    await page.click('.nav-btn[data-view="audit"]');
    await expect(page).toHaveURL(/#audit$/);
    await expect(page.locator('.nav-btn[data-view="audit"]')).toHaveAttribute("aria-current", "page");
    await expect(sidebar).not.toHaveClass(/is-open/);

    // Verify Obsidian design token is active
    const accent = await page.evaluate(() =>
      getComputedStyle(document.documentElement).getPropertyValue("--accent").trim().toLowerCase(),
    );
    expect(accent).toBe("#0f172a");
  });

  test("2c. Session dialog shows federated login link when disconnected (no JWT input)", async ({ page }) => {
    await page.route("**/api/**", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/auth/me", (route) =>
      route.fulfill({ status: 401, contentType: "application/problem+json", body: "{}" }),
    );

    await page.goto("/#assistant");
    await page.click("#session-chip");
    await expect(page.locator("#session-login-link")).toBeVisible();
    await expect(page.locator("#session-logout-btn")).toBeHidden();
    await expect(page.locator("#session-token-input")).toHaveCount(0);
    await page.click("#session-close-btn");
  });

  test("3. Orders view opens shared manual order modal with JWT read-only fields, progressive disclosure, Idempotency-Key, and unified result card", async ({
    page,
  }) => {
    let capturedIdempotencyKey = null;

    await page.route("**/api/catalog*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/suppliers*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/orders", async (route) => {
      if (route.request().method() === "POST") {
        capturedIdempotencyKey = route.request().headers()["idempotency-key"];
        await new Promise((resolve) => setTimeout(resolve, 150));
        return route.fulfill({
          status: 201,
          contentType: "application/json",
          body: JSON.stringify({
            id: 42,
            requester: "joao",
            department: "TI",
            itemName: "Mouse Ergonomico",
            quantity: 1,
            unitPrice: 350.0,
            totalAmount: 350.0,
            expenseType: "OPEX",
            budgetState: "DEBITED",
            requiredApproverRole: "IT_MANAGER",
            status: "APPROVED",
            ruleTriggered: "AUTO_APPROVAL_UP_TO_500",
            rejectionReason: null,
          }),
        });
      }
      return route.fulfill({ status: 200, contentType: "application/json", body: "[]" });
    });

    await page.goto("/#orders");
    await connectSession(page, SAMPLE_JWT);

    await expect(page.locator("#orders-manual-btn")).toBeVisible();
    await expect(page.locator("#orders-new-assistant-btn")).toBeVisible();
    await expect(page.locator("#agent-chat-thread")).toHaveCount(0);

    await page.click("#orders-manual-btn");
    const modal = page.locator("#manual-order-dialog");
    await expect(modal).toBeVisible();
    await expect(page.locator("#direct-requester")).toHaveValue("joao");
    await expect(page.locator("#direct-requester")).toHaveAttribute("readonly", "");
    await expect(page.locator("#direct-department")).toHaveValue("TI");
    await expect(page.locator("#direct-department")).toHaveAttribute("readonly", "");
    await expect(page.locator("#direct-supplier")).toBeHidden();
    await expect(page.locator("#direct-sla")).toBeHidden();

    await page.locator("#manual-order-advanced summary").click();
    await expect(page.locator("#direct-supplier")).toBeVisible();
    await expect(page.locator("#direct-sla")).toBeVisible();

    const directForm = page.locator("#order-form");
    await directForm.locator('input[name="itemName"]').fill("Mouse Ergonomico");
    await directForm.locator('input[name="quantity"]').fill("1");
    const submitBtn = directForm.locator('button[type="submit"]');
    await submitBtn.click();
    await expect(submitBtn).toBeDisabled();

    expect(capturedIdempotencyKey).toBeTruthy();
    await expect(modal).toBeHidden();
    const resultCard = page.locator(".result-card");
    await expect(resultCard).toBeVisible();
    await expect(resultCard).toContainText("Aprovado");
    await expect(resultCard).toContainText("Custeio (OPEX)");
    await expect(resultCard).toContainText("Debitado");
    await expect(resultCard).toContainText("Gestor de TI");
    await expect(resultCard).toContainText("AUTO_APPROVAL_UP_TO_500");
    await expect(resultCard.getByRole("link", { name: "Ver trilha de auditoria" })).toHaveAttribute(
      "href",
      "#audit?orderId=42",
    );
  });

  test("3b. Orders table shows 6 columns, filters by search/status tabs/expenseType, preserves rejected modal, and opens detail drawer closeable by Esc", async ({
    page,
  }) => {
    await page.setViewportSize({ width: 1280, height: 720 });
    let detailCalled = false;
    let drawerAuditCalled = false;
    const xssReason = '<img src=x onerror="window.__xssDrawer=1">Use Jira Software.';
    await page.route("**/api/catalog*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/suppliers*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/orders/55", (route) => {
      detailCalled = true;
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          id: 55,
          requester: "joao",
          department: "TI",
          itemName: "Trello",
          quantity: 1,
          unitPrice: 0,
          totalAmount: 0,
          expenseType: "OPEX",
          budgetState: "NONE",
          status: "REJECTED",
          requiredApproverRole: null,
          approvedBy: null,
          ruleTriggered: "SHADOW_IT_UNSANCTIONED_TOOL",
          rejectionReason: xssReason,
          holdExpiresAt: null,
          createdAt: "2026-12-28T10:00:00Z",
          updatedAt: "2026-12-28T10:00:00Z",
        }),
      });
    });
    await page.route("**/api/audit/orders/55", (route) => {
      drawerAuditCalled = true;
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            id: 901,
            purchaseOrderId: 55,
            requester: "joao",
            supplierId: null,
            decision: "REJECTED",
            ruleTriggered: "SHADOW_IT_UNSANCTIONED_TOOL",
            agentJustification: "Alternativa homologada disponível: Jira Software.",
            promptTokens: 60,
            completionTokens: 20,
            estimatedCostUsd: 0.000044,
            createdAt: "2026-12-28T10:00:01Z",
          },
        ]),
      });
    });
    await page.route("**/api/orders", async (route) => {
      if (route.request().method() === "POST") {
        return route.fulfill({
          status: 201,
          contentType: "application/json",
          body: JSON.stringify({
            id: 55,
            requester: "joao",
            department: "TI",
            itemName: "Trello",
            quantity: 1,
            unitPrice: 0,
            totalAmount: 0,
            expenseType: "OPEX",
            budgetState: "NONE",
            status: "REJECTED",
            ruleTriggered: "SHADOW_IT_UNSANCTIONED_TOOL",
            rejectionReason: xssReason,
          }),
        });
      }
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            id: 55,
            requester: "joao",
            itemName: "Trello",
            quantity: 1,
            unitPrice: 0,
            totalAmount: 0,
            department: "TI",
            expenseType: "OPEX",
            budgetState: "NONE",
            requiredApproverRole: null,
            approvedBy: null,
            status: "REJECTED",
            ruleTriggered: "SHADOW_IT_UNSANCTIONED_TOOL",
            createdAt: "2026-12-28T10:00:00Z",
          },
          {
            id: 56,
            requester: "maria",
            beneficiaryTeam: "Plataforma",
            itemName: "MacBook Pro",
            quantity: 1,
            unitPrice: 12000,
            totalAmount: 12000,
            department: "TI",
            expenseType: "CAPEX",
            budgetState: "RESERVED",
            requiredApproverRole: "IT_DIRECTOR",
            approvedBy: "diretor",
            status: "PENDING_APPROVAL",
            ruleTriggered: "DIRECTOR_APPROVAL_UP_TO_25000",
            createdAt: "2026-12-28T11:00:00Z",
          },
        ]),
      });
    });

    await page.goto("/#orders");
    await connectSession(page, SAMPLE_JWT);

    // Exactly 6 table columns on desktop
    await expect(page.locator("table thead th")).toHaveCount(6);
    await expect(page.locator("table")).toContainText("maria");
    await expect(page.locator("table")).toContainText("Plataforma");
    await expect(page.locator("table")).toContainText("CAPEX");
    await expect(page.locator("table")).toContainText("Reservado");
    await expect(page.locator("table")).toContainText("12.000,00");
    await expect(page.locator("table")).toContainText("2026");

    await page.selectOption("#orders-expense-filter", "CAPEX");
    await expect(page.locator("table tbody tr")).toHaveCount(1);
    await expect(page.locator("table")).toContainText("MacBook Pro");

    await page.locator('#orders-status-tabs button[data-status="REJECTED"]').click();
    await expect(page.locator("table")).toContainText("Nenhum pedido encontrado");
    await page.getByRole("button", { name: "Limpar filtros" }).click();
    await expect(page.locator("table tbody tr")).toHaveCount(2);

    await page.fill("#orders-search", "trello");
    await expect(page.locator("table tbody tr")).toHaveCount(1);
    await expect(page.locator("table")).toContainText("Trello");

    // Submit rejected structured order in modal and confirm modal stays open preserving fields
    await page.click("#orders-manual-btn");
    const directForm = page.locator("#order-form");
    await directForm.locator('input[name="itemName"]').fill("Trello");
    await directForm.locator('button[type="submit"]').click();

    const banner = page.locator("#banner");
    await expect(banner).toHaveClass(/error/);
    await expect(banner).toContainText("Use Jira Software.");
    await expect(page.locator("#manual-order-dialog")).toBeVisible();
    await expect(directForm.locator('input[name="itemName"]')).toHaveValue("Trello");
    await page.keyboard.press("Escape");
    await expect(page.locator("#manual-order-dialog")).toBeHidden();

    // Clicking the table row opens the native modal lateral detail drawer with collapsible technical details
    const firstRow = page.locator("table tbody tr").first();
    await firstRow.click();
    expect(detailCalled).toBe(true);
    expect(drawerAuditCalled).toBe(true);
    const drawer = page.locator("#order-drawer");
    await expect(drawer).toBeVisible();
    await expect(drawer).toContainText("Detalhe do pedido #55");
    await expect(drawer).toContainText("2. Análise de política");
    await expect(drawer).toContainText("Sem reserva");
    await expect(drawer).toContainText("Use Jira Software.");
    await expect(drawer.getByRole("button", { name: "Fechar detalhe do pedido" })).toBeFocused();
    await expect(page.locator("#order-tech-details")).not.toHaveAttribute("open", "");
    await page.locator("#order-tech-details > summary").click();
    await expect(drawer).toContainText("SHADOW_IT_UNSANCTIONED_TOOL");
    await expect(drawer).toContainText("Alternativa homologada disponível: Jira Software.");
    await expect(drawer.getByRole("link", { name: "Ver trilha de auditoria" })).toHaveAttribute(
      "href",
      "#audit?orderId=55",
    );
    expect(await page.evaluate(() => Boolean(window.__xssDrawer))).toBe(false);

    // Pressing Esc closes the drawer and restores focus to the row
    await page.keyboard.press("Escape");
    await expect(drawer).toBeHidden();
    await expect(firstRow).toBeFocused();
  });

  test("3c. Guided intake uses catalog autocomplete with stock/price hints and supplier dropdown with InfoSec badges", async ({
    page,
  }) => {
    let submittedPayload = null;
    await page.route("**/api/catalog*", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            id: 1,
            itemName: "Notebook Dell",
            category: "HARDWARE",
            capabilityKey: "laptop",
            billingCycle: "ONE_TIME",
            dataClassification: "INTERNAL",
            sanctioned: true,
            referenceUnitPrice: 4500.0,
            expenseType: "CAPEX",
            availableInternalQuantity: 3,
            activeQuotesCount: 3,
          },
          {
            id: 2,
            itemName: "Trello",
            category: "SAAS",
            capabilityKey: "task-management",
            billingCycle: "MONTHLY",
            dataClassification: "CONFIDENTIAL",
            sanctioned: false,
            referenceUnitPrice: null,
            expenseType: "OPEX",
            availableInternalQuantity: 0,
            activeQuotesCount: 0,
          },
        ]),
      }),
    );
    await page.route("**/api/suppliers*", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            id: 7,
            name: "Dell Oficial",
            status: "ACTIVE",
            infosecCertified: true,
            infosecExpiresAt: "2028-12-31",
            dpaSigned: true,
            infosecValid: true,
            quotesCount: 2,
          },
          {
            id: 9,
            name: "Fornecedor Bloqueado",
            status: "BLOCKED",
            infosecCertified: false,
            infosecExpiresAt: null,
            dpaSigned: false,
            infosecValid: false,
            quotesCount: 1,
          },
        ]),
      }),
    );
    await page.route("**/api/orders", (route) => {
      if (route.request().method() === "POST") {
        submittedPayload = route.request().postDataJSON();
        return route.fulfill({
          status: 201,
          contentType: "application/json",
          body: JSON.stringify({
            id: 88,
            requester: "joao",
            department: "TI",
            itemName: "Notebook Dell",
            quantity: 1,
            unitPrice: 4500,
            totalAmount: 4500,
            expenseType: "CAPEX",
            budgetState: "RESERVED",
            requiredApproverRole: "IT_MANAGER",
            status: "PENDING_APPROVAL",
            ruleTriggered: "MANAGER_APPROVAL_UP_TO_5000",
          }),
        });
      }
      return route.fulfill({ status: 200, contentType: "application/json", body: "[]" });
    });

    await page.goto("/#orders");
    await connectSession(page, SAMPLE_JWT);
    await page.click("#orders-manual-btn");

    await expect(page.locator("#direct-item-list option")).toHaveCount(2);
    const itemHint = page.locator("#direct-item-hint");
    await expect(itemHint).toBeHidden();
    await page.fill("#direct-item", "Notebook Dell");
    await expect(itemHint).toBeVisible();
    await expect(itemHint).toContainText("CAPEX");
    await expect(itemHint).toContainText("Estoque interno: 3");
    await expect(itemHint).toContainText("4.500,00");
    await expect(itemHint).toContainText("servidor");

    await page.fill("#direct-item", "Trello");
    await expect(itemHint).toContainText("Não homologado (Shadow IT)");
    await expect(itemHint).toHaveClass(/lookup-hint--danger/);
    await page.fill("#direct-item", "Notebook Dell");

    await page.locator("#manual-order-advanced summary").click();
    const supplierSelect = page.locator("#direct-supplier");
    const supplierHint = page.locator("#direct-supplier-hint");
    await expect(supplierHint).toBeHidden();
    await expect(supplierSelect).toContainText("Dell Oficial — Homologado · InfoSec OK · DPA OK");
    await expect(supplierSelect).toContainText("Fornecedor Bloqueado — Bloqueado · Sem InfoSec · Sem DPA");

    await supplierSelect.selectOption("9");
    await expect(supplierHint).toBeVisible();
    await expect(supplierHint).toHaveClass(/lookup-hint--danger/);

    await supplierSelect.selectOption("7");
    await expect(supplierHint).toBeVisible();
    await expect(supplierHint).not.toHaveClass(/lookup-hint--danger/);
    await expect(supplierHint).toContainText("Homologado");
    await expect(supplierHint).toContainText("InfoSec válido");
    await expect(supplierHint).toContainText("DPA assinado");

    await page.locator('#order-form button[type="submit"]').click();
    await expect.poll(() => submittedPayload?.supplierId).toBe(7);
    expect(submittedPayload.itemName).toBe("Notebook Dell");
    await expect(page.locator("#manual-order-dialog")).toBeHidden();
  });

  test("4. Agent order form sends Idempotency-Key to /api/agent/orders from #assistant and shows status with audit link", async ({
    page,
  }) => {
    let capturedKey = null;
    await page.route("**/api/agent/conversations*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/agent/orders/stream", (route) =>
      route.fulfill({ status: 501, contentType: "application/json", body: "{}" }),
    );
    await page.route("**/api/agent/orders", (route) => {
      capturedKey = route.request().headers()["idempotency-key"];
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          purchaseOrderId: 99,
          status: "REJECTED",
          expenseType: "OPEX",
          requiredApproverRole: null,
          ruleTriggered: "SHADOW_IT_UNSANCTIONED_TOOL",
          totalAmount: 0,
          promptTokens: 80,
          completionTokens: 40,
          estimatedCostUsd: 0.000066,
          justification: "Shadow IT detectado: use Jira Software.",
        }),
      });
    });

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);

    const agentForm = page.locator("#agent-order-form");
    await agentForm.locator('textarea[name="message"]').fill("Quero comprar Trello gratuito para o time");
    await agentForm.locator('button[type="submit"]').click();

    await expect(page.locator("#banner")).toHaveClass(/error/);
    await expect(page.locator("#banner")).toContainText("SHADOW_IT_UNSANCTIONED_TOOL");
    expect(capturedKey).toBeTruthy();
    const thread = page.locator("#agent-chat-thread");
    await expect(thread).toContainText("Shadow IT detectado: use Jira Software.");
    await expect(thread).toContainText("Rejeitado");
    await expect(thread.getByRole("link", { name: "Pedido #99" })).toHaveAttribute("href", "#audit?orderId=99");
  });

  test("5. Unauthorized UX shows guided 401 empty state across all 6 views without JWT", async ({ page }) => {
    await page.route("**/api/**", (route) =>
      route.fulfill({
        status: 401,
        contentType: "application/problem+json",
        body: JSON.stringify({ title: "Unauthorized", status: 401, detail: "Missing Bearer token" }),
      }),
    );

    for (const view of ["assistant", "orders", "approvals", "resources", "suppliers", "audit"]) {
      await page.goto(`/#${view}`);
      await expect(page.locator("body")).toContainText("Sessão necessária (401)");
      await expect(page.getByRole("link", { name: "Ir para login" }).first()).toBeVisible();
    }
  });

  test("6. 422 ProblemDetail preserves ruleTriggered in a persistent dismissible error banner", async ({ page }) => {
    await page.route("**/api/orders", async (route) => {
      if (route.request().method() === "POST") {
        return route.fulfill({
          status: 422,
          contentType: "application/problem+json",
          body: JSON.stringify({
            title: "Unprocessable Entity",
            status: 422,
            detail: "Ferramenta não homologada pela segurança.",
            ruleTriggered: "SHADOW_IT_UNSANCTIONED_TOOL",
          }),
        });
      }
      return route.fulfill({ status: 200, contentType: "application/json", body: "[]" });
    });

    await page.route("**/api/catalog*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/suppliers*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.goto("/#orders");
    await connectSession(page, SAMPLE_JWT);

    await page.click("#orders-manual-btn");
    const directForm = page.locator("#order-form");
    await directForm.locator('input[name="itemName"]').fill("Trello");
    await directForm.locator('input[name="quantity"]').fill("1");
    await directForm.locator('button[type="submit"]').click();

    await expect(page.locator("#manual-order-dialog")).toBeVisible();
    await expect(directForm.locator('input[name="itemName"]')).toHaveValue("Trello");
    await expect(page.locator("#manual-order-feedback")).toContainText("SHADOW_IT_UNSANCTIONED_TOOL");
    const banner = page.locator("#banner");
    await expect(banner).toBeVisible();
    await expect(banner).toHaveAttribute("role", "alert");
    await expect(banner).toHaveAttribute("aria-live", "assertive");
    await expect(banner).toHaveClass(/error/);
    await expect(banner).toContainText("Shadow IT: ferramenta não homologada");
    await expect(banner).toContainText("SHADOW_IT_UNSANCTIONED_TOOL");

    await page.keyboard.press("Escape");
    await expect(page.locator("#manual-order-dialog")).toBeHidden();
    await expect(banner).toContainText("SHADOW_IT_UNSANCTIONED_TOOL");
    await page.click("#banner-dismiss");
    await expect(banner).toHaveClass(/hidden/);
  });

  test("6b. Approvals master-detail inbox handles inline approval, SoD/role warnings, Hold TTL, shortcuts, and XSS safely", async ({
    page,
  }) => {
    const xssItem = '<img src=x onerror="window.__xss=1">Notebook';
    const holdExpiresAt = new Date(Date.now() + 12 * 3600 * 1000).toISOString();
    const expiredAt = new Date(Date.now() - 30 * 60 * 1000).toISOString();
    let dialogOpened = false;
    page.on("dialog", async (dialog) => {
      dialogOpened = true;
      await dialog.dismiss();
    });

    await page.route(/\/api\/orders(\?.*)?$/, (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            id: 77,
            itemName: xssItem,
            requester: "JOAO",
            department: "TI",
            quantity: 1,
            expenseType: "CAPEX",
            totalAmount: 4500,
            requiredApproverRole: "IT_DIRECTOR",
            ruleTriggered: "DIRECTOR_APPROVAL_UP_TO_25000",
            holdExpiresAt,
            status: "PENDING_APPROVAL",
          },
          {
            id: 78,
            itemName: "Monitor 27",
            requester: "ana",
            department: "TI",
            quantity: 2,
            expenseType: "OPEX",
            totalAmount: 2400,
            requiredApproverRole: "IT_MANAGER",
            ruleTriggered: "MANAGER_APPROVAL_UP_TO_5000",
            holdExpiresAt: expiredAt,
            status: "PENDING_APPROVAL",
          },
        ]),
      }),
    );
    await page.route("**/api/approvals/77/decision", (route) =>
      route.fulfill({
        status: 422,
        contentType: "application/problem+json",
        body: JSON.stringify({
          title: "Unprocessable Entity",
          status: 422,
          detail: "Autoaprovação não permitida.",
          ruleTriggered: "SOD_VIOLATION",
        }),
      }),
    );

    await page.goto("/#approvals");
    await connectSession(page, SAMPLE_JWT);

    await expect(page.locator("#approvals-badge")).toBeVisible();
    await expect(page.locator("#approvals-badge")).toHaveText("2");
    await expect(page.locator("body")).toContainText("Diretor de TI");
    await expect(page.locator("body")).toContainText("Aguardando aprovação");
    await expect(page.locator("body")).toContainText("CAPEX");
    await expect(page.locator("body")).toContainText("Hold expira em");
    await expect(page.locator("body")).toContainText("Expira em");
    await expect(page.locator("body")).toContainText("Aviso prévio de SoD");
    await expect(page.locator("body")).toContainText("Aviso prévio de alçada");
    expect(await page.evaluate(() => Boolean(window.__xss))).toBe(false);

    // Inline approval without window.prompt()
    await page.getByRole("button", { name: "Aprovar" }).click();
    await expect(page.locator("#inline-approve-reason")).toBeVisible();
    await page.getByRole("button", { name: "Confirmar aprovação" }).click();
    expect(dialogOpened).toBe(false);

    const banner = page.locator("#banner");
    await expect(banner).toBeVisible();
    await expect(banner).toHaveAttribute("role", "alert");
    await expect(banner).toContainText("SOD_VIOLATION");
    await page.click("#banner-dismiss");

    // Cancel approval box, verify modifier combos do not hijack browser shortcuts
    await page.keyboard.press("Escape");
    await expect(page.locator("#inline-approve-reason")).toBeHidden();
    await page.keyboard.press("Control+a");
    await expect(page.locator("#inline-approve-reason")).toBeHidden();
    await page.keyboard.press("Control+r");
    await expect(page.locator("#inline-reject-reason")).toBeHidden();

    // Keyboard shortcuts J/K, ArrowDown/ArrowUp, A, R, Esc and expired hold callout
    await page.keyboard.press("j");
    await expect(page.locator(".detail-title")).toContainText("Monitor 27");
    await expect(page.locator("body")).toContainText("Reserva expirada");
    await expect(page.locator("body")).toContainText("retornará erro 409");
    await page.keyboard.press("k");
    await expect(page.locator(".detail-title")).toContainText("Notebook");
    await page.keyboard.press("ArrowDown");
    await expect(page.locator(".detail-title")).toContainText("Monitor 27");
    await page.keyboard.press("ArrowUp");
    await expect(page.locator(".detail-title")).toContainText("Notebook");

    await page.keyboard.press("a");
    await expect(page.locator("#inline-approve-reason")).toBeVisible();
    await page.keyboard.press("Escape");
    await expect(page.locator("#inline-approve-reason")).toBeHidden();

    // Typing j/k inside textarea must not change selected order
    await page.keyboard.press("r");
    await expect(page.locator("#inline-reject-reason")).toBeVisible();
    await page.locator("#inline-reject-reason").fill("jk motivo");
    await expect(page.locator(".detail-title")).toContainText("Notebook");
    await page.keyboard.press("Escape");
    await expect(page.locator("#inline-reject-reason")).toBeHidden();

    // Shortcuts must be ignored while any <dialog[open]> (#session-dialog) is open
    await expect(page.locator(".inbox-sticky-bar")).toBeVisible();
    await page.click("#session-chip");
    await expect(page.locator("#session-dialog")).toBeVisible();
    await page.keyboard.press("j");
    await page.keyboard.press("a");
    await expect(page.locator(".detail-title")).toContainText("Notebook");
    await expect(page.locator("#inline-approve-reason")).toHaveCount(0);
    await page.click("#session-close-btn");
  });

  test("6c. Approvals inline rejection validates reason, submits quick chip, updates badge, and reaches empty state", async ({
    page,
  }) => {
    let orders = [
      {
        id: 78,
        itemName: "Monitor 27",
        requester: "ana",
        department: "TI",
        quantity: 2,
        expenseType: "OPEX",
        totalAmount: 2400,
        requiredApproverRole: "IT_MANAGER",
        ruleTriggered: "MANAGER_APPROVAL_UP_TO_5000",
        holdExpiresAt: new Date(Date.now() + 2 * 3600 * 1000).toISOString(),
        status: "PENDING_APPROVAL",
      },
      {
        id: 79,
        itemName: "Headset USB",
        requester: "carlos",
        department: "TI",
        quantity: 3,
        expenseType: "OPEX",
        totalAmount: 900,
        requiredApproverRole: "IT_MANAGER",
        ruleTriggered: "MANAGER_APPROVAL_UP_TO_5000",
        holdExpiresAt: null,
        status: "PENDING_APPROVAL",
      },
    ];
    const submittedDecisions = [];

    await page.route(/\/api\/orders(\?.*)?$/, (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify(orders),
      }),
    );
    await page.route("**/api/approvals/*/decision", async (route) => {
      const id = Number(route.request().url().split("/approvals/")[1].split("/")[0]);
      const payload = route.request().postDataJSON();
      submittedDecisions.push({ id, payload });
      orders = orders.filter((o) => o.id !== id);
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({ id, status: payload.approved ? "APPROVED" : "REJECTED" }),
      });
    });

    await page.goto("/#approvals");
    await connectSession(page, SAMPLE_JWT);
    await expect(page.locator("#approvals-badge")).toHaveText("2");

    await page.getByRole("button", { name: "Rejeitar" }).click();
    await page.getByRole("button", { name: "Confirmar rejeição" }).click();
    await expect(page.locator(".inline-error")).toContainText("Informe ou selecione um motivo");
    await expect(page.locator("#inline-reject-reason")).toBeFocused();

    await page.getByRole("button", { name: "Fora do orçamento" }).click();
    await expect(page.locator("#inline-reject-reason")).toHaveValue("Fora do orçamento");
    await expect(page.locator("#inline-reject-reason")).toBeFocused();
    await page.getByRole("button", { name: "Confirmar rejeição" }).click();

    expect(submittedDecisions[0]).toEqual({ id: 78, payload: { approved: false, reason: "Fora do orçamento" } });
    await expect(page.locator("#approvals-badge")).toHaveText("1");
    await expect(page.locator(".detail-title")).toContainText("Headset USB");

    await page.getByRole("button", { name: "Aprovar" }).click();
    await page.getByRole("button", { name: "Confirmar aprovação" }).click();
    await expect(page.locator("#approvals-badge")).toHaveClass(/hidden/);
    await expect(page.locator("body")).toContainText("Fila limpa");
  });

  test("6d. Approvals view keeps 403 and 409 errors visible until dismissed", async ({ page }) => {
    let attempt = 0;
    await page.route(/\/api\/orders(\?.*)?$/, (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            id: 80,
            itemName: "Switch PoE",
            requester: "maria",
            department: "TI",
            quantity: 1,
            expenseType: "CAPEX",
            totalAmount: 8000,
            requiredApproverRole: "IT_DIRECTOR",
            ruleTriggered: "DIRECTOR_APPROVAL_UP_TO_25000",
            holdExpiresAt: new Date(Date.now() + 3600 * 1000).toISOString(),
            status: "PENDING_APPROVAL",
          },
        ]),
      }),
    );
    await page.route("**/api/approvals/80/decision", (route) => {
      attempt += 1;
      if (attempt === 1) {
        return route.fulfill({
          status: 403,
          contentType: "application/problem+json",
          body: JSON.stringify({ status: 403, detail: "Acesso negado para aprovação." }),
        });
      }
      return route.fulfill({
        status: 409,
        contentType: "application/problem+json",
        body: JSON.stringify({ status: 409, detail: "Reserva de orçamento expirada." }),
      });
    });

    await page.goto("/#approvals");
    await connectSession(page, SAMPLE_JWT);
    await page.getByRole("button", { name: "Aprovar" }).click();
    await page.getByRole("button", { name: "Confirmar aprovação" }).click();

    const banner = page.locator("#banner");
    await expect(banner).toBeVisible();
    await expect(banner).toHaveAttribute("role", "alert");
    await expect(banner).toContainText("Acesso negado para aprovação.");
    await page.click("#banner-dismiss");

    await page.getByRole("button", { name: "Confirmar aprovação" }).click();
    await expect(banner).toBeVisible();
    await expect(banner).toContainText("Reserva de orçamento expirada.");
  });

  test("7. Resources dashboard shows hero KPIs, CAPEX/OPEX segmented bars with traffic light colors, RN-03 callout, refresh, and partial failure", async ({
    page,
  }) => {
    let budgetsUrl = "";
    let budgetsCalls = 0;
    await page.route("**/api/budgets*", (route) => {
      budgetsUrl = route.request().url();
      budgetsCalls += 1;
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            department: "TI",
            expenseType: "OPEX",
            totalBudget: 100000,
            availableBudget: 60000,
            reservedBudget: 10000,
            spentBudget: 30000,
          },
          {
            department: "TI",
            expenseType: "SOFTWARE",
            totalBudget: 100000,
            availableBudget: 20000,
            reservedBudget: 10000,
            spentBudget: 70000,
          },
          {
            department: "TI",
            expenseType: "CAPEX",
            totalBudget: 100000,
            availableBudget: 9600,
            reservedBudget: 10400,
            spentBudget: 80000,
          },
        ]),
      });
    });
    await page.route("**/api/orders", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          { id: 1, status: "PENDING_APPROVAL" },
          { id: 2, status: "PENDING_APPROVAL" },
          { id: 3, status: "REJECTED" },
        ]),
      }),
    );
    await page.route("**/api/inventory", (route) =>
      route.fulfill({ status: 500, contentType: "application/json", body: '{"detail":"DB error"}' }),
    );

    await page.goto("/#resources");
    await connectSession(page, SAMPLE_JWT);
    await expect.poll(() => budgetsUrl).toContain("department=TI");

    // Hero KPIs above the fold
    await expect(page.locator('[data-kpi="available-budget"]')).toContainText("89.600,00");
    await expect(page.locator('[data-kpi="reserved-budget"]')).toContainText("30.400,00");
    await expect(page.locator('[data-kpi="pending-orders"]')).toHaveText("2");
    await expect(page.locator('[data-kpi="exception-orders"]')).toHaveText("1");

    // Separate budget cards covering green (<75%), amber (75-90%), and raw red (>90%, incl. 90.4%)
    const opexCard = page.locator('.budget-card[data-expense-type="OPEX"]');
    const softwareCard = page.locator('.budget-card[data-expense-type="SOFTWARE"]');
    const capexCard = page.locator('.budget-card[data-expense-type="CAPEX"]');
    await expect(opexCard).toContainText("40%");
    await expect(opexCard).toContainText("Saudável");
    await expect(opexCard.locator(".seg-spent")).toHaveClass(/util--ok/);
    await expect(softwareCard).toContainText("80%");
    await expect(softwareCard).toContainText("Atenção");
    await expect(softwareCard.locator(".seg-spent")).toHaveClass(/util--warn/);
    await expect(capexCard).toContainText("90%");
    await expect(capexCard).toContainText("Crítico");
    await expect(capexCard.locator(".seg-spent")).toHaveClass(/util--danger/);

    // RN-03 technical jargon is hidden by default and revealed on demand via policy dialog
    await expect(page.locator("#resources-policy-btn")).toBeVisible();
    const policyDialog = page.locator("#resources-policy-dialog");
    await expect(policyDialog).toBeHidden();
    const visibleText = await page.locator("main").innerText();
    expect(visibleText).not.toContain("RN-03");
    expect(visibleText).not.toContain("INTERNAL_STOCK_OR_LICENSE_AVAILABLE");
    await page.click("#resources-policy-btn");
    await expect(policyDialog).toBeVisible();
    await expect(policyDialog).toContainText("RN-03");
    await expect(policyDialog).toContainText("HARDWARE_STOCK");
    await expect(policyDialog).toContainText("SAAS_LICENSE_POOL");
    await expect(policyDialog).toContainText("INTERNAL_STOCK_OR_LICENSE_AVAILABLE");
    await page.keyboard.press("Escape");
    await expect(policyDialog).toBeHidden();
    await expect(page.locator("body")).toContainText("DB error");

    // Refresh button reloads budgets
    const callsBefore = budgetsCalls;
    await page.getByRole("button", { name: "Atualizar" }).first().click();
    await expect.poll(() => budgetsCalls).toBeGreaterThan(callsBefore);
  });

  test("8. Audit view supports deep-link #audit?orderId=10, combined filters, expandable XSS-safe justification, actor badges, and aggregated KPIs", async ({
    page,
  }) => {
    let filteredCalled = false;
    let shouldFail = false;
    const xssJustification = '<img src=x onerror="window.__xssAudit=1">Dentro da alçada automática.';
    const sampleLogs = [
      {
        id: 1,
        purchaseOrderId: 10,
        requester: "joao",
        supplierId: 7,
        decision: "APPROVED",
        ruleTriggered: "AUTO_APPROVAL_UP_TO_500",
        agentJustification: xssJustification,
        promptTokens: 50,
        completionTokens: 30,
        estimatedCostUsd: 0.000123,
        createdAt: "2026-12-28T11:30:00Z",
      },
      {
        id: 2,
        purchaseOrderId: 11,
        requester: "maria",
        supplierId: null,
        decision: "REJECTED",
        ruleTriggered: "HUMAN_REJECTED",
        agentJustification: "Acima da prioridade do trimestre.",
        promptTokens: 0,
        completionTokens: 0,
        estimatedCostUsd: 0,
        createdAt: "2026-12-28T12:00:00Z",
      },
      {
        id: 3,
        purchaseOrderId: 12,
        requester: "system",
        supplierId: null,
        decision: "EXPIRED",
        ruleTriggered: "BUDGET_HOLD_EXPIRED",
        agentJustification: "TTL vencido.",
        promptTokens: 10,
        completionTokens: 10,
        estimatedCostUsd: 0.00005,
        createdAt: "2026-12-28T13:00:00Z",
      },
      {
        id: 4,
        purchaseOrderId: 13,
        requester: "joao",
        supplierId: null,
        decision: "APPROVAL_DENIED",
        ruleTriggered: "SOD_VIOLATION",
        agentJustification: "Autoaprovação bloqueada.",
        promptTokens: 0,
        completionTokens: 0,
        estimatedCostUsd: 0,
        createdAt: "2026-12-28T14:00:00Z",
      },
    ];

    await page.route("**/api/audit", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify(sampleLogs),
      }),
    );
    await page.route("**/api/audit/orders/10", (route) => {
      filteredCalled = true;
      if (shouldFail) {
        return route.fulfill({
          status: 500,
          contentType: "application/json",
          body: '{"detail":"Audit unavailable"}',
        });
      }
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([sampleLogs[0]]),
      });
    });

    await page.goto("/#audit");
    await expect(page.locator('[data-kpi="audit-count"]')).toHaveText("4");
    await expect(page.locator('[data-kpi="audit-tokens"]')).toHaveText("100");
    await expect(page.locator('[data-kpi="audit-cost"]')).toContainText("$0.000173");
    await expect(page.locator("table")).toContainText("Automático");
    await expect(page.locator("table")).toContainText("Humano");
    await expect(page.locator("table")).toContainText("Expirado");
    await expect(page.locator("table")).toContainText("Negado");
    await expect(page.locator("table")).toContainText("#7");

    // Expandable justification safely renders without executing XSS
    await page.locator("details.justification-details summary").first().click();
    await expect(page.locator("details.justification-details").first()).toContainText("Dentro da alçada automática.");
    expect(await page.evaluate(() => Boolean(window.__xssAudit))).toBe(false);

    // Clicking a ledger row opens #audit-drawer with XSS-safe justification and technical metadata
    const firstLedgerRow = page.locator("table tbody tr.ledger-row").first();
    await firstLedgerRow.locator("td").nth(2).click();
    const auditDrawer = page.locator("#audit-drawer");
    await expect(auditDrawer).toBeVisible();
    await expect(auditDrawer).toContainText("Dentro da alçada automática.");
    await expect(auditDrawer).toContainText("AUTO_APPROVAL_UP_TO_500");
    await expect(auditDrawer).toContainText("$0.000123");
    await expect(auditDrawer.locator("img")).toHaveCount(0);
    expect(await page.evaluate(() => Boolean(window.__xssAudit))).toBe(false);
    await page.keyboard.press("Escape");
    await expect(auditDrawer).toBeHidden();

    // Combined decision + rule filters active simultaneously update aggregated KPIs
    await page.selectOption("#audit-decision-filter", "HUMAN");
    await page.selectOption("#audit-rule-filter", "HUMAN_REJECTED");
    await expect(page.locator('[data-kpi="audit-count"]')).toHaveText("1");
    await expect(page.locator('[data-kpi="audit-tokens"]')).toHaveText("0");
    await expect(page.locator("table")).toContainText("HUMAN_REJECTED");

    await page.selectOption("#audit-rule-filter", "BUDGET_HOLD_EXPIRED");
    await expect(page.locator('[data-kpi="audit-count"]')).toHaveText("0");

    await page.selectOption("#audit-decision-filter", "");
    await expect(page.locator('[data-kpi="audit-count"]')).toHaveText("1");
    await expect(page.locator("table")).toContainText("#12");
    await page.selectOption("#audit-rule-filter", "");

    // Order ID validation and submit
    await page.fill('input[placeholder="Filtrar por ID do pedido"]', "1e2");
    await page.getByRole("button", { name: "Filtrar" }).click();
    expect(filteredCalled).toBe(false);
    await expect(page.locator("#banner")).toContainText("inteiro positivo");
    await page.click("#banner-dismiss");

    await page.fill('input[placeholder="Filtrar por ID do pedido"]', "10");
    await page.locator('input[placeholder="Filtrar por ID do pedido"]').press("Enter");
    expect(filteredCalled).toBe(true);
    await expect(page.locator('[data-kpi="audit-count"]')).toHaveText("1");
    await expect(page.locator('[data-kpi="audit-tokens"]')).toHaveText("80");

    shouldFail = true;
    await page.getByRole("button", { name: "Filtrar" }).click();
    await expect(page.locator("body")).toContainText("Audit unavailable");
    await expect(page.locator('input[placeholder="Filtrar por ID do pedido"]')).toBeVisible();

    await page.getByRole("button", { name: "Limpar" }).click();
    await expect(page.locator('input[placeholder="Filtrar por ID do pedido"]')).toHaveValue("");

    // Direct deep-link #audit?orderId=10 auto-filters on load
    shouldFail = false;
    filteredCalled = false;
    await page.goto("/#audit?orderId=10");
    await expect.poll(() => filteredCalled).toBe(true);
    await expect(page.locator('input[placeholder="Filtrar por ID do pedido"]')).toHaveValue("10");
    await expect(page.locator('[data-kpi="audit-count"]')).toHaveText("1");

    // Clicking active Auditoria tab clears ?orderId query parameter
    await page.click('.nav-btn[data-view="audit"]');
    await expect(page).toHaveURL(/#audit$/);
    await expect(page.locator('input[placeholder="Filtrar por ID do pedido"]')).toHaveValue("");
  });

  test("9. Domain dictionary maps all real BudgetState and backend ruleTriggered codes to PT-BR", async ({ page }) => {
    await page.route("**/api/audit", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            id: 1,
            purchaseOrderId: 11,
            decision: "EXPIRED",
            ruleTriggered: "BUDGET_HOLD_EXPIRED",
            promptTokens: 0,
            completionTokens: 0,
            estimatedCostUsd: 0,
          },
          {
            id: 2,
            purchaseOrderId: 12,
            decision: "APPROVED",
            ruleTriggered: "HUMAN_APPROVED",
            promptTokens: 0,
            completionTokens: 0,
            estimatedCostUsd: 0,
          },
          {
            id: 3,
            purchaseOrderId: 13,
            decision: "REJECTED",
            ruleTriggered: "HUMAN_REJECTED",
            promptTokens: 0,
            completionTokens: 0,
            estimatedCostUsd: 0,
          },
          {
            id: 4,
            purchaseOrderId: 14,
            decision: "APPROVAL_DENIED",
            ruleTriggered: "APPROVAL_DENIED",
            promptTokens: 0,
            completionTokens: 0,
            estimatedCostUsd: 0,
          },
          {
            id: 5,
            purchaseOrderId: 15,
            decision: "APPROVED",
            ruleTriggered: "AGENT_EXECUTION",
            promptTokens: 10,
            completionTokens: 10,
            estimatedCostUsd: 0.0001,
          },
          {
            id: 6,
            purchaseOrderId: 16,
            decision: "REJECTED",
            ruleTriggered: "AGENT_REJECTED",
            promptTokens: 10,
            completionTokens: 10,
            estimatedCostUsd: 0.0001,
          },
          {
            id: 7,
            purchaseOrderId: 17,
            decision: "NEEDS_CLARIFICATION",
            ruleTriggered: "NEEDS_CLARIFICATION",
            promptTokens: 10,
            completionTokens: 10,
            estimatedCostUsd: 0.0001,
          },
          {
            id: 8,
            purchaseOrderId: 18,
            decision: "APPROVED",
            ruleTriggered: "IDEMPOTENT_REPLAY",
            promptTokens: 0,
            completionTokens: 0,
            estimatedCostUsd: 0,
          },
        ]),
      }),
    );

    await page.goto("/#audit");
    await expect(page.locator("body")).toContainText("Reserva de orçamento expirada");
    await expect(page.locator("body")).toContainText("Aprovado manualmente");
    await expect(page.locator("body")).toContainText("Rejeitado manualmente");
    await expect(page.locator("body")).toContainText("Aprovação negada");
    await expect(page.locator("body")).toContainText("Decisão processada pelo agente");
    await expect(page.locator("body")).toContainText("Rejeitado pelo agente");
    await expect(page.locator("body")).toContainText("Esclarecimento necessário");
    await expect(page.locator("body")).toContainText("Requisição idempotente reutilizada");

    const budgetStates = await page.evaluate(async () => {
      const mod = await import("/js/domain.js");
      return {
        NONE: mod.describeBudgetState("NONE"),
        RESERVED: mod.describeBudgetState("RESERVED"),
        DEBITED: mod.describeBudgetState("DEBITED"),
        RELEASED: mod.describeBudgetState("RELEASED"),
      };
    });
    expect(budgetStates.NONE.label).toBe("Sem reserva");
    expect(budgetStates.RESERVED.label).toBe("Reservado");
    expect(budgetStates.DEBITED.label).toBe("Debitado");
    expect(budgetStates.RELEASED.label).toBe("Liberado");
  });

  test("10. Suppliers & Catalog master-detail UI lets IT_DIRECTOR manage suppliers, catalog, compliance, and quotes safely", async ({
    page,
  }) => {
    const DIRECTOR_JWT = makeJwt({
      sub: "diretor",
      roles: ["ROLE_IT_DIRECTOR"],
      department_id: "TI",
      exp: Math.floor(Date.now() / 1000) + 3600,
    });
    const xssSupplier = '<img src=x onerror="window.__xssSup=1">Acme Cloud';
    let suppliers = [
      {
        id: 1,
        name: xssSupplier,
        status: "ACTIVE",
        infosecCertified: true,
        infosecExpiresAt: "2028-12-31",
        dpaSigned: false,
        infosecValid: true,
        quotesCount: 1,
      },
    ];
    let catalog = [
      {
        id: 10,
        itemName: "CRM PII",
        category: "SAAS",
        billingCycle: "MONTHLY",
        dataClassification: "RESTRICTED_PII",
        sanctioned: true,
      },
      {
        id: 11,
        itemName: "Monitor 27",
        category: "PERIPHERAL",
        billingCycle: "ONE_TIME",
        dataClassification: "PUBLIC",
        sanctioned: true,
      },
    ];
    const quotesBySupplier = {
      1: [
        {
          id: 100,
          supplierId: 1,
          catalogItemId: 10,
          itemName: "CRM PII",
          category: "SAAS",
          billingCycle: "MONTHLY",
          dataClassification: "RESTRICTED_PII",
          sanctioned: true,
          unitPrice: 250.0,
          annualTcv: 3000.0,
          deliveryDays: 5,
          infosecEligible: false,
        },
      ],
    };

    await page.route("**/api/suppliers", async (route) => {
      if (route.request().method() === "POST") {
        const body = route.request().postDataJSON();
        if (String(body.name || "").toLowerCase() === "duplicado") {
          return route.fulfill({
            status: 409,
            contentType: "application/problem+json",
            body: JSON.stringify({ status: 409, detail: "Ja existe fornecedor cadastrado com o nome: Duplicado" }),
          });
        }
        const created = {
          id: 2,
          name: body.name,
          status: body.status,
          infosecCertified: body.infosecCertified,
          infosecExpiresAt: body.infosecExpiresAt,
          dpaSigned: body.dpaSigned,
          infosecValid: Boolean(body.infosecCertified && body.infosecExpiresAt),
          quotesCount: 0,
        };
        suppliers = [...suppliers, created];
        quotesBySupplier[2] = [];
        return route.fulfill({ status: 201, contentType: "application/json", body: JSON.stringify(created) });
      }
      return route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify(suppliers) });
    });

    await page.route("**/api/suppliers/*/quotes/*", async (route) => {
      const parts = route.request().url().split("/suppliers/")[1].split("/quotes/");
      const supId = Number(parts[0]);
      const qId = Number(parts[1]);
      const body = route.request().postDataJSON();
      quotesBySupplier[supId] = quotesBySupplier[supId].map((q) =>
        q.id === qId
          ? { ...q, unitPrice: body.unitPrice, deliveryDays: body.deliveryDays, annualTcv: body.unitPrice * 12 }
          : q,
      );
      const updated = quotesBySupplier[supId].find((q) => q.id === qId);
      return route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify(updated) });
    });

    await page.route("**/api/suppliers/*/quotes", async (route) => {
      const supId = Number(route.request().url().split("/suppliers/")[1].split("/quotes")[0]);
      if (route.request().method() === "POST") {
        const body = route.request().postDataJSON();
        const item = catalog.find((c) => c.id === body.catalogItemId);
        const created = {
          id: 101,
          supplierId: supId,
          catalogItemId: item.id,
          itemName: item.itemName,
          category: item.category,
          billingCycle: item.billingCycle,
          dataClassification: item.dataClassification,
          sanctioned: item.sanctioned,
          unitPrice: body.unitPrice,
          annualTcv: body.unitPrice,
          deliveryDays: body.deliveryDays,
          infosecEligible: true,
        };
        quotesBySupplier[supId] = [...(quotesBySupplier[supId] || []), created];
        suppliers = suppliers.map((s) => (s.id === supId ? { ...s, quotesCount: quotesBySupplier[supId].length } : s));
        return route.fulfill({ status: 201, contentType: "application/json", body: JSON.stringify(created) });
      }
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify(quotesBySupplier[supId] || []),
      });
    });

    await page.route("**/api/suppliers/1", async (route) => {
      const body = route.request().postDataJSON();
      suppliers = suppliers.map((s) => (s.id === 1 ? { ...s, ...body } : s));
      quotesBySupplier[1] = quotesBySupplier[1].map((q) => ({ ...q, infosecEligible: Boolean(body.dpaSigned) }));
      return route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify(suppliers[0]) });
    });

    await page.route("**/api/catalog", async (route) => {
      if (route.request().method() === "POST") {
        const body = route.request().postDataJSON();
        const created = { id: 12, ...body };
        catalog = [...catalog, created];
        return route.fulfill({ status: 201, contentType: "application/json", body: JSON.stringify(created) });
      }
      return route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify(catalog) });
    });

    await page.goto("/#suppliers");
    await connectSession(page, DIRECTOR_JWT);

    await expect(page.locator("#suppliers-view")).toContainText("Acme Cloud");
    await expect(page.locator("#suppliers-view")).toContainText("3.000,00");
    await expect(page.locator("#suppliers-view")).toContainText("Inelegível InfoSec");
    const hasStrayNullText = await page.locator("#suppliers-view").evaluate((root) => {
      for (const node of root.childNodes) {
        if (node.nodeType === Node.TEXT_NODE && node.textContent.trim() === "null") return true;
      }
      return false;
    });
    expect(hasStrayNullText).toBe(false);
    expect(await page.evaluate(() => Boolean(window.__xssSup))).toBe(false);

    // Update compliance DPA -> signed (via modal)
    await page.getByRole("button", { name: "Editar conformidade" }).click();
    await expect(page.locator("#supplier-compliance-dialog")).toBeVisible();
    await page.locator("#edit-supplier-dpa").check();
    await page.getByRole("button", { name: "Atualizar conformidade" }).click();
    await expect(page.locator("#supplier-compliance-dialog")).toBeHidden();
    await expect(page.locator("#suppliers-view")).toContainText("Elegível");

    // Link a new quote (via modal)
    await page.getByRole("button", { name: "+ Vincular cotação" }).click();
    await expect(page.locator("#quote-create-dialog")).toBeVisible();
    await page.selectOption("#new-quote-item", "11");
    await page.fill("#new-quote-price", "1200");
    await page.fill("#new-quote-days", "3");
    await page.locator('#new-quote-form button[type="submit"]').click();
    await expect(page.locator("#quote-create-dialog")).toBeHidden();
    await expect(page.locator("#suppliers-view")).toContainText("Monitor 27");

    // Create new catalog item (via modal)
    await page.getByRole("button", { name: "+ Novo item de catálogo" }).click();
    await expect(page.locator("#catalog-create-dialog")).toBeVisible();
    await page.fill("#new-catalog-name", "Figma Pro");
    await page.fill("#new-catalog-capability", "ui-design");
    await page.getByRole("button", { name: "Salvar item de catálogo" }).click();
    await expect(page.locator("#catalog-create-dialog")).toBeHidden();
    await expect(page.locator("#banner")).toContainText("Figma Pro");

    // Inline quote edit validates blank values and persists valid update
    await page.getByRole("button", { name: "Editar", exact: true }).first().click();
    const editDaysInput = page.getByLabel("Prazo em dias de CRM PII");
    await editDaysInput.fill("");
    await page.getByRole("button", { name: "Salvar" }).click();
    await expect(page.locator("#banner")).toHaveClass(/error/);
    await expect(page.locator("#banner")).toContainText("prazo de entrega inteiro");
    await page.click("#banner-dismiss");

    await page.getByLabel("Preço unitário de CRM PII").fill("300");
    await editDaysInput.fill("2");
    await page.getByRole("button", { name: "Salvar" }).click();
    await expect(page.locator("#suppliers-view")).toContainText("3.600,00");
    await expect(page.locator("#suppliers-view")).toContainText("2 dias");
    await expect(page.locator("#suppliers-view")).not.toContainText("dia(s)");

    // Create new supplier -> test 409 persistent error banner first, then succeed
    await page.getByRole("button", { name: "+ Novo fornecedor" }).click();
    await expect(page.locator("#supplier-create-dialog")).toBeVisible();
    await page.fill("#new-supplier-name", "Duplicado");
    await page.getByRole("button", { name: "Salvar fornecedor" }).click();
    await expect(page.locator("#supplier-create-dialog .modal-inline-feedback")).toBeVisible();
    await expect(page.locator("#supplier-create-dialog .modal-inline-feedback")).toHaveAttribute("role", "alert");
    await expect(page.locator("#supplier-create-dialog .modal-inline-feedback")).toContainText(
      "Ja existe fornecedor cadastrado",
    );
    await expect(page.locator("#banner")).toHaveAttribute("role", "alert");
    await expect(page.locator("#banner")).toContainText("Ja existe fornecedor cadastrado");
    await page.keyboard.press("Escape");
    await page.click("#banner-dismiss");

    await page.getByRole("button", { name: "+ Novo fornecedor" }).click();
    await page.fill("#new-supplier-name", "Dell Brasil");
    await page.fill("#new-supplier-expires", "2028-12-31");
    await page.getByRole("button", { name: "Salvar fornecedor" }).click();
    await expect(page.locator("#supplier-create-dialog")).toBeHidden();
    await expect(page.locator(".detail-title")).toContainText("Dell Brasil");
    await expect(page.locator("#suppliers-view")).toContainText("Nenhuma cotação vinculada");

    // Switch back to Acme Cloud and confirm listbox option role + quotes load
    await page.getByRole("option", { name: /Acme Cloud/ }).click();
    await expect(page.locator(".detail-title")).toContainText("Acme Cloud");
    await expect(page.locator("#suppliers-view")).toContainText("CRM PII");
  });

  test("10b. Suppliers & Catalog hides mutation controls for ROLE_IT_COORDINATOR (UX) with read-only guidance", async ({
    page,
  }) => {
    const COORD_JWT = makeJwt({
      sub: "coord-alice",
      roles: ["ROLE_IT_COORDINATOR"],
      department_id: "TI",
      exp: Math.floor(Date.now() / 1000) + 3600,
    });
    await page.route("**/api/suppliers", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            id: 1,
            name: "Dell Oficial",
            status: "ACTIVE",
            infosecCertified: true,
            infosecExpiresAt: "2028-12-31",
            dpaSigned: true,
            infosecValid: true,
            quotesCount: 1,
          },
        ]),
      }),
    );
    await page.route("**/api/catalog", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/suppliers/1/quotes", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            id: 50,
            supplierId: 1,
            catalogItemId: 1,
            itemName: "Notebook Dell",
            category: "HARDWARE",
            billingCycle: "ONE_TIME",
            dataClassification: "INTERNAL",
            sanctioned: true,
            unitPrice: 4500,
            annualTcv: 4500,
            deliveryDays: 5,
            infosecEligible: true,
          },
        ]),
      }),
    );

    await page.goto("/#suppliers");
    await connectSession(page, COORD_JWT);

    await expect(page.locator("#suppliers-view")).toContainText("Modo consulta");
    await expect(page.locator("#suppliers-view")).toContainText("Notebook Dell");
    await expect(page.getByRole("button", { name: "Novo fornecedor" })).toHaveCount(0);
    await expect(page.getByRole("button", { name: "Novo item de catálogo" })).toHaveCount(0);
    await expect(page.locator("#supplier-compliance-form")).toHaveCount(0);
    await expect(page.locator("#new-quote-form")).toHaveCount(0);
    await expect(page.getByRole("button", { name: "Editar" })).toHaveCount(0);
  });

  test("21. PROCU-33 Jornada A: multi-turn chat with quickReplies sends same conversationId and fresh Idempotency-Key", async ({
    page,
  }) => {
    const captured = [];
    const convId = "11111111-1111-4111-8111-111111111111";

    await page.route("**/api/orders", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/catalog", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/suppliers", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/agent/orders", async (route) => {
      const body = JSON.parse(route.request().postData() || "{}");
      const key = route.request().headers()["idempotency-key"];
      captured.push({ body, key });

      if (captured.length === 1) {
        return route.fulfill({
          status: 200,
          contentType: "application/json",
          body: JSON.stringify({
            idempotencyKey: key,
            conversationId: convId,
            responseMode: "CLARIFICATION",
            purchaseOrderId: null,
            status: "NEEDS_CLARIFICATION",
            ruleTriggered: "NEEDS_CLARIFICATION",
            justification: "Quantas unidades de Monitor 27 você precisa?",
            quickReplies: [
              { label: "1 unidade", message: "1 unidade" },
              { label: "2 unidades", message: "2 unidades" },
              { label: "3 unidades", message: "3 unidades" },
            ],
            catalogOptions: [],
            orderSummaries: [],
            budgetSummaries: [],
            promptTokens: 40,
            completionTokens: 20,
            estimatedCostUsd: 0.00001,
          }),
        });
      }

      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          idempotencyKey: key,
          conversationId: convId,
          responseMode: "TRANSACTION",
          purchaseOrderId: 101,
          status: "PENDING_APPROVAL",
          expenseType: "CAPEX",
          totalAmount: 3200.0,
          requiredApproverRole: "IT_MANAGER",
          ruleTriggered: "MANAGER_APPROVAL_UP_TO_5000",
          beneficiaryTeam: "Engenharia",
          justification: "Pedido criado para 2 monitores.",
          quickReplies: [],
          catalogOptions: [],
          orderSummaries: [],
          budgetSummaries: [],
          promptTokens: 60,
          completionTokens: 30,
          estimatedCostUsd: 0.00002,
        }),
      });
    });

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);

    await page.fill("#agent-message", "Quero comprar monitor 27");
    await page.click('#agent-order-form button[type="submit"]');

    const thread = page.locator("#agent-chat-thread");
    await expect(thread).toHaveAttribute("aria-live", "polite");
    await expect(thread).toContainText("Quero comprar monitor 27");
    await expect(thread).toContainText("Quantas unidades de Monitor 27 você precisa?");
    await expect(page.locator("#agent-artifact-pane")).toBeHidden();

    const chip = thread.getByRole("button", { name: "2 unidades" });
    await expect(chip).toBeVisible();
    await chip.click();

    await expect(thread).toContainText("2 unidades");
    await expect(thread).toContainText("Pedido criado para 2 monitores.");
    await expect(thread).toContainText("Pedido #101");
    await expect(thread).toContainText("Engenharia");

    expect(captured).toHaveLength(2);
    expect(captured[0].body.conversationId ?? null).toBeNull();
    expect(captured[1].body.conversationId).toBe(convId);
    expect(captured[1].body.message).toBe("2 unidades");
    expect(captured[0].key).toBeTruthy();
    expect(captured[1].key).toBeTruthy();
    expect(captured[1].key).not.toBe(captured[0].key);
  });

  test("22. PROCU-33 Jornada B & C: QUERY mode renders Consulta badge and structured cards without PO card or error", async ({
    page,
  }) => {
    const convId = "22222222-2222-4222-8222-222222222222";
    let requestCount = 0;

    await page.route("**/api/orders", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/catalog", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/suppliers", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/agent/orders", (route) => {
      requestCount += 1;
      const key = route.request().headers()["idempotency-key"];
      if (requestCount === 1) {
        return route.fulfill({
          status: 200,
          contentType: "application/json",
          body: JSON.stringify({
            idempotencyKey: key,
            conversationId: convId,
            responseMode: "QUERY",
            purchaseOrderId: null,
            status: null,
            ruleTriggered: "READ_ONLY_QUERY",
            justification: "Encontrei Windows Server no catálogo.",
            quickReplies: [],
            catalogOptions: [
              {
                id: 7,
                itemName: "Windows Server Standard",
                category: "SAAS",
                sanctioned: true,
                referenceUnitPrice: 4500.5,
                expenseType: "OPEX",
                availableInternalQuantity: 2,
                activeQuotesCount: 3,
              },
            ],
            orderSummaries: [],
            budgetSummaries: [],
            promptTokens: 30,
            completionTokens: 15,
            estimatedCostUsd: 0.00001,
          }),
        });
      }
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          idempotencyKey: key,
          conversationId: convId,
          responseMode: "QUERY",
          purchaseOrderId: null,
          status: null,
          ruleTriggered: "READ_ONLY_QUERY",
          justification: "Aqui estão seu orçamento e pedidos recentes.",
          quickReplies: [],
          catalogOptions: [],
          budgetSummaries: [
            {
              department: "TI",
              expenseType: "OPEX",
              totalBudget: 50000,
              reservedBudget: 5000,
              spentBudget: 12000,
              availableBudget: 33000,
            },
          ],
          orderSummaries: [
            {
              id: 88,
              itemName: "Notebook Dell",
              quantity: 1,
              totalAmount: 4800,
              status: "PENDING_APPROVAL",
              ruleTriggered: "MANAGER_APPROVAL_UP_TO_5000",
              expenseType: "CAPEX",
            },
          ],
          promptTokens: 35,
          completionTokens: 20,
          estimatedCostUsd: 0.00001,
        }),
      });
    });

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);

    await page.fill("#agent-message", "windows-server");
    await page.click('#agent-order-form button[type="submit"]');

    const thread = page.locator("#agent-chat-thread");
    await expect(thread).toContainText("Consulta");
    await expect(thread).toContainText("Windows Server Standard");
    await expect(thread).toContainText("4.500,50");
    await expect(thread).toContainText("Homologado");
    await expect(page.locator("#banner")).not.toHaveClass(/error/);
    await expect(page.locator("#agent-artifact-pane")).toBeHidden();

    await page.fill("#agent-message", "Qual meu saldo e pedidos?");
    await page.click('#agent-order-form button[type="submit"]');

    await expect(thread).toContainText("33.000,00");
    await expect(thread).toContainText("Notebook Dell");
    await expect(thread.getByRole("link", { name: "#88" })).toHaveAttribute("href", "#audit?orderId=88");
    await expect(page.locator("#banner")).not.toHaveClass(/error/);
    await expect(page.locator("#agent-artifact-pane")).toBeHidden();
  });

  test("23. PROCU-33: New conversation button resets conversationId and thread", async ({ page }) => {
    const sentConvIds = [];
    await page.route("**/api/orders", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/catalog", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/suppliers", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/agent/orders", (route) => {
      const body = JSON.parse(route.request().postData() || "{}");
      sentConvIds.push(body.conversationId ?? null);
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          idempotencyKey: route.request().headers()["idempotency-key"],
          conversationId: "33333333-3333-4333-8333-333333333333",
          responseMode: "QUERY",
          status: null,
          ruleTriggered: "READ_ONLY_QUERY",
          justification: "Primeira resposta.",
          quickReplies: [],
          catalogOptions: [],
          orderSummaries: [],
          budgetSummaries: [],
          promptTokens: 10,
          completionTokens: 5,
          estimatedCostUsd: 0,
        }),
      });
    });

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);

    await page.fill("#agent-message", "Consulta inicial");
    await page.click('#agent-order-form button[type="submit"]');
    await expect(page.locator("#agent-chat-thread")).toContainText("Primeira resposta.");

    await page.click("#agent-new-conversation-btn");
    await expect(page.locator("#agent-chat-thread")).not.toContainText("Primeira resposta.");

    await page.fill("#agent-message", "Nova consulta");
    await page.click('#agent-order-form button[type="submit"]');
    await expect(page.locator("#agent-chat-thread")).toContainText("Nova consulta");
    await expect(page.locator("#agent-chat-thread")).toContainText("Primeira resposta.");

    expect(sentConvIds).toEqual([null, null]);
  });

  test("24. PROCU-33: anti-XSS for chat messages, quickReplies, catalogOptions, and beneficiaryTeam in drawer", async ({
    page,
  }) => {
    const xss = '<img src=x onerror="window.__xss=1">';

    await page.route("**/api/orders", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            id: 500,
            requester: "joao",
            department: "TI",
            beneficiaryTeam: xss,
            itemName: "Mouse",
            quantity: 1,
            unitPrice: 100,
            totalAmount: 100,
            expenseType: "OPEX",
            status: "APPROVED",
            budgetState: "DEBITED",
            ruleTriggered: "AUTO_APPROVAL_UP_TO_500",
            createdAt: "2026-12-28T10:00:00Z",
            updatedAt: "2026-12-28T10:00:00Z",
          },
        ]),
      }),
    );
    await page.route("**/api/orders/500", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          id: 500,
          requester: "joao",
          department: "TI",
          beneficiaryTeam: xss,
          itemName: "Mouse",
          quantity: 1,
          unitPrice: 100,
          totalAmount: 100,
          expenseType: "OPEX",
          status: "APPROVED",
          budgetState: "DEBITED",
          ruleTriggered: "AUTO_APPROVAL_UP_TO_500",
          createdAt: "2026-12-28T10:00:00Z",
          updatedAt: "2026-12-28T10:00:00Z",
        }),
      }),
    );
    await page.route("**/api/audit/orders/500", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/catalog", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/suppliers", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/agent/orders", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          idempotencyKey: route.request().headers()["idempotency-key"],
          conversationId: "44444444-4444-4444-8444-444444444444",
          responseMode: "CLARIFICATION",
          status: "NEEDS_CLARIFICATION",
          ruleTriggered: "NEEDS_CLARIFICATION",
          beneficiaryTeam: xss,
          justification: `Texto ${xss}`,
          quickReplies: [{ label: `Chip ${xss}`, message: `Msg ${xss}` }],
          catalogOptions: [
            {
              id: 1,
              itemName: `Item ${xss}`,
              category: "HARDWARE",
              sanctioned: false,
              referenceUnitPrice: 200,
              availableInternalQuantity: 0,
              activeQuotesCount: 0,
            },
          ],
          orderSummaries: [],
          budgetSummaries: [],
          promptTokens: 10,
          completionTokens: 5,
          estimatedCostUsd: 0,
        }),
      }),
    );

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);

    await page.fill("#agent-message", `User ${xss}`);
    await page.click('#agent-order-form button[type="submit"]');

    await expect(page.locator("#agent-chat-thread")).toContainText(xss);
    await expect(page.locator("#agent-chat-thread img")).toHaveCount(0);

    await page.click('.nav-btn[data-view="orders"]');
    await page.locator("table tbody tr").first().click();
    await expect(page.locator("#order-drawer")).toContainText("Time beneficiário");
    await expect(page.locator("#order-drawer")).toContainText(xss);
    await expect(page.locator("#order-drawer img")).toHaveCount(0);

    const xssFlag = await page.evaluate(() => window.__xss);
    expect(xssFlag).toBeUndefined();
  });

  test("25. PROCU-33: displays PT-BR labels for 404/409 conversation errors", async ({ page }) => {
    const errors = [
      { status: 404, detail: "Conversa não encontrada", ruleTriggered: null },
      { status: 409, detail: "Conversa expirada", ruleTriggered: "CONVERSATION_EXPIRED" },
      { status: 409, detail: "Turno em andamento", ruleTriggered: "CONVERSATION_TURN_IN_PROGRESS" },
    ];
    let idx = 0;

    await page.route("**/api/orders", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/catalog", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/suppliers", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/agent/orders", (route) => {
      const err = errors[idx++];
      return route.fulfill({
        status: err.status,
        contentType: "application/problem+json",
        body: JSON.stringify(err),
      });
    });

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);

    await page.fill("#agent-message", "teste 404");
    await page.click('#agent-order-form button[type="submit"]');
    await expect(page.locator("#banner")).toHaveClass(/error/);
    await expect(page.locator("#banner")).toContainText("Conversa não encontrada");

    await page.fill("#agent-message", "teste 409 expirada");
    await page.click('#agent-order-form button[type="submit"]');
    await expect(page.locator("#banner")).toContainText("Conversa expirada");
    await expect(page.locator("#banner")).toContainText("CONVERSATION_EXPIRED");

    await page.fill("#agent-message", "teste 409 turno");
    await page.click('#agent-order-form button[type="submit"]');
    await expect(page.locator("#banner")).toContainText("Turno já em andamento nesta conversa");
    await expect(page.locator("#banner")).toContainText("CONVERSATION_TURN_IN_PROGRESS");
  });

  test("PROCU-34: renders catalog inclusion card on CATALOG_ITEM_NOT_FOUND, submits safely (anti-XSS), and shows triage confirmation", async ({
    page,
  }) => {
    let createdPayload = null;
    await page.route("**/api/orders", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/catalog", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/suppliers", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/agent/orders", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          idempotencyKey: "k-uncataloged-1",
          conversationId: "11111111-1111-1111-1111-111111111111",
          responseMode: "CLARIFICATION",
          purchaseOrderId: null,
          status: null,
          ruleTriggered: "CATALOG_ITEM_NOT_FOUND",
          beneficiaryTeam: "engenharia",
          justification: "O item windows-server ainda não está homologado no catálogo.",
          quickReplies: [],
          catalogOptions: [],
          orderSummaries: [],
          budgetSummaries: [],
          promptTokens: 10,
          completionTokens: 20,
          estimatedCostUsd: 0.0001,
        }),
      }),
    );
    await page.route("**/api/catalog/inclusion-requests", (route) => {
      if (route.request().method() === "POST") {
        createdPayload = route.request().postDataJSON();
        return route.fulfill({
          status: 201,
          contentType: "application/json",
          body: JSON.stringify({
            id: 77,
            ...createdPayload,
            requesterSub: "joao",
            department: "TI",
            status: "PENDING_TRIAGE",
          }),
        });
      }
      return route.fulfill({ status: 200, contentType: "application/json", body: "[]" });
    });

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);
    await page.fill("#agent-message", "preciso de licencas de windows-server");
    await page.click('#agent-order-form button[type="submit"]');

    const card = page.locator(".inclusion-card-form");
    await expect(card).toBeVisible();
    await expect(card.locator(".inclusion-team-input")).toHaveValue("engenharia");

    const xssItem = "<img src=x onerror=window.__xss34=1>windows-server";
    await card.locator(".inclusion-item-input").fill(xssItem);
    await card.locator(".inclusion-edition-input").fill("2022 Standard");
    await card.locator(".inclusion-qty-input").fill("4");
    await card.locator(".inclusion-just-input").fill("Ambiente de homologacao");
    await card.locator('button[type="submit"]').click();

    await expect(page.locator("#agent-artifact-pane")).toContainText("Solicitação #77 registrada");
    await expect(page.locator("#agent-artifact-pane")).toContainText("Em triagem");
    await expect(page.locator("#agent-artifact-pane")).toContainText(xssItem);
    const xssFired = await page.evaluate(() => Boolean(window.__xss34));
    expect(xssFired).toBe(false);
    expect(createdPayload.estimatedQuantity).toBe(4);
    expect(createdPayload.beneficiaryTeam).toBe("engenharia");
  });

  test("PROCU-34: Suppliers & Catalog view shows triage controls only to IT_DIRECTOR/ADMIN", async ({ page }) => {
    const DIRECTOR_JWT = makeJwt({
      sub: "diretor",
      roles: ["ROLE_IT_DIRECTOR"],
      department_id: "TI",
      exp: Math.floor(Date.now() / 1000) + 3600,
    });
    const requests = [
      {
        id: 88,
        itemName: "windows-server",
        editionOrVersion: "2022 Standard",
        estimatedQuantity: 2,
        justification: "Servidor interno",
        beneficiaryTeam: "infra",
        requesterSub: "alice",
        department: "TI",
        status: "PENDING_TRIAGE",
      },
    ];
    let triagedPayload = null;

    await page.route("**/api/suppliers", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/catalog", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/catalog/inclusion-requests", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify(requests) }),
    );
    await page.route("**/api/catalog/inclusion-requests/88/triage", (route) => {
      triagedPayload = route.request().postDataJSON();
      requests[0] = {
        ...requests[0],
        status: triagedPayload.decision,
        decidedBy: "diretor",
        createdCatalogItemId: triagedPayload.decision === "APPROVED" ? 55 : null,
      };
      return route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify(requests[0]) });
    });

    // Regular manager does NOT see triage buttons
    await page.goto("/#suppliers");
    await connectSession(page, SAMPLE_JWT);
    await page.click('[data-suppliers-tab="inclusion"]');
    await expect(page.locator("#catalog-inclusion-queue-host")).toContainText("windows-server");
    await expect(page.locator(".inclusion-triage-actions button")).toHaveCount(0);

    // Director sees and executes homologation
    await connectSession(page, DIRECTOR_JWT);
    await page.goto("/#audit");
    await page.goto("/#suppliers");
    await page.click('[data-suppliers-tab="inclusion"]');
    await expect(page.locator("#catalog-inclusion-queue-host")).toContainText("Homologar item");
    await page.click('#catalog-inclusion-queue-host button:has-text("Homologar item")');
    await expect(page.locator("#catalog-inclusion-queue-host")).toContainText("Homologado");
    await expect(page.locator("#catalog-inclusion-queue-host")).toContainText("#55");
    expect(triagedPayload.decision).toBe("APPROVED");
  });

  test("PROCU-35: Confirmation preview card confirms order with Idempotency-Key, handles price drift 409, and supports adjust", async ({
    page,
  }) => {
    const previewResponse = {
      idempotencyKey: "prev-1",
      conversationId: "11111111-1111-1111-1111-111111111111",
      responseMode: "CLARIFICATION",
      purchaseOrderId: null,
      status: "NEEDS_CLARIFICATION",
      expenseType: "CAPEX",
      totalAmount: 6200.0,
      requiredApproverRole: "IT_DIRECTOR",
      ruleTriggered: "CONFIRMATION_REQUIRED",
      beneficiaryTeam: "engenharia",
      justification: "Revise e confirme os dados do pedido antes do envio.",
      quickReplies: [],
      catalogOptions: [],
      orderSummaries: [],
      budgetSummaries: [],
      confirmationPreview: {
        itemName: "notebook",
        quantity: 1,
        supplierId: 10,
        supplierName: "TechCorp Brasil",
        deliveryDays: 5,
        maxDeliveryDays: null,
        unitPrice: 6200.0,
        totalAmount: 6200.0,
        expenseType: "CAPEX",
        expectedApproverRole: "IT_DIRECTOR",
        predictedStatus: "PENDING_APPROVAL",
        ruleTriggered: "DIRECTOR_APPROVAL_UP_TO_25000",
        beneficiaryTeam: "engenharia",
        justification: null,
        multiTurn: true,
      },
      promptTokens: 120,
      completionTokens: 45,
      estimatedCostUsd: 0.0002,
    };

    let confirmKeyHeader = null;
    let confirmCalls = 0;
    let forceConflict = false;
    let sentRequirePreview = null;

    await page.route("**/api/orders", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/agent/orders", (route) => {
      sentRequirePreview = route.request().postDataJSON()?.requireConfirmationPreview;
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify(previewResponse),
      });
    });
    await page.route("**/api/agent/orders/confirm", (route) => {
      confirmCalls += 1;
      confirmKeyHeader = route.request().headers()["idempotency-key"];
      if (forceConflict) {
        return route.fulfill({
          status: 409,
          contentType: "application/json",
          body: JSON.stringify({
            detail: "Preco ou valor total divergente do preview.",
            ruleTriggered: "PREVIEW_PRICE_CHANGED",
          }),
        });
      }
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          idempotencyKey: confirmKeyHeader,
          conversationId: "11111111-1111-1111-1111-111111111111",
          responseMode: "TRANSACTION",
          purchaseOrderId: 901,
          status: "PENDING_APPROVAL",
          expenseType: "CAPEX",
          totalAmount: 6200.0,
          requiredApproverRole: "IT_DIRECTOR",
          ruleTriggered: "DIRECTOR_APPROVAL_UP_TO_25000",
          beneficiaryTeam: "engenharia",
          justification: "Pedido #901 confirmado.",
          quickReplies: [],
          catalogOptions: [],
          orderSummaries: [],
          budgetSummaries: [],
          promptTokens: 0,
          completionTokens: 0,
          estimatedCostUsd: 0,
        }),
      });
    });

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);
    await page.fill("#agent-message", "Quero 1 notebook para engenharia");
    await page.click('#agent-order-form button[type="submit"]');

    await expect(page.locator(".confirmation-preview-card")).toContainText("TechCorp Brasil");
    await expect(page.locator(".confirmation-preview-card")).toContainText("Diretor de TI");
    expect(sentRequirePreview).toBe(true);

    // Price drift 409 shows inline error, disables stale confirm button, and offers new preview
    forceConflict = true;
    await page.click('.confirmation-preview-card button:has-text("Confirmar envio")');
    await expect(page.locator(".confirmation-preview-feedback")).toContainText("PREVIEW_PRICE_CHANGED");
    await expect(page.locator('.confirmation-preview-card button:has-text("Preview desatualizado")')).toBeDisabled();
    expect(confirmCalls).toBe(1);
    expect(confirmKeyHeader).toBeTruthy();

    // Request new preview via "Solicitar novo preview" (does not call /confirm)
    await page.click('.confirmation-preview-card button:has-text("Solicitar novo preview")');
    await expect(page.locator(".confirmation-preview-card")).toContainText("Preview cancelado para ajuste");
    expect(confirmCalls).toBe(1);

    // Second preview: confirms successfully with Idempotency-Key
    forceConflict = false;
    await page.fill("#agent-message", "Mais 1 notebook");
    await page.click('#agent-order-form button[type="submit"]');
    await page.click('.confirmation-preview-card button:has-text("Confirmar envio")');
    await expect(page.locator(".confirmation-preview-card").last()).toContainText("Pedido #901 confirmado");
    expect(confirmCalls).toBe(2);
  });

  test("25. PROCU-41: Streams progressive steps via fetch SSE with Bearer & Idempotency-Key and removes progress bubble on result", async ({
    page,
  }) => {
    await page.route("**/api/orders", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/catalog", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/suppliers", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.addInitScript(() => {
      const originalFetch = window.fetch.bind(window);
      window.__streamHeaders = null;
      window.fetch = async (input, init) => {
        const url = typeof input === "string" ? input : input?.url || "";
        if (url.endsWith("/api/agent/orders/stream")) {
          const headersObj = {};
          const h = new Headers(init?.headers || {});
          h.forEach((v, k) => {
            headersObj[k.toLowerCase()] = v;
          });
          window.__streamHeaders = headersObj;
          const encoder = new TextEncoder();
          const stream = new ReadableStream({
            start(controller) {
              controller.enqueue(
                encoder.encode(
                  'event: step\ndata: {"step":"CLASSIFYING_INTENT","label":"Classificando intenção...","status":"IN_PROGRESS"}\n\n',
                ),
              );
              setTimeout(() => {
                controller.enqueue(
                  encoder.encode(
                    'event: step\ndata: {"step":"SEARCHING_CATALOG","label":"Consultando catálogo...","status":"COMPLETED"}\n\n',
                  ),
                );
              }, 80);
              setTimeout(() => {
                const payload = {
                  conversationId: "conv-stream-1",
                  responseMode: "QUERY",
                  purchaseOrderId: null,
                  status: null,
                  expenseType: null,
                  requiredApproverRole: null,
                  totalAmount: null,
                  ruleTriggered: null,
                  justification: "Encontrei 2 monitores disponíveis no catálogo.",
                  quickReplies: [],
                  catalogOptions: [],
                  orderSummaries: [],
                  budgetSummaries: [],
                  promptTokens: 0,
                  completionTokens: 0,
                  estimatedCostUsd: 0,
                };
                controller.enqueue(encoder.encode(`event: result\ndata: ${JSON.stringify(payload)}\n\n`));
                controller.close();
              }, 220);
            },
          });
          return new Response(stream, {
            status: 200,
            headers: { "Content-Type": "text/event-stream;charset=UTF-8" },
          });
        }
        return originalFetch(input, init);
      };
    });

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);
    await page.fill("#agent-message", "Quais monitores temos?");
    await page.click('#agent-order-form button[type="submit"]');

    const progress = page.locator(".chat-bubble--progress");
    await expect(progress).toHaveAttribute("aria-live", "polite");
    await expect(progress).toContainText("Classificando intenção...");
    await expect(progress).toContainText("Consultando catálogo...");

    await expect(page.locator(".chat-bubble--assistant").last()).toContainText(
      "Encontrei 2 monitores disponíveis no catálogo.",
    );
    await expect(page.locator(".chat-bubble--progress")).toHaveCount(0);

    const headers = await page.evaluate(() => window.__streamHeaders);
    expect(headers.authorization).toBeUndefined();
    expect(headers["idempotency-key"]).toBeTruthy();
    expect(headers.accept).toBe("text/event-stream");
  });

  test("26. PROCU-41: Gracefully falls back to POST /api/agent/orders when stream endpoint returns 501", async ({
    page,
  }) => {
    await page.route("**/api/orders", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/catalog", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/suppliers", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    let syncCalled = false;
    await page.route("**/api/agent/orders/stream", (route) => {
      route.fulfill({ status: 501, contentType: "application/json", body: "{}" });
    });
    await page.route("**/api/agent/orders", (route) => {
      syncCalled = true;
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          conversationId: "conv-fallback-1",
          responseMode: "QUERY",
          purchaseOrderId: null,
          status: null,
          expenseType: null,
          requiredApproverRole: null,
          totalAmount: null,
          ruleTriggered: null,
          justification: "Resposta via fallback síncrono.",
          quickReplies: [],
          catalogOptions: [],
          orderSummaries: [],
          budgetSummaries: [],
          promptTokens: 0,
          completionTokens: 0,
          estimatedCostUsd: 0,
        }),
      });
    });

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);
    await page.fill("#agent-message", "Consultar saldo");
    await page.click('#agent-order-form button[type="submit"]');

    await expect(page.locator(".chat-bubble--assistant").last()).toContainText("Resposta via fallback síncrono.");
    await expect(page.locator(".chat-bubble--progress")).toHaveCount(0);
    expect(syncCalled).toBe(true);
  });

  test("27. PROCU-41: Handles SSE error event, user cancel/abort, and prevents XSS in step labels", async ({
    page,
  }) => {
    await page.route("**/api/orders", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/catalog", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/suppliers", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.addInitScript(() => {
      const originalFetch = window.fetch.bind(window);
      window.__streamMode = "error-xss";
      window.fetch = async (input, init) => {
        const url = typeof input === "string" ? input : input?.url || "";
        if (!url.endsWith("/api/agent/orders/stream")) {
          return originalFetch(input, init);
        }
        const encoder = new TextEncoder();
        if (window.__streamMode === "error-xss") {
          const stream = new ReadableStream({
            start(controller) {
              const xssStep = {
                step: "XSS_TEST",
                label: '<img src=x onerror="window.__xssStream=1">Validando...',
                status: "IN_PROGRESS",
              };
              controller.enqueue(encoder.encode(`event: step\ndata: ${JSON.stringify(xssStep)}\n\n`));
              setTimeout(() => {
                const errEvent = {
                  status: 409,
                  error: "CONFLICT",
                  message: "Conversa ocupada por outro turno.",
                };
                controller.enqueue(encoder.encode(`event: error\ndata: ${JSON.stringify(errEvent)}\n\n`));
                controller.close();
              }, 80);
            },
          });
          return new Response(stream, {
            status: 200,
            headers: { "Content-Type": "text/event-stream;charset=UTF-8" },
          });
        }
        // Slow stream for cancel/abort test
        const stream = new ReadableStream({
          start(controller) {
            controller.enqueue(
              encoder.encode(
                'event: step\ndata: {"step":"EXECUTING_AGENT","label":"Executando agente...","status":"IN_PROGRESS"}\n\n',
              ),
            );
            init?.signal?.addEventListener("abort", () => {
              try {
                controller.error(new DOMException("Aborted", "AbortError"));
              } catch {
                // already closed
              }
            });
          },
        });
        return new Response(stream, {
          status: 200,
          headers: { "Content-Type": "text/event-stream;charset=UTF-8" },
        });
      };
    });

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);

    // Case 1: XSS step label + SSE error event
    await page.fill("#agent-message", "Teste erro stream");
    await page.click('#agent-order-form button[type="submit"]');
    await expect(page.locator(".chat-bubble--error").last()).toContainText("Conversa ocupada por outro turno.");
    await expect(page.locator(".chat-bubble--progress")).toHaveCount(0);
    const xssTriggered = await page.evaluate(() => window.__xssStream);
    expect(xssTriggered).toBeUndefined();

    // Case 2: User abort/cancel mid-stream
    await page.evaluate(() => {
      window.__streamMode = "slow";
    });
    await page.fill("#agent-message", "Teste cancelar stream");
    await page.click('#agent-order-form button[type="submit"]');
    await expect(page.locator(".chat-bubble--progress")).toContainText("Executando agente...");
    await expect(page.locator("#agent-cancel-stream-btn")).toBeVisible();
    await page.click("#agent-cancel-stream-btn");
    await expect(page.locator(".chat-bubble--info").last()).toContainText("cancelada pelo usuário");
    await expect(page.locator(".chat-bubble--progress")).toHaveCount(0);
    await expect(page.locator('#agent-order-form button[type="submit"]')).toBeEnabled();
    await expect(page.locator("#agent-cancel-stream-btn")).toBeHidden();
  });

  test("PROCU-38: conversation history sidebar switches, resumes after reload, handles expired state and deletes with inline confirmation", async ({
    page,
  }) => {
    const activeId = "11111111-1111-4111-8111-111111111111";
    const expiredId = "22222222-2222-4222-8222-222222222222";
    const futureExpiry = new Date(Date.now() + 20 * 24 * 60 * 60 * 1000).toISOString();
    const pastExpiry = new Date(Date.now() - 2 * 24 * 60 * 60 * 1000).toISOString();
    const deletedIds = [];

    let conversations = [
      {
        conversationId: activeId,
        department: "TI",
        status: "ACTIVE",
        expiresAt: futureExpiry,
        createdAt: new Date().toISOString(),
        updatedAt: new Date().toISOString(),
      },
      {
        conversationId: expiredId,
        department: "TI",
        status: "EXPIRED",
        expiresAt: pastExpiry,
        createdAt: pastExpiry,
        updatedAt: pastExpiry,
      },
    ];

    const detailsById = {
      [activeId]: {
        conversationId: activeId,
        department: "TI",
        status: "ACTIVE",
        expiresAt: futureExpiry,
        createdAt: new Date().toISOString(),
        updatedAt: new Date().toISOString(),
        messages: [
          {
            id: 1,
            role: "USER",
            content: "Preciso de um mouse sem fio.",
            responseMode: null,
            structuredPayload: null,
          },
          {
            id: 2,
            role: "ASSISTANT",
            content: "Encontrei 1 unidade disponível no estoque interno.",
            responseMode: "QUERY",
            structuredPayload: JSON.stringify({ responseMode: "QUERY" }),
          },
        ],
      },
      [expiredId]: {
        conversationId: expiredId,
        department: "TI",
        status: "EXPIRED",
        expiresAt: pastExpiry,
        createdAt: pastExpiry,
        updatedAt: pastExpiry,
        messages: [
          {
            id: 3,
            role: "USER",
            content: "Conversa antiga arquivada.",
            responseMode: null,
            structuredPayload: null,
          },
        ],
      },
    };

    await page.route("**/api/orders", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/catalog*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/suppliers*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/agent/conversations?*", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify(conversations),
      }),
    );
    await page.route("**/api/agent/conversations/*", async (route) => {
      const method = route.request().method();
      const id = route.request().url().split("/").pop();
      if (method === "DELETE") {
        deletedIds.push(id);
        conversations = conversations.filter((c) => c.conversationId !== id);
        return route.fulfill({ status: 204 });
      }
      const detail = detailsById[id];
      if (!detail || deletedIds.includes(id)) {
        return route.fulfill({ status: 404, contentType: "application/json", body: "{}" });
      }
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify(detail),
      });
    });

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);

    // LGPD retention policy and history sidebar render
    await expect(page.locator("#agent-lgpd-retention-text")).toContainText("LGPD");
    await expect(page.locator("#agent-lgpd-retention-text")).toContainText("audit_logs");
    await expect(page.locator("#agent-history-list .agent-history-item")).toHaveCount(2);
    await expect(page.locator(`#agent-history-list button[data-conversation-id="${activeId}"]`)).toContainText("Ativa");
    await expect(page.locator(`#agent-history-list button[data-conversation-id="${expiredId}"]`)).toContainText(
      "Expirada",
    );

    // Open active conversation
    await page.click(`#agent-history-list button[data-conversation-id="${activeId}"]`);
    await expect(page.locator("#agent-chat-thread")).toContainText("Preciso de um mouse sem fio.");
    await expect(page.locator("#agent-chat-thread")).toContainText("Encontrei 1 unidade disponível");
    await expect(page.locator("#agent-message")).toBeEnabled();

    // Reload resumes active conversation from cross-session storage
    await page.reload();
    await expect(page.locator("#agent-chat-thread")).toContainText("Preciso de um mouse sem fio.");

    // Switch to expired conversation -> read-only hint & disabled composer
    await page.click(`#agent-history-list button[data-conversation-id="${expiredId}"]`);
    await expect(page.locator("#agent-chat-thread")).toContainText("Conversa antiga arquivada.");
    await expect(page.locator("#agent-expired-hint")).toBeVisible();
    await expect(page.locator("#agent-message")).toBeDisabled();
    await expect(page.locator('#agent-order-form button[type="submit"]')).toBeDisabled();

    // Switch back to active conversation and delete with inline confirmation
    await page.click(`#agent-history-list button[data-conversation-id="${activeId}"]`);
    await expect(page.locator("#agent-delete-conversation-btn")).toBeVisible();
    await page.click("#agent-delete-conversation-btn");
    await expect(page.locator("#agent-delete-confirm")).toBeVisible();
    await expect(page.locator("#agent-delete-confirm")).toContainText("audit_logs");
    await page.click("#agent-delete-confirm-btn");

    await expect.poll(() => deletedIds).toContain(activeId);
    await expect(page.locator(`#agent-history-list button[data-conversation-id="${activeId}"]`)).toHaveCount(0);
    await expect(page.locator("#agent-chat-thread")).toBeEmpty();
    await expect(page.locator("#banner-content")).toContainText("Conversa excluída");
  });

  test("PROCU-38 regression: switching conversations during delete or aborting stream into expired conversation keeps state consistent", async ({
    page,
  }) => {
    const convA = "33333333-3333-4333-8333-333333333333";
    const convB = "44444444-4444-4444-8444-444444444444";
    const expiredId = "55555555-5555-4555-8555-555555555555";
    const futureExpiry = new Date(Date.now() + 20 * 24 * 60 * 60 * 1000).toISOString();
    const pastExpiry = new Date(Date.now() - 2 * 24 * 60 * 60 * 1000).toISOString();

    let releaseDelete;
    const deleteGate = new Promise((resolve) => {
      releaseDelete = resolve;
    });
    let conversations = [
      {
        conversationId: convA,
        department: "TI",
        status: "ACTIVE",
        expiresAt: futureExpiry,
        createdAt: new Date().toISOString(),
        updatedAt: new Date().toISOString(),
      },
      {
        conversationId: convB,
        department: "TI",
        status: "ACTIVE",
        expiresAt: futureExpiry,
        createdAt: new Date().toISOString(),
        updatedAt: new Date().toISOString(),
      },
      {
        conversationId: expiredId,
        department: "TI",
        status: "EXPIRED",
        expiresAt: pastExpiry,
        createdAt: pastExpiry,
        updatedAt: pastExpiry,
      },
    ];

    const detailsById = {
      [convA]: {
        conversationId: convA,
        department: "TI",
        status: "ACTIVE",
        expiresAt: futureExpiry,
        messages: [{ id: 1, role: "USER", content: "Conversa A ativa." }],
      },
      [convB]: {
        conversationId: convB,
        department: "TI",
        status: "ACTIVE",
        expiresAt: futureExpiry,
        messages: [{ id: 2, role: "USER", content: "Conversa B preservada." }],
      },
      [expiredId]: {
        conversationId: expiredId,
        department: "TI",
        status: "EXPIRED",
        expiresAt: pastExpiry,
        messages: [{ id: 3, role: "USER", content: "Conversa expirada arquivada." }],
      },
    };

    await page.route("**/api/orders", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/catalog*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/suppliers*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/agent/conversations?*", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify(conversations),
      }),
    );
    await page.route("**/api/agent/conversations/*", async (route) => {
      const id = route.request().url().split("/").pop();
      if (route.request().method() === "DELETE") {
        await deleteGate;
        conversations = conversations.filter((c) => c.conversationId !== id);
        return route.fulfill({ status: 204 });
      }
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify(detailsById[id] || {}),
      });
    });
    await page.route("**/api/agent/orders/stream", async (route) => {
      await new Promise((resolve) => setTimeout(resolve, 400));
      await route.fulfill({
        status: 200,
        contentType: "text/event-stream",
        body: 'event: result\ndata: {"responseMode":"QUERY","justification":"ok"}\n\n',
      });
    });

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);

    // Race 1: start deleting A, switch to B before DELETE resolves -> B stays open
    await page.click(`#agent-history-list button[data-conversation-id="${convA}"]`);
    await expect(page.locator("#agent-chat-thread")).toContainText("Conversa A ativa.");
    await page.click("#agent-delete-conversation-btn");
    await page.click("#agent-delete-confirm-btn");
    await page.click(`#agent-history-list button[data-conversation-id="${convB}"]`);
    await expect(page.locator("#agent-chat-thread")).toContainText("Conversa B preservada.");
    releaseDelete();
    await expect(page.locator(`#agent-history-list button[data-conversation-id="${convA}"]`)).toHaveCount(0);
    await expect(page.locator("#agent-chat-thread")).toContainText("Conversa B preservada.");

    // Race 2: start streaming on B, switch to expired conversation -> submit stays disabled
    await page.fill("#agent-message", "Verificar estoque de monitores");
    await page.click('#agent-order-form button[type="submit"]');
    await page.click(`#agent-history-list button[data-conversation-id="${expiredId}"]`);
    await expect(page.locator("#agent-expired-hint")).toBeVisible();
    await expect(page.locator("#agent-message")).toBeDisabled();
    await expect(page.locator('#agent-order-form button[type="submit"]')).toBeDisabled();
    await page.waitForTimeout(150);
    await expect(page.locator('#agent-order-form button[type="submit"]')).toBeDisabled();

    // Disconnect clears scoped conversation key from localStorage/sessionStorage
    await page.route("**/api/auth/logout", (route) => route.fulfill({ status: 204 }));
    await page.click("#session-chip");
    await page.click("#session-logout-btn");
    const remainingKeys = await page.evaluate(() =>
      Object.keys(localStorage).filter((k) => k.startsWith("procurement_agent_conversation_id")),
    );
    expect(remainingKeys).toHaveLength(0);
  });

  test("Wave 2: no nested forms, inclusion input preserves agentKey, alert roles, and historical ruleTriggered/status restoration", async ({
    page,
  }) => {
    const convId = "conv-wave2-hist-0001";
    const futureExpiry = new Date(Date.now() + 86400_000 * 20).toISOString();
    const sentKeys = [];

    await page.route("**/api/orders", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/catalog*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/suppliers*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/agent/conversations?*", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            conversationId: convId,
            department: "TI",
            status: "ACTIVE",
            expiresAt: futureExpiry,
            createdAt: new Date().toISOString(),
            updatedAt: new Date().toISOString(),
          },
        ]),
      }),
    );
    await page.route(`**/api/agent/conversations/${convId}`, (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          conversationId: convId,
          department: "TI",
          status: "ACTIVE",
          expiresAt: futureExpiry,
          messages: [
            { id: 1, role: "USER", content: "Preciso de windows-server" },
            {
              id: 2,
              role: "ASSISTANT",
              responseMode: "CLARIFICATION",
              content: "Item nao encontrado no catalogo.",
              structuredPayload: JSON.stringify({
                status: "NEEDS_CLARIFICATION",
                ruleTriggered: "CATALOG_ITEM_NOT_FOUND",
                beneficiaryTeam: "infra",
                quickReplies: [],
                catalogOptions: [],
                orderSummaries: [],
                budgetSummaries: [],
              }),
            },
          ],
        }),
      }),
    );
    await page.route("**/api/agent/orders/stream", (route) => {
      sentKeys.push(route.request().headers()["idempotency-key"]);
      route.fulfill({
        status: 200,
        contentType: "text/event-stream",
        body: `event: result\ndata: ${JSON.stringify({
          conversationId: convId,
          responseMode: "QUERY",
          status: null,
          ruleTriggered: "READ_ONLY_QUERY",
          justification: "Consulta concluida.",
          quickReplies: [],
          catalogOptions: [],
          orderSummaries: [],
          budgetSummaries: [],
        })}\n\n`,
      });
    });

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);

    // Open saved conversation and verify historical inclusion card restoration
    await page.click(`#agent-history-list button[data-conversation-id="${convId}"]`);
    await expect(page.locator(".inclusion-card-form")).toBeVisible();
    await expect(page.locator(".inclusion-feedback")).toHaveAttribute("role", "alert");

    // Verify no nested forms and history/thread sit outside #agent-order-form
    const domStructure = await page.evaluate(() => {
      const form = document.getElementById("agent-order-form");
      const history = document.getElementById("agent-history-panel");
      const thread = document.getElementById("agent-chat-thread");
      return {
        nestedForms: document.querySelectorAll("form form").length,
        historyInsideForm: Boolean(form?.contains(history)),
        threadInsideForm: Boolean(form?.contains(thread)),
        composerInsideForm: Boolean(form?.contains(document.getElementById("agent-message"))),
      };
    });
    expect(domStructure.nestedForms).toBe(0);
    expect(domStructure.historyInsideForm).toBe(false);
    expect(domStructure.threadInsideForm).toBe(false);
    expect(domStructure.composerInsideForm).toBe(true);

    // Check conversation badge classes match styles.css real badge classes
    const badgeClass = await page
      .locator(`#agent-history-list button[data-conversation-id="${convId}"] .badge`)
      .getAttribute("class");
    expect(badgeClass).toContain("badge-neutral");

    // Verify CSS defines --warn-text and tabular-nums
    const cssProps = await page.evaluate(() => {
      const rootStyle = getComputedStyle(document.documentElement);
      const tabularEl = document.querySelector(".tabular-nums");
      return {
        warnText: rootStyle.getPropertyValue("--warn-text").trim(),
        tabularNums: tabularEl ? getComputedStyle(tabularEl).fontVariantNumeric : "",
      };
    });
    expect(cssProps.warnText).not.toBe("");
    expect(cssProps.tabularNums).toContain("tabular-nums");

    // Typing inside inclusion card must NOT regenerate composer agentKey
    await page.fill("#agent-message", "Qual meu orcamento?");
    // Send once to know key behavior: better test via two sends with identical message? Instead intercept key via
    // comparing key before/after typing inside inclusion card: we can observe key by checking input listener side effect
    // using a spy on crypto.randomUUID.
    const uuidCallsDuringInclusionInput = await page.evaluate(() => {
      let count = 0;
      const orig = crypto.randomUUID.bind(crypto);
      crypto.randomUUID = () => {
        count += 1;
        return orig();
      };
      const input = document.querySelector(".inclusion-item-input");
      input.value = "novo-item";
      input.dispatchEvent(new Event("input", { bubbles: true }));
      crypto.randomUUID = orig;
      return count;
    });
    expect(uuidCallsDuringInclusionInput).toBe(0);
    await page.click('#agent-order-form button[type="submit"]');
    await expect(page.locator(".chat-bubble--assistant").last()).toContainText("Consulta concluida.");
    expect(sentKeys.length).toBe(1);
  });

  test("Wave 2: EXPIRED disables quick replies and preview buttons; active preview sends binding fields and preserves meta", async ({
    page,
  }) => {
    const expiredId = "conv-wave2-expired-0001";
    const activeId = "conv-wave2-active-0001";
    const pastExpiry = new Date(Date.now() - 86400_000).toISOString();
    const futureExpiry = new Date(Date.now() + 86400_000 * 15).toISOString();
    let confirmBody = null;

    const previewPayload = {
      itemName: "Notebook Dell",
      quantity: 1,
      supplierId: 10,
      supplierName: "TechCorp",
      deliveryDays: 5,
      maxDeliveryDays: 7,
      unitPrice: 6500.0,
      totalAmount: 6500.0,
      expenseType: "CAPEX",
      expectedApproverRole: "IT_DIRECTOR",
      predictedStatus: "PENDING_APPROVAL",
      ruleTriggered: "DIRECTOR_APPROVAL_UP_TO_25000",
      beneficiaryTeam: "engenharia",
      justification: "Equipamento dev",
      multiTurn: true,
    };

    await page.route("**/api/orders", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/catalog*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/suppliers*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/agent/conversations?*", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          { conversationId: expiredId, department: "TI", status: "EXPIRED", expiresAt: pastExpiry },
          { conversationId: activeId, department: "TI", status: "ACTIVE", expiresAt: futureExpiry },
        ]),
      }),
    );
    await page.route(`**/api/agent/conversations/${expiredId}`, (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          conversationId: expiredId,
          department: "TI",
          status: "EXPIRED",
          expiresAt: pastExpiry,
          messages: [
            {
              id: 1,
              role: "ASSISTANT",
              responseMode: "CLARIFICATION",
              content: "Confirme o pedido.",
              structuredPayload: JSON.stringify({
                status: "NEEDS_CLARIFICATION",
                ruleTriggered: "CONFIRMATION_REQUIRED",
                confirmationPreview: previewPayload,
                quickReplies: [{ label: "1 unidade", message: "1 unidade de Notebook Dell" }],
              }),
            },
          ],
        }),
      }),
    );
    await page.route(`**/api/agent/conversations/${activeId}`, (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          conversationId: activeId,
          department: "TI",
          status: "ACTIVE",
          expiresAt: futureExpiry,
          messages: [
            {
              id: 2,
              role: "ASSISTANT",
              responseMode: "CLARIFICATION",
              content: "Confirme o pedido.",
              structuredPayload: JSON.stringify({
                status: "NEEDS_CLARIFICATION",
                ruleTriggered: "CONFIRMATION_REQUIRED",
                confirmationPreview: previewPayload,
                quickReplies: [],
              }),
            },
          ],
        }),
      }),
    );
    let forceApproverChange = false;
    await page.route("**/api/agent/orders/confirm", (route) => {
      confirmBody = route.request().postDataJSON();
      if (forceApproverChange) {
        return route.fulfill({
          status: 409,
          contentType: "application/problem+json",
          body: JSON.stringify({
            status: 409,
            detail: "A alçada de aprovação foi alterada após geração do preview.",
            ruleTriggered: "PREVIEW_APPROVER_CHANGED",
          }),
        });
      }
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          conversationId: activeId,
          responseMode: "TRANSACTION",
          purchaseOrderId: 902,
          status: "PENDING_APPROVAL",
          expenseType: "CAPEX",
          totalAmount: 6500.0,
          requiredApproverRole: "IT_DIRECTOR",
          ruleTriggered: "DIRECTOR_APPROVAL_UP_TO_25000",
          justification: "Pedido #902 confirmado.",
          quickReplies: [],
          catalogOptions: [],
          orderSummaries: [],
          budgetSummaries: [],
        }),
      });
    });

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);

    // Expired conversation disables quick replies and preview buttons
    await page.click(`#agent-history-list button[data-conversation-id="${expiredId}"]`);
    await expect(page.locator("#agent-expired-hint")).toBeVisible();
    await expect(page.locator(".quick-reply-btn").first()).toBeDisabled();
    await expect(page.locator('.confirmation-preview-card button:has-text("Confirmar envio")')).toBeDisabled();
    await expect(page.locator('.confirmation-preview-card button:has-text("Ajustar")')).toBeDisabled();

    // Active conversation has role="alert" on preview feedback, handles new stale preview code,
    // sends binding fields, and preserves meta
    await page.click(`#agent-history-list button[data-conversation-id="${activeId}"]`);
    await expect(page.locator(".confirmation-preview-feedback")).toHaveAttribute("role", "alert");
    await expect(page.locator('.confirmation-preview-card button:has-text("Confirmar envio")')).toBeEnabled();

    forceApproverChange = true;
    await page.click('.confirmation-preview-card button:has-text("Confirmar envio")');
    await expect(page.locator(".confirmation-preview-feedback")).toContainText("PREVIEW_APPROVER_CHANGED");
    await expect(page.locator('.confirmation-preview-card button:has-text("Preview desatualizado")')).toBeDisabled();
    await expect(page.locator('.confirmation-preview-card button:has-text("Solicitar novo preview")')).toBeEnabled();
    await expect(page.locator('.confirmation-preview-card button:has-text("Confirmar envio")')).toHaveCount(0);

    // Reload active conversation and confirm successfully
    forceApproverChange = false;
    await page.click(`#agent-history-list button[data-conversation-id="${activeId}"]`);
    await expect(page.locator('.confirmation-preview-card button:has-text("Confirmar envio")')).toBeEnabled();
    await page.click('.confirmation-preview-card button:has-text("Confirmar envio")');
    await expect(page.locator(".confirmation-preview-card").last()).toContainText("Pedido #902 confirmado");

    expect(confirmBody).toMatchObject({
      expectedExpenseType: "CAPEX",
      expectedApproverRole: "IT_DIRECTOR",
      expectedPredictedStatus: "PENDING_APPROVAL",
      expectedDeliveryDays: 5,
    });
    // Preserved activeConversationMeta keeps LGPD expiry notice visible (not reset to generic text)
    await expect(page.locator("#agent-lgpd-retention-text")).toContainText("retenção até");
  });

  test("Wave 2: SSE parser handles split CRLF, rejects 200 text/html fallback, preserves TIMEOUT, and aborts stream on route change", async ({
    page,
  }) => {
    await page.route("**/api/orders", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/catalog*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/suppliers*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/audit*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );

    await page.addInitScript(() => {
      const originalFetch = window.fetch.bind(window);
      window.__fallbackCalled = 0;
      window.__routeAbortFired = false;
      window.__sseMode = "split-crlf";
      window.fetch = async (input, init) => {
        const url = typeof input === "string" ? input : input?.url || "";
        if (url.endsWith("/api/agent/orders")) {
          window.__fallbackCalled += 1;
          return new Response(JSON.stringify({}), { status: 200, headers: { "Content-Type": "application/json" } });
        }
        if (!url.endsWith("/api/agent/orders/stream")) {
          return originalFetch(input, init);
        }
        if (window.__sseMode === "split-crlf") {
          const encoder = new TextEncoder();
          const parts = [
            'event: step\r\ndata: {"step":"S1","label":"Etapa CRLF","status":"IN_PROGRESS"}\r',
            "\n\r",
            `\nevent: result\r\ndata: ${JSON.stringify({
              responseMode: "QUERY",
              ruleTriggered: "READ_ONLY_QUERY",
              justification: "CRLF partido parseado com sucesso.",
              quickReplies: [],
              catalogOptions: [],
              orderSummaries: [],
              budgetSummaries: [],
            })}\r`,
            "\n\r\n",
          ];
          const stream = new ReadableStream({
            start(controller) {
              for (const part of parts) {
                controller.enqueue(encoder.encode(part));
              }
              controller.close();
            },
          });
          return new Response(stream, {
            status: 200,
            headers: { "Content-Type": "text/event-stream;charset=UTF-8" },
          });
        }
        if (window.__sseMode === "html-proxy") {
          return new Response("<html><body>SSO Login</body></html>", {
            status: 200,
            headers: { "Content-Type": "text/html;charset=UTF-8" },
          });
        }
        // hang-for-route-abort
        const stream = new ReadableStream({
          start(controller) {
            window.__hangStreamStarted = true;
            init?.signal?.addEventListener("abort", () => {
              window.__routeAbortFired = true;
              try {
                controller.error(new DOMException("Aborted", "AbortError"));
              } catch {
                // ignored
              }
            });
          },
        });
        return new Response(stream, {
          status: 200,
          headers: { "Content-Type": "text/event-stream;charset=UTF-8" },
        });
      };
    });

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);

    // Case 1: split CRLF chunks parsed cleanly
    await page.fill("#agent-message", "Teste CRLF");
    await page.click('#agent-order-form button[type="submit"]');
    await expect(page.locator(".chat-bubble--assistant").last()).toContainText("CRLF partido parseado com sucesso.");

    // Case 2: 200 text/html must NOT fall back to POST /api/agent/orders
    await page.evaluate(() => {
      window.__sseMode = "html-proxy";
    });
    await page.fill("#agent-message", "Teste HTML proxy");
    await page.click('#agent-order-form button[type="submit"]');
    await expect(page.locator(".chat-bubble--error").last()).toContainText("text/event-stream");
    expect(await page.evaluate(() => window.__fallbackCalled)).toBe(0);

    // Case 3: external timeout during fallback must NOT become USER_ABORT
    const timeoutResult = await page.evaluate(async () => {
      const { api } = await import("/js/api.js");
      const origFetch = window.fetch;
      window.fetch = async (input, init) => {
        const url = typeof input === "string" ? input : input?.url || "";
        if (url.endsWith("/api/agent/orders/stream")) {
          throw new TypeError("Failed to fetch");
        }
        if (url.endsWith("/api/agent/orders")) {
          return new Promise((_, reject) => {
            init?.signal?.addEventListener("abort", () => {
              reject(new DOMException("Aborted", "AbortError"));
            });
          });
        }
        return origFetch(input, init);
      };
      try {
        await api.streamAgentOrder({ message: "teste timeout" }, { timeoutMs: 40 });
        return { code: "NO_ERROR", status: 0 };
      } catch (err) {
        return { code: err?.code, status: err?.status };
      } finally {
        window.fetch = origFetch;
      }
    });
    expect(timeoutResult.code).toBe("TIMEOUT");
    expect(timeoutResult.status).toBe(408);

    // Case 4: navigating away from #orders aborts active stream
    await page.evaluate(() => {
      window.__hangStreamStarted = false;
      window.__sseMode = "hang-for-route-abort";
    });
    await page.fill("#agent-message", "Teste abort na troca de rota");
    await page.click('#agent-order-form button[type="submit"]');
    await expect.poll(() => page.evaluate(() => window.__hangStreamStarted)).toBe(true);
    await page.click('.nav-btn[data-view="audit"]');
    await expect.poll(() => page.evaluate(() => window.__routeAbortFired)).toBe(true);
  });

  test("Wave 2: Suppliers & Catalog surfaces inclusion queue error without losing suppliers/catalog, and domain labels cover preview rules", async ({
    page,
  }) => {
    await page.route("**/api/suppliers*", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            id: 1,
            name: "Acme Corp",
            status: "ACTIVE",
            infosecCertified: true,
            infosecValid: true,
            dpaSigned: true,
            quotesCount: 0,
          },
        ]),
      }),
    );
    await page.route("**/api/suppliers/1/quotes", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/catalog", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/catalog/inclusion-requests", (route) =>
      route.fulfill({
        status: 500,
        contentType: "application/problem+json",
        body: JSON.stringify({ status: 500, detail: "Falha temporária na fila de inclusão." }),
      }),
    );

    await page.goto("/#suppliers");
    await connectSession(page, SAMPLE_JWT);

    await expect(page.locator("#suppliers-view")).toContainText("Acme Corp");
    await expect(page.locator('[data-suppliers-tab="inclusion"] .tab-error-dot')).toBeVisible();
    await page.click('[data-suppliers-tab="inclusion"]');
    await expect(page.locator("#catalog-inclusion-queue-host")).toContainText("Falha temporária na fila de inclusão.");

    const ruleLabels = await page.evaluate(async () => {
      const { describeRuleTriggered } = await import("/js/domain.js");
      return {
        confirm: describeRuleTriggered("CONFIRMATION_REQUIRED").label,
        price: describeRuleTriggered("PREVIEW_PRICE_CHANGED").label,
        supplier: describeRuleTriggered("PREVIEW_SUPPLIER_CHANGED").label,
        expenseType: describeRuleTriggered("PREVIEW_EXPENSE_TYPE_CHANGED").label,
        delivery: describeRuleTriggered("PREVIEW_DELIVERY_CHANGED").label,
        status: describeRuleTriggered("PREVIEW_STATUS_CHANGED").label,
        approver: describeRuleTriggered("PREVIEW_APPROVER_CHANGED").label,
      };
    });
    expect(ruleLabels.confirm).toContain("Confirmação");
    expect(ruleLabels.price).toContain("Preço alterado");
    expect(ruleLabels.supplier).toContain("Fornecedor alterado");
    expect(ruleLabels.expenseType).toContain("Tipo de despesa alterado");
    expect(ruleLabels.delivery).toContain("Prazo de entrega alterado");
    expect(ruleLabels.status).toContain("Status previsto alterado");
    expect(ruleLabels.approver).toContain("Alçada de aprovação alterada");
  });

  test("Wave 4: Supersedes older confirmation preview card on new turn and handles 409 STALE_CONFIRMATION_PREVIEW cleanly", async ({
    page,
  }) => {
    const convId = "22222222-2222-2222-2222-222222222222";
    let agentTurn = 0;

    await page.route("**/api/orders", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/catalog", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/suppliers*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/conversations*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/agent/orders", (route) => {
      agentTurn += 1;
      const isSecond = agentTurn >= 2;
      const qty = isSecond ? 2 : 1;
      const total = isSecond ? 3600.0 : 1800.0;
      const approver = isSecond ? "IT_DIRECTOR" : "IT_MANAGER";
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          idempotencyKey: `wave4-prev-${agentTurn}`,
          conversationId: convId,
          responseMode: "CLARIFICATION",
          purchaseOrderId: null,
          status: "NEEDS_CLARIFICATION",
          expenseType: "CAPEX",
          totalAmount: total,
          requiredApproverRole: approver,
          ruleTriggered: "CONFIRMATION_REQUIRED",
          beneficiaryTeam: "engenharia",
          justification: `Revise e confirme: ${qty}x monitor 27 polegadas.`,
          quickReplies: [],
          catalogOptions: [],
          orderSummaries: [],
          budgetSummaries: [],
          confirmationPreview: {
            itemName: "monitor 27 polegadas",
            quantity: qty,
            supplierId: 10,
            supplierName: "TechCorp Brasil",
            deliveryDays: 3,
            maxDeliveryDays: null,
            unitPrice: 1800.0,
            totalAmount: total,
            expenseType: "CAPEX",
            expectedApproverRole: approver,
            predictedStatus: "PENDING_APPROVAL",
            ruleTriggered: isSecond ? "DIRECTOR_APPROVAL_UP_TO_25000" : "MANAGER_APPROVAL_UP_TO_5000",
            beneficiaryTeam: "engenharia",
            justification: null,
            multiTurn: true,
          },
          promptTokens: 80,
          completionTokens: 30,
          estimatedCostUsd: 0.0001,
        }),
      });
    });
    await page.route("**/api/agent/orders/confirm", (route) =>
      route.fulfill({
        status: 409,
        contentType: "application/problem+json",
        body: JSON.stringify({
          status: 409,
          title: "Conflict",
          detail: "A prévia de confirmação foi substituída por um turno mais recente.",
          ruleTriggered: "STALE_CONFIRMATION_PREVIEW",
        }),
      }),
    );

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);

    // Turn 1: preview card 1 is active
    await page.fill("#agent-message", "Quero 1 monitor 27 polegadas para engenharia");
    await page.click('#agent-order-form button[type="submit"]');

    const cards = page.locator(".confirmation-preview-card");
    await expect(cards).toHaveCount(1);
    await expect(cards.first().locator('button:has-text("Confirmar envio")')).toBeEnabled();
    await expect(cards.first().locator('button:has-text("Ajustar")')).toBeEnabled();

    // Turn 2: newer preview supersedes Turn 1 card
    await page.fill("#agent-message", "Na verdade quero 2 monitores 27 polegadas");
    await page.click('#agent-order-form button[type="submit"]');

    await expect(cards).toHaveCount(2);
    await expect(cards.first()).toHaveClass(/confirmation-preview-card--superseded/);
    await expect(cards.first().locator(".confirmation-preview-superseded-label")).toContainText("Prévia substituída");
    await expect(cards.first().locator('button:has-text("Confirmar envio")')).toBeDisabled();
    await expect(cards.first().locator('button:has-text("Ajustar")')).toBeDisabled();

    await expect(cards.last()).not.toHaveClass(/confirmation-preview-card--superseded/);
    await expect(cards.last().locator('button:has-text("Confirmar envio")')).toBeEnabled();
    await expect(cards.last().locator('button:has-text("Ajustar")')).toBeEnabled();

    // Confirming when backend returns 409 STALE_CONFIRMATION_PREVIEW shows clean error and creates no PO
    await cards.last().locator('button:has-text("Confirmar envio")').click();
    await expect(cards.last().locator(".confirmation-preview-feedback")).toHaveAttribute("role", "alert");
    await expect(cards.last().locator(".confirmation-preview-feedback")).toContainText("STALE_CONFIRMATION_PREVIEW");
    await expect(cards.last().locator('button:has-text("Preview desatualizado")')).toBeDisabled();
    await expect(page.locator(".confirmation-preview-card", { hasText: "Pedido #" })).toHaveCount(0);
  });

  test("Wave 4 polish: aborting a follow-up turn does not re-enable a 409-invalidated confirmation preview button", async ({
    page,
  }) => {
    const convId = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
    await page.route("**/api/orders", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/catalog", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/suppliers*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/conversations*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.addInitScript((targetConvId) => {
      const origFetch = window.fetch.bind(window);
      const encoder = new TextEncoder();
      window.__streamMode = "preview";
      window.fetch = async (url, init) => {
        const href = String(url);
        if (!href.includes("/api/agent/orders/stream")) {
          return origFetch(url, init);
        }
        if (window.__streamMode === "preview") {
          const payload = {
            idempotencyKey: "k-polish-1",
            conversationId: targetConvId,
            responseMode: "CLARIFICATION",
            purchaseOrderId: null,
            status: "NEEDS_CLARIFICATION",
            expenseType: "CAPEX",
            totalAmount: 1800.0,
            requiredApproverRole: "IT_MANAGER",
            ruleTriggered: "CONFIRMATION_REQUIRED",
            beneficiaryTeam: "plataforma",
            justification: "Confirme os dados abaixo antes de enviar.",
            quickReplies: [],
            catalogOptions: [],
            orderSummaries: [],
            budgetSummaries: [],
            confirmationPreview: {
              requiresConfirmation: true,
              itemName: "monitor 27 polegadas",
              quantity: 1,
              supplierId: 1,
              supplierName: "TechCorp Brasil",
              deliveryDays: 2,
              maxDeliveryDays: null,
              unitPrice: 1800.0,
              totalAmount: 1800.0,
              expenseType: "CAPEX",
              expectedApproverRole: "IT_MANAGER",
              predictedStatus: "PENDING_APPROVAL",
              ruleTriggered: "MANAGER_APPROVAL_UP_TO_5000",
              beneficiaryTeam: "plataforma",
              justification: null,
              multiTurn: true,
            },
            promptTokens: 80,
            completionTokens: 30,
            estimatedCostUsd: 0.0001,
          };
          const stream = new ReadableStream({
            start(controller) {
              controller.enqueue(encoder.encode(`event: result\ndata: ${JSON.stringify(payload)}\n\n`));
              controller.close();
            },
          });
          return new Response(stream, {
            status: 200,
            headers: { "Content-Type": "text/event-stream;charset=UTF-8" },
          });
        }
        const stream = new ReadableStream({
          start(controller) {
            controller.enqueue(
              encoder.encode(
                'event: step\ndata: {"step":"EXECUTING_AGENT","label":"Executando agente...","status":"IN_PROGRESS"}\n\n',
              ),
            );
            init?.signal?.addEventListener("abort", () => {
              try {
                controller.error(new DOMException("Aborted", "AbortError"));
              } catch {
                // already closed
              }
            });
          },
        });
        return new Response(stream, {
          status: 200,
          headers: { "Content-Type": "text/event-stream;charset=UTF-8" },
        });
      };
    }, convId);
    await page.route("**/api/agent/orders/confirm", (route) =>
      route.fulfill({
        status: 409,
        contentType: "application/problem+json",
        body: JSON.stringify({
          status: 409,
          title: "Conflict",
          detail: "A prévia de confirmação foi substituída por um turno mais recente.",
          ruleTriggered: "STALE_CONFIRMATION_PREVIEW",
        }),
      }),
    );

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);

    await page.fill("#agent-message", "Quero 1 monitor 27 polegadas para plataforma");
    await page.click('#agent-order-form button[type="submit"]');

    const card = page.locator(".confirmation-preview-card").first();
    await expect(card).toBeVisible();
    await card.locator('button:has-text("Confirmar envio")').click();

    const staleBtn = card.locator('button:has-text("Preview desatualizado")');
    const adjustBtn = card.locator('button:has-text("Solicitar novo preview")');
    await expect(staleBtn).toBeDisabled();
    await expect(adjustBtn).toBeEnabled();

    await page.evaluate(() => {
      window.__streamMode = "slow";
    });
    await page.fill("#agent-message", "Quero ajustar para 2 monitores");
    await page.click('#agent-order-form button[type="submit"]');

    await expect(card).toHaveClass(/confirmation-preview-card--superseded/);
    await expect(adjustBtn).toBeDisabled();
    await page.click("#agent-cancel-stream-btn");

    await expect(page.locator(".chat-bubble--info").last()).toContainText("cancelada pelo usuário");
    await expect(card).not.toHaveClass(/confirmation-preview-card--superseded/);
    await expect(staleBtn).toBeDisabled();
    await expect(adjustBtn).toBeEnabled();
  });

  test("Slice 2: confirmation preview retries with same pendingConfirmKey on 500 error", async ({ page }) => {
    const keys = [];
    let attempt = 0;
    await page.route("**/api/agent/conversations*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/budgets*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/agent/orders/stream", (route) =>
      route.fulfill({ status: 501, contentType: "application/json", body: "{}" }),
    );
    await page.route("**/api/agent/orders", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          conversationId: "conv-retry-1",
          responseMode: "CLARIFICATION",
          ruleTriggered: "CONFIRMATION_REQUIRED",
          justification: "Confirme o pedido.",
          confirmationPreview: {
            itemName: "Monitor 27",
            quantity: 1,
            supplierId: 10,
            supplierName: "TechCorp",
            deliveryDays: 5,
            unitPrice: 1200,
            totalAmount: 1200,
            expenseType: "CAPEX",
            expectedApproverRole: "IT_MANAGER",
            predictedStatus: "PENDING_APPROVAL",
          },
          quickReplies: [],
          catalogOptions: [],
          orderSummaries: [],
          budgetSummaries: [],
        }),
      }),
    );
    await page.route("**/api/agent/orders/confirm", (route) => {
      attempt += 1;
      keys.push(route.request().headers()["idempotency-key"]);
      if (attempt === 1) {
        return route.fulfill({
          status: 500,
          contentType: "application/problem+json",
          body: JSON.stringify({ detail: "Erro transitório no backend." }),
        });
      }
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          conversationId: "conv-retry-1",
          responseMode: "TRANSACTION",
          purchaseOrderId: 777,
          status: "PENDING_APPROVAL",
          totalAmount: 1200,
          justification: "Pedido #777 criado após retry.",
          quickReplies: [],
          catalogOptions: [],
          orderSummaries: [],
          budgetSummaries: [],
        }),
      });
    });

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);
    await page.fill("#agent-message", "1 monitor 27");
    await page.click('#agent-order-form button[type="submit"]');

    const confirmBtn = page.locator('#agent-artifact-pane button:has-text("Confirmar envio")');
    await expect(confirmBtn).toBeVisible();
    await confirmBtn.click();
    await expect(page.locator(".confirmation-preview-feedback")).toContainText("Erro transitório");
    await expect(confirmBtn).toBeEnabled();

    await confirmBtn.click();
    await expect(page.locator("#agent-artifact-pane")).toContainText("Pedido #777 confirmado");
    expect(keys).toHaveLength(2);
    expect(keys[0]).toBeTruthy();
    expect(keys[1]).toBe(keys[0]);
  });

  test("Slice 2: artifact pane renders optional budget progress and silently hides on 403/500", async ({ page }) => {
    let budgetStatus = 200;
    await page.route("**/api/agent/conversations*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/budgets*", (route) => {
      if (budgetStatus !== 200) {
        return route.fulfill({ status: budgetStatus, contentType: "application/json", body: "{}" });
      }
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            department: "TI",
            expenseType: "CAPEX",
            totalBudget: 100000,
            spentBudget: 40000,
            reservedBudget: 10000,
            availableBudget: 50000,
          },
        ]),
      });
    });
    await page.route("**/api/agent/orders/stream", (route) =>
      route.fulfill({ status: 501, contentType: "application/json", body: "{}" }),
    );
    await page.route("**/api/agent/orders", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          conversationId: "conv-budget-1",
          responseMode: "CLARIFICATION",
          ruleTriggered: "CONFIRMATION_REQUIRED",
          justification: "Revise.",
          confirmationPreview: {
            itemName: "Notebook",
            quantity: 1,
            supplierId: 10,
            supplierName: "TechCorp",
            unitPrice: 5000,
            totalAmount: 5000,
            expenseType: "CAPEX",
            expectedApproverRole: "IT_DIRECTOR",
            predictedStatus: "PENDING_APPROVAL",
          },
          quickReplies: [],
          catalogOptions: [],
          orderSummaries: [],
          budgetSummaries: [],
        }),
      }),
    );

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);
    await page.fill("#agent-message", "1 notebook");
    await page.click('#agent-order-form button[type="submit"]');
    await expect(page.locator("#agent-artifact-pane progress.artifact-budget-progress")).toBeVisible();
    await expect(page.locator("#agent-artifact-pane")).toContainText("50% comprometido");

    budgetStatus = 403;
    await page.click("#agent-new-conversation-btn");
    await page.fill("#agent-message", "1 notebook novamente");
    await page.click('#agent-order-form button[type="submit"]');
    await expect(page.locator('#agent-artifact-pane button:has-text("Confirmar envio")')).toBeEnabled();
    await expect(page.locator("#agent-artifact-pane progress.artifact-budget-progress")).toHaveCount(0);
    await expect(page.locator("#banner")).not.toHaveClass(/error/);
  });

  test("Slice 2: assistant displays explicit 401 state when disconnected and on 401 conversations API", async ({
    page,
  }) => {
    await page.goto("/#assistant");
    await expect(page.locator("#assistant-auth-host")).toBeVisible();
    await expect(page.locator("#assistant-auth-host")).toContainText("Sessão necessária (401)");
    await expect(page.locator("#assistant-workspace")).toBeHidden();

    await page.route("**/api/agent/conversations*", (route) =>
      route.fulfill({ status: 401, contentType: "application/problem+json", body: "{}" }),
    );
    await connectSession(page, SAMPLE_JWT);
    await expect(page.locator("#assistant-auth-host")).toBeVisible();
    await expect(page.locator("#assistant-auth-host")).toContainText("Sessão necessária (401)");
  });

  test("Slice 2: switching conversation during in-flight /confirm prevents cross-conversation leak", async ({
    page,
  }) => {
    const convA = "aaaa1111-1111-1111-1111-111111111111";
    const convB = "bbbb2222-2222-2222-2222-222222222222";
    await page.route("**/api/agent/conversations?*", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          { conversationId: convA, department: "TI", status: "ACTIVE", updatedAt: "2026-12-28T10:00:00Z" },
          { conversationId: convB, department: "TI", status: "ACTIVE", updatedAt: "2026-12-28T11:00:00Z" },
        ]),
      }),
    );
    await page.route(`**/api/agent/conversations/${convA}`, (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          conversationId: convA,
          department: "TI",
          status: "ACTIVE",
          messages: [
            {
              role: "ASSISTANT",
              responseMode: "CLARIFICATION",
              content: "Prévia A",
              structuredPayload: {
                ruleTriggered: "CONFIRMATION_REQUIRED",
                confirmationPreview: {
                  itemName: "Item A",
                  quantity: 1,
                  supplierId: 1,
                  supplierName: "Forn A",
                  unitPrice: 1000,
                  totalAmount: 1000,
                  expenseType: "OPEX",
                  predictedStatus: "PENDING_APPROVAL",
                },
              },
            },
          ],
        }),
      }),
    );
    await page.route(`**/api/agent/conversations/${convB}`, (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          conversationId: convB,
          department: "TI",
          status: "ACTIVE",
          messages: [{ role: "ASSISTANT", responseMode: "QUERY", content: "Conversa B limpa." }],
        }),
      }),
    );
    await page.route("**/api/budgets*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/agent/orders/confirm", async (route) => {
      await new Promise((resolve) => setTimeout(resolve, 400));
      try {
        await route.fulfill({
          status: 200,
          contentType: "application/json",
          body: JSON.stringify({
            conversationId: convA,
            responseMode: "TRANSACTION",
            purchaseOrderId: 999,
            status: "APPROVED",
            justification: "VAZOU_CONVERSA_A",
            quickReplies: [],
            catalogOptions: [],
            orderSummaries: [],
            budgetSummaries: [],
          }),
        });
      } catch {
        // Request aborted by client on conversation switch.
      }
    });

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);
    await page.click(`#agent-history-list button[data-conversation-id="${convA}"]`);
    await page.click('#agent-artifact-pane button:has-text("Confirmar envio")');
    await page.click(`#agent-history-list button[data-conversation-id="${convB}"]`);
    await expect(page.locator("#agent-chat-thread")).toContainText("Conversa B limpa.");
    await page.waitForTimeout(600);
    await expect(page.locator("#agent-chat-thread")).not.toContainText("VAZOU_CONVERSA_A");
    await expect(page.locator("#agent-chat-thread")).not.toContainText("999");
  });

  test("Slice 2: history panel toggles cleanly on viewport <= 1140px", async ({ page }) => {
    await page.setViewportSize({ width: 1024, height: 768 });
    await page.route("**/api/agent/conversations*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);
    const toggle = page.locator("#agent-history-toggle-btn");
    const panel = page.locator("#agent-history-panel");
    await expect(toggle).toBeVisible();
    await expect(panel).not.toHaveClass(/is-open/);
    await toggle.click();
    await expect(panel).toHaveClass(/is-open/);
    await page.locator(".agent-history-close-btn").click();
    await expect(panel).not.toHaveClass(/is-open/);
  });

  test("Slice 3: Editar no formulário in #assistant opens #manual-order-dialog prefilled with lookups loaded on demand", async ({
    page,
  }) => {
    let catalogCalls = 0;
    let supplierCalls = 0;
    await page.route("**/api/agent/conversations*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/budgets*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/catalog*", (route) => {
      catalogCalls += 1;
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            id: 1,
            itemName: "Notebook Dell",
            sanctioned: true,
            referenceUnitPrice: 6000,
            expenseType: "CAPEX",
            availableInternalQuantity: 1,
          },
        ]),
      });
    });
    await page.route("**/api/suppliers*", (route) => {
      supplierCalls += 1;
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            id: 10,
            name: "TechCorp Brasil",
            status: "ACTIVE",
            infosecCertified: true,
            infosecValid: true,
            dpaSigned: true,
          },
        ]),
      });
    });
    await page.route("**/api/agent/orders/stream", (route) =>
      route.fulfill({ status: 501, contentType: "application/json", body: "{}" }),
    );
    await page.route("**/api/agent/orders", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          conversationId: "conv-prefill-1",
          responseMode: "CLARIFICATION",
          ruleTriggered: "CONFIRMATION_REQUIRED",
          justification: "Revise os dados.",
          confirmationPreview: {
            itemName: "Notebook Dell",
            quantity: 2,
            supplierId: 10,
            supplierName: "TechCorp Brasil",
            maxDeliveryDays: 7,
            unitPrice: 6000,
            totalAmount: 12000,
            expenseType: "CAPEX",
            expectedApproverRole: "IT_DIRECTOR",
            predictedStatus: "PENDING_APPROVAL",
          },
          quickReplies: [],
          catalogOptions: [],
          orderSummaries: [],
          budgetSummaries: [],
        }),
      }),
    );

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);
    expect(catalogCalls).toBe(0);
    await page.fill("#agent-message", "2 notebooks");
    await page.click('#agent-order-form button[type="submit"]');
    await page.click('#agent-artifact-pane button:has-text("Editar no formulário")');

    await expect(page.locator("#manual-order-dialog")).toBeVisible();
    await expect(page.locator("#direct-item")).toHaveValue("Notebook Dell");
    await expect(page.locator("#direct-quantity")).toHaveValue("2");
    await expect(page.locator("#direct-sla")).toHaveValue("7");
    await expect.poll(() => catalogCalls).toBeGreaterThan(0);
    await expect.poll(() => supplierCalls).toBeGreaterThan(0);
    await expect(page.locator("#direct-supplier")).toHaveValue("10");
  });

  test("Slice 3: manual order modal reuses Idempotency-Key on recoverable 500 retry", async ({ page }) => {
    const keys = [];
    let attempt = 0;
    await page.route("**/api/catalog*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/suppliers*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/orders", (route) => {
      if (route.request().method() === "POST") {
        attempt += 1;
        keys.push(route.request().headers()["idempotency-key"]);
        if (attempt === 1) {
          return route.fulfill({
            status: 500,
            contentType: "application/problem+json",
            body: JSON.stringify({ detail: "Falha temporária no servidor." }),
          });
        }
        return route.fulfill({
          status: 201,
          contentType: "application/json",
          body: JSON.stringify({
            id: 505,
            itemName: "Monitor 27",
            quantity: 1,
            totalAmount: 1400,
            expenseType: "CAPEX",
            budgetState: "RESERVED",
            status: "PENDING_APPROVAL",
          }),
        });
      }
      return route.fulfill({ status: 200, contentType: "application/json", body: "[]" });
    });

    await page.goto("/#orders");
    await connectSession(page, SAMPLE_JWT);
    await page.click("#orders-manual-btn");
    await page.fill("#direct-item", "Monitor 27");
    await page.click('#order-form button[type="submit"]');
    await expect(page.locator("#manual-order-feedback")).toContainText("Falha temporária");
    await expect(page.locator("#manual-order-dialog")).toBeVisible();

    await page.click('#order-form button[type="submit"]');
    await expect(page.locator("#manual-order-dialog")).toBeHidden();
    await expect(page.locator(".result-card")).toContainText("#505");
    expect(keys).toHaveLength(2);
    expect(keys[0]).toBeTruthy();
    expect(keys[1]).toBe(keys[0]);
  });

  test("Audit fix 1: sending a new turn while /confirm is in flight warns and does not corrupt confirmation state", async ({
    page,
  }) => {
    let agentTurnCalls = 0;
    let releaseConfirm = null;
    await page.route("**/api/agent/conversations*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/budgets*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/agent/orders/stream", (route) =>
      route.fulfill({ status: 501, contentType: "application/json", body: "{}" }),
    );
    await page.route("**/api/agent/orders", (route) => {
      agentTurnCalls += 1;
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          conversationId: "conv-race-1",
          responseMode: "CLARIFICATION",
          ruleTriggered: "CONFIRMATION_REQUIRED",
          justification: "Revise o pedido.",
          confirmationPreview: {
            itemName: "Monitor 27",
            quantity: 1,
            supplierId: 10,
            supplierName: "TechCorp",
            unitPrice: 1200,
            totalAmount: 1200,
            expenseType: "CAPEX",
            expectedApproverRole: "IT_MANAGER",
            predictedStatus: "PENDING_APPROVAL",
          },
          quickReplies: [],
          catalogOptions: [],
          orderSummaries: [],
          budgetSummaries: [],
        }),
      });
    });
    await page.route("**/api/agent/orders/confirm", async (route) => {
      await new Promise((resolve) => {
        releaseConfirm = resolve;
      });
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          conversationId: "conv-race-1",
          responseMode: "TRANSACTION",
          purchaseOrderId: 808,
          status: "PENDING_APPROVAL",
          totalAmount: 1200,
          justification: "Pedido #808 confirmado.",
          quickReplies: [],
          catalogOptions: [],
          orderSummaries: [],
          budgetSummaries: [],
        }),
      });
    });

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);
    await page.fill("#agent-message", "1 monitor");
    await page.click('#agent-order-form button[type="submit"]');
    await page.click('#agent-artifact-pane button:has-text("Confirmar envio")');

    await page.fill("#agent-message", "Nova mensagem paralela");
    await page.click('#agent-order-form button[type="submit"]');
    await expect(page.locator("#banner")).toContainText("Aguarde a confirmação do pedido em andamento");
    expect(agentTurnCalls).toBe(1);

    releaseConfirm();
    await expect(page.locator("#agent-artifact-pane")).toContainText("Pedido #808 confirmado");
  });

  test("Audit fix 2: #suppliers CRUD modal displays inline role=alert with ruleTriggered without closing dialog", async ({
    page,
  }) => {
    const DIRECTOR_JWT = makeJwt({
      sub: "diretor",
      roles: ["ROLE_IT_DIRECTOR"],
      department_id: "TI",
      exp: Math.floor(Date.now() / 1000) + 3600,
    });
    await page.route("**/api/suppliers", (route) => {
      if (route.request().method() === "POST") {
        return route.fulfill({
          status: 422,
          contentType: "application/problem+json",
          body: JSON.stringify({
            detail: "Fornecedor sem certificação obrigatória.",
            ruleTriggered: "SUPPLIER_INFOSEC_REQUIRED",
          }),
        });
      }
      return route.fulfill({ status: 200, contentType: "application/json", body: "[]" });
    });
    await page.route("**/api/catalog", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/catalog/inclusion-requests", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );

    await page.goto("/#suppliers");
    await connectSession(page, DIRECTOR_JWT);
    await page.getByRole("button", { name: "+ Novo fornecedor" }).click();
    await page.fill("#new-supplier-name", "Inseguro Corp");
    await page.getByRole("button", { name: "Salvar fornecedor" }).click();

    const modalAlert = page.locator("#supplier-create-dialog .modal-inline-feedback");
    await expect(modalAlert).toBeVisible();
    await expect(modalAlert).toHaveAttribute("role", "alert");
    await expect(modalAlert).toContainText("Fornecedor sem certificação obrigatória.");
    await expect(modalAlert).toContainText("SUPPLIER_INFOSEC_REQUIRED");
  });

  test("Audit fix 3: terminal 422 rotates Idempotency-Key in /confirm and submitAgentTurn", async ({ page }) => {
    const turnKeys = [];
    const confirmKeys = [];
    let turnAttempt = 0;
    let confirmAttempt = 0;

    await page.route("**/api/agent/conversations*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/budgets*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/agent/orders/stream", (route) =>
      route.fulfill({ status: 501, contentType: "application/json", body: "{}" }),
    );
    await page.route("**/api/agent/orders", (route) => {
      turnAttempt += 1;
      turnKeys.push(route.request().headers()["idempotency-key"]);
      if (turnAttempt === 1) {
        return route.fulfill({
          status: 422,
          contentType: "application/problem+json",
          body: JSON.stringify({ detail: "Item fora de política.", ruleTriggered: "SHADOW_IT_UNSANCTIONED_TOOL" }),
        });
      }
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          conversationId: "conv-rotate-1",
          responseMode: "CLARIFICATION",
          ruleTriggered: "CONFIRMATION_REQUIRED",
          justification: "Confirme.",
          confirmationPreview: {
            itemName: "Monitor 27",
            quantity: 1,
            supplierId: 10,
            supplierName: "TechCorp",
            unitPrice: 1200,
            totalAmount: 1200,
            expenseType: "CAPEX",
            expectedApproverRole: "IT_MANAGER",
            predictedStatus: "PENDING_APPROVAL",
          },
          quickReplies: [],
          catalogOptions: [],
          orderSummaries: [],
          budgetSummaries: [],
        }),
      });
    });
    await page.route("**/api/agent/orders/confirm", (route) => {
      confirmAttempt += 1;
      confirmKeys.push(route.request().headers()["idempotency-key"]);
      if (confirmAttempt === 1) {
        return route.fulfill({
          status: 422,
          contentType: "application/problem+json",
          body: JSON.stringify({ detail: "Orçamento insuficiente.", ruleTriggered: "INSUFFICIENT_BUDGET" }),
        });
      }
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          conversationId: "conv-rotate-1",
          responseMode: "TRANSACTION",
          purchaseOrderId: 912,
          status: "PENDING_APPROVAL",
          totalAmount: 1200,
          justification: "Pedido #912 criado.",
          quickReplies: [],
          catalogOptions: [],
          orderSummaries: [],
          budgetSummaries: [],
        }),
      });
    });

    await page.goto("/#assistant");
    await connectSession(page, SAMPLE_JWT);
    await page.fill("#agent-message", "Quero Trello");
    await page.click('#agent-order-form button[type="submit"]');
    await expect(page.locator("#banner")).toContainText("SHADOW_IT_UNSANCTIONED_TOOL");

    // Re-submit same message without touching input: key MUST have rotated after terminal 422
    await page.click('#agent-order-form button[type="submit"]');
    await expect(page.locator('#agent-artifact-pane button:has-text("Confirmar envio")')).toBeVisible();
    expect(turnKeys).toHaveLength(2);
    expect(turnKeys[1]).not.toBe(turnKeys[0]);

    // Confirm fails with terminal 422 -> second click MUST use a rotated key
    await page.click('#agent-artifact-pane button:has-text("Confirmar envio")');
    await expect(page.locator(".confirmation-preview-feedback")).toContainText("INSUFFICIENT_BUDGET");
    await page.click('#agent-artifact-pane button:has-text("Confirmar envio")');
    await expect(page.locator("#agent-artifact-pane")).toContainText("Pedido #912 confirmado");
    expect(confirmKeys).toHaveLength(2);
    expect(confirmKeys[1]).not.toBe(confirmKeys[0]);
  });

  test("Wave 1 QA polish: favicon, mobile mark, #assistant empty state, #audit labels/KPIs, #order-drawer clean labels, nowrap badges", async ({
    page,
  }) => {
    const sampleOrder = {
      id: 77,
      requester: "alice",
      department: "TI",
      itemName: "Mouse sem fio",
      quantity: 1,
      unitPrice: 150,
      totalAmount: 150,
      expenseType: "OPEX",
      budgetState: "DEBITED",
      status: "APPROVED",
      supplierId: 1,
      ruleTriggered: "AUTO_APPROVAL_UP_TO_500",
      createdAt: "2026-12-29T10:00:00Z",
      updatedAt: "2026-12-29T10:01:00Z",
    };

    await page.route("**/api/orders**", (route) => {
      const url = route.request().url();
      if (url.includes("/api/orders/77/audit")) {
        return route.fulfill({ status: 200, contentType: "application/json", body: "[]" });
      }
      if (url.includes("/api/orders/77")) {
        return route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify(sampleOrder) });
      }
      return route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify([sampleOrder]) });
    });

    await page.route("**/api/audit*", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            id: 1,
            purchaseOrderId: null,
            requester: "alice",
            decision: "QUERY",
            ruleTriggered: "READ_ONLY_QUERY",
            agentJustification: "Consulta executada.",
            promptTokens: 1000,
            completionTokens: 234,
            estimatedCostUsd: 0.001,
            createdAt: "2026-12-29T10:00:00Z",
          },
          {
            id: 2,
            purchaseOrderId: null,
            requester: "alice",
            decision: "CONFIRMATION_REQUIRED",
            ruleTriggered: "CONFIRMATION_REQUIRED",
            agentJustification: "Aguardando confirmação.",
            promptTokens: 500,
            completionTokens: 0,
            estimatedCostUsd: 0.0005,
            createdAt: "2026-12-29T10:01:00Z",
          },
        ]),
      }),
    );

    await page.route("**/api/agent/conversations*", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({ content: [], page: 0, size: 20, totalElements: 0, hasNext: false }),
      }),
    );

    await page.route("**/api/agent/orders/stream", (route) =>
      route.fulfill({
        status: 200,
        contentType: "text/event-stream",
        body: `event: result\ndata: ${JSON.stringify({
          conversationId: "conv-empty-1",
          responseMode: "QUERY",
          purchaseOrderId: null,
          status: null,
          totalAmount: 0,
          ruleTriggered: "READ_ONLY_QUERY",
          justification: "Resposta do teste.",
          quickReplies: [],
          catalogOptions: [],
          orderSummaries: [],
          budgetSummaries: [],
        })}\n\n`,
      }),
    );

    // 1. SVG data-URI favicon + mobile brand mark SVG
    await page.goto("/#orders");
    const faviconHref = await page.locator('link[rel="icon"]').getAttribute("href");
    expect(faviconHref).toMatch(/^data:image\/svg\+xml,/);
    await expect(page.locator(".mobile-brand .brand-mark svg")).toHaveCount(1);
    await expect(page.locator(".mobile-brand .brand-dot")).toHaveCount(0);

    // 2. #order-drawer clean PT-BR labels (no "(OPEX) (OPEX)", no "(DEBITED)" outside tech details)
    await connectSession(page, SAMPLE_JWT);
    await page.locator("table tbody tr").first().click();
    const drawer = page.locator("#order-drawer");
    await expect(drawer).toBeVisible();
    const mainGridText = await drawer.locator(".drawer-body > .detail-grid").textContent();
    expect(mainGridText).toContain("Custeio (OPEX)");
    expect(mainGridText).not.toContain("(OPEX) (OPEX)");
    expect(mainGridText).toContain("Debitado");
    expect(mainGridText).not.toContain("(DEBITED)");
    await page.locator("#order-tech-details > summary").click();
    await expect(page.locator("#order-tech-details")).toContainText("OPEX");
    await expect(page.locator("#order-tech-details")).toContainText("DEBITED");
    await page.keyboard.press("Escape");

    // 3. #audit translated decisions, PT-BR token separator, nowrap badges
    await page.goto("/#audit");
    await expect(page.locator('[data-kpi="audit-tokens"]')).toHaveText("1.734");
    await expect(page.locator("table")).toContainText("Consulta");
    await expect(page.locator("table")).toContainText("Confirmação necessária");
    await expect(page.locator("table")).not.toContainText("Confirmation Required");
    const badgeWrap = await page
      .locator(".badge")
      .first()
      .evaluate((el) => getComputedStyle(el).whiteSpace);
    expect(badgeWrap).toBe("nowrap");

    // 4. #assistant empty state visible when empty, hidden once first message arrives
    await page.goto("/#assistant");
    await expect(page.locator("#agent-chat-thread")).toBeEmpty();
    const emptyState = page.locator("#assistant-empty-state");
    await expect(emptyState).toBeVisible();
    await expect(emptyState).toContainText("Como posso ajudar com suas compras hoje?");
    await page.fill("#agent-message", "Qual meu orçamento?");
    await page.click('#agent-order-form button[type="submit"]');
    await expect(page.locator("#agent-chat-thread")).toContainText("Resposta do teste.");
    await expect(emptyState).toBeHidden();
  });

  test("Homepage and Federated Login: public landing page, GitHub/Google SSO buttons, errors, open-redirect guard, and logout", async ({
    page,
  }) => {
    let meAuthenticated = false;
    let providersPayload = { github: true, google: true };
    let logoutCalls = 0;

    await page.route("**/api/**", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/auth/providers", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify(providersPayload) }),
    );
    await page.route("**/api/auth/me", (route) => {
      if (!meAuthenticated) {
        return route.fulfill({
          status: 401,
          contentType: "application/problem+json",
          body: JSON.stringify({ status: 401, detail: "Sessão ausente" }),
        });
      }
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          authenticated: true,
          sub: "joao.corp.com",
          displayName: "João Silva",
          email: "joao@corp.com",
          provider: "GITHUB",
          departmentId: "TI",
          roles: ["IT_MANAGER"],
          primaryRole: "IT_MANAGER",
          expiresAt: new Date(Date.now() + 3600_000).toISOString(),
        }),
      });
    });
    await page.route("**/api/auth/logout", (route) => {
      logoutCalls += 1;
      meAuthenticated = false;
      return route.fulfill({ status: 204 });
    });

    // 1. Unauthenticated root renders public Homepage without sidebar
    await page.goto("/");
    await expect(page.locator("body")).toHaveClass(PUBLIC_ROUTE_CLASS_RE);
    await expect(page.locator("#home-hero-title")).toContainText("Compras de TI com IA e regras que nunca alucinam.");
    await expect(page.locator("#sidebar")).toBeHidden();
    await expect(page.locator(".home-module-card")).toHaveCount(6);
    await expect(page.locator(".home-doa-row")).toHaveCount(5);
    await expect(page.locator("#public-banner-wrap")).not.toHaveAttribute("aria-live");

    // 2. Navigate to #login and verify GitHub & Google SSO buttons (zero JWT textarea!)
    await page.click("#home-primary-cta");
    await expect(page).toHaveURL(LOGIN_HASH_RE);
    await expect(page.locator("#login-token-input")).toHaveCount(0);
    await expect(page.locator("#login-github-btn")).toHaveAttribute(
      "href",
      "/oauth2/authorization/github?next=assistant",
    );
    await expect(page.locator("#login-google-btn")).toHaveAttribute(
      "href",
      "/oauth2/authorization/google?next=assistant",
    );

    // Mobile layout sanity (390x844) without horizontal overflow
    await page.setViewportSize({ width: 390, height: 844 });
    const loginOverflow = await page.evaluate(
      () => document.documentElement.scrollWidth > document.documentElement.clientWidth,
    );
    expect(loginOverflow).toBe(false);
    await page.setViewportSize({ width: 1280, height: 800 });

    // 3. Open-redirect guard on ?next=
    for (const unsafeNext of [
      "https://evil.example",
      "//evil.example",
      "javascript:alert(1)",
      "orders/extra",
      "home",
    ]) {
      await page.goto(`/#login?next=${encodeURIComponent(unsafeNext)}`);
      await expect(page.locator("#login-github-btn")).toHaveAttribute(
        "href",
        "/oauth2/authorization/github?next=assistant",
      );
    }

    // 4. Disabled providers render clear status pills
    providersPayload = { github: false, google: false };
    await page.goto("/#login?error=oauth_failed");
    await expect(page.locator("#login-error")).toContainText("Não foi possível concluir a autenticação");
    await expect(page.locator("#login-github-btn")).toBeDisabled();
    await expect(page.locator("#login-google-btn")).toBeDisabled();

    providersPayload = { github: true, google: false };
    await page.goto("/#login?error=account_disabled");
    await expect(page.locator("#login-error")).toContainText("conta federada está desativada");
    await expect(page.locator("#login-github-btn")).toBeEnabled();
    await expect(page.locator("#login-google-btn")).toBeDisabled();

    // 5. Unauthorized 401 CTA in #orders preserves ?next=orders
    providersPayload = { github: true, google: true };
    await page.route("**/api/orders*", (route) =>
      route.fulfill({ status: 401, contentType: "application/problem+json", body: JSON.stringify({ detail: "Auth" }) }),
    );
    await page.goto("/#orders");
    await page.getByRole("link", { name: "Ir para login" }).click();
    await expect(page).toHaveURL(LOGIN_ORDERS_HASH_RE);
    await expect(page.locator("#login-github-btn")).toHaveAttribute("href", "/oauth2/authorization/github?next=orders");

    // 6. Authenticated root (/) lands directly in #assistant and logout clears cookie session
    meAuthenticated = true;
    await page.goto("/");
    await expect(page.locator("body")).not.toHaveClass(PUBLIC_ROUTE_CLASS_RE);
    await expect(page.locator("#assistant-workspace")).toBeVisible();
    await expect(page.locator("#session-chip")).toContainText("João Silva");

    await page.goto("/#login");
    await expect(page.locator("#login-active-session")).toBeVisible();
    await page.locator("#login-active-session").getByRole("button", { name: "Sair" }).click();
    expect(logoutCalls).toBe(1);
    await expect(page).toHaveURL(HOME_HASH_RE);
    await expect(page.locator("body")).toHaveClass(PUBLIC_ROUTE_CLASS_RE);
  });

  test("PROCU-59: displays IT_COORDINATOR tier in home DoA, login roles, and approvals warning UX", async ({
    page,
  }) => {
    await page.route("**/api/auth/providers", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({ github: true, google: false }),
      }),
    );
    await page.route("**/api/auth/me", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          authenticated: true,
          sub: "coord-ti",
          displayName: "Coord TI",
          email: "coord@corp.local",
          provider: "GITHUB",
          departmentId: "TI",
          roles: ["IT_COORDINATOR"],
          primaryRole: "IT_COORDINATOR",
          expiresAt: new Date(Date.now() + 3600_000).toISOString(),
        }),
      }),
    );
    await page.route("**/api/orders*", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            id: 901,
            requester: "alice",
            department: "TI",
            itemName: "Dock USB",
            quantity: 1,
            totalAmount: 3500.0,
            expenseType: "CAPEX",
            status: "PENDING_APPROVAL",
            requiredApproverRole: "IT_MANAGER",
            budgetState: "RESERVED",
            ruleTriggered: "MANAGER_APPROVAL_UP_TO_5000",
            createdAt: new Date().toISOString(),
            holdExpiresAt: new Date(Date.now() + 3600_000 * 12).toISOString(),
          },
        ]),
      }),
    );

    await page.goto("/#home");
    await expect(page.locator("#governanca")).toContainText("Coordenador de TI (N0)");
    await expect(page.locator("#governanca")).toContainText("COORDINATOR_APPROVAL_UP_TO_2000");

    await page.goto("/#login");
    await page.locator("#login-active-session").waitFor({ state: "visible" });

    await page.goto("/#approvals");
    await expect(page.locator("#app-root")).toContainText("Gestor de TI");
    await expect(page.locator("#app-root")).toContainText("Aviso prévio de alçada");
    await expect(page.locator("#app-root")).toContainText("Coordenador de TI (IT_COORDINATOR)");
  });

  test("PROCU-58: operational user sees only request flow, blocks management routes/APIs, and omits null badges", async ({
    page,
  }) => {
    const forbiddenCalls = [];
    page.on("request", (req) => {
      const url = req.url();
      if (
        url.includes("/api/budgets") ||
        url.includes("/api/inventory") ||
        url.includes("/api/suppliers") ||
        url.includes("/api/audit")
      ) {
        forbiddenCalls.push(url);
      }
    });

    await page.route("**/api/auth/me", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          authenticated: true,
          sub: "emp-ti",
          displayName: "Suporte N1",
          email: "n1@corp.local",
          provider: "GITHUB",
          departmentId: "TI",
          roles: ["ROLE_EMPLOYEE"],
          primaryRole: "EMPLOYEE",
          expiresAt: new Date(Date.now() + 3600_000).toISOString(),
        }),
      }),
    );
    await page.route("**/api/agent/conversations*", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/catalog*", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            id: 1,
            itemName: "Monitor 27 polegadas",
            category: "HARDWARE",
            capabilityKey: "hardware_monitor",
            billingCycle: "ONE_TIME",
            dataClassification: "INTERNAL",
            sanctioned: true,
            referenceUnitPrice: null,
            expenseType: null,
            availableInternalQuantity: null,
            activeQuotesCount: null,
          },
        ]),
      }),
    );
    await page.route("**/api/orders/101", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          id: 101,
          requester: "emp-ti",
          department: "TI",
          itemName: "Monitor 27 polegadas",
          quantity: 1,
          totalAmount: 1800,
          expenseType: "CAPEX",
          status: "PENDING_APPROVAL",
          requiredApproverRole: "IT_COORDINATOR",
          budgetState: "RESERVED",
          ruleTriggered: "COORDINATOR_APPROVAL_UP_TO_2000",
          createdAt: new Date().toISOString(),
          updatedAt: new Date().toISOString(),
        }),
      }),
    );
    await page.route("**/api/orders*", (route) => {
      if (route.request().url().endsWith("/101")) return route.continue();
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            id: 101,
            requester: "emp-ti",
            department: "TI",
            itemName: "Monitor 27 polegadas",
            quantity: 1,
            totalAmount: 1800,
            expenseType: "CAPEX",
            status: "PENDING_APPROVAL",
            requiredApproverRole: "IT_COORDINATOR",
            budgetState: "RESERVED",
            ruleTriggered: "COORDINATOR_APPROVAL_UP_TO_2000",
            createdAt: new Date().toISOString(),
            updatedAt: new Date().toISOString(),
          },
        ]),
      });
    });

    // Attempting #resources redirects to #assistant without calling management APIs
    await page.goto("/#resources");
    await expect(page).toHaveURL(ASSISTANT_HASH_RE);
    await expect(page.locator('.nav-btn[data-view="approvals"]')).toBeHidden();
    await expect(page.locator('.nav-btn[data-view="resources"]')).toBeHidden();
    await expect(page.locator('.nav-btn[data-view="suppliers"]')).toBeHidden();
    await expect(page.locator('.nav-btn[data-view="audit"]')).toBeHidden();
    await expect(page.locator("#banner")).toContainText("Área gerencial restrita");

    // Own order drawer skips /api/audit/orders/* and omits audit link, and manual order modal skips /api/suppliers
    await page.click('.nav-btn[data-view="orders"]');
    await page.locator("#orders-manual-btn").click();
    await page.locator("#manual-order-dialog[open]").waitFor({ state: "visible" });
    await page.locator("#direct-item").fill("Monitor 27 polegadas");
    await page.locator("#direct-item").dispatchEvent("input");
    await expect(page.locator("#manual-order-dialog")).not.toContainText("Sem estoque interno");
    await page.keyboard.press("Escape");

    await page.locator("table tbody tr").first().click();
    await page.locator("#order-drawer[open]").waitFor({ state: "visible" });
    await expect(page.locator("#order-drawer")).not.toContainText("Ver trilha de auditoria");

    expect(forbiddenCalls).toEqual([]);
  });
});
