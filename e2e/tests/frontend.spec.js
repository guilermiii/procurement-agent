const { test, expect } = require("@playwright/test");

function makeJwt(payload) {
  const header = Buffer.from(JSON.stringify({ alg: "HS256", typ: "JWT" })).toString("base64url");
  const body = Buffer.from(JSON.stringify(payload)).toString("base64url");
  return `${header}.${body}.signature`;
}

const SAMPLE_JWT = makeJwt({
  sub: "joao",
  role: "IT_MANAGER",
  department_id: "TI",
  exp: Math.floor(Date.now() / 1000) + 3600,
});

const EXPIRED_JWT = makeJwt({
  sub: "maria",
  role: "IT_DIRECTOR",
  department_id: "TI",
  exp: Math.floor(Date.now() / 1000) - 60,
});

async function connectSession(page, token) {
  await page.click("#session-chip");
  await page.fill("#session-token-input", token);
  await page.click("#session-save-btn");
}

test.describe("Procurement Agent Minimalist Frontend E2E", () => {
  test("1. JWT session chip: displays claims, expiry state, saves and clears token", async ({ page }) => {
    await page.route("**/api/**", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );

    await page.goto("/");
    await expect(page.locator("#session-chip")).toContainText("Conectar sessão");

    await connectSession(page, SAMPLE_JWT);
    const stored = await page.evaluate(() => sessionStorage.getItem("procurement_jwt"));
    expect(stored).toBe(SAMPLE_JWT);
    await expect(page.locator("#session-chip")).toContainText("joao");
    await expect(page.locator("#session-chip")).toContainText("Gestor de TI");
    await expect(page.locator("#session-chip")).toContainText("TI");
    await expect(page.locator("#session-chip")).toContainText("Ativa");

    await connectSession(page, "not-a-jwt");
    await expect(page.locator("#session-chip")).toContainText("Token inválido");
    await expect(page.locator("#session-chip")).toHaveClass(/session-chip--expired/);

    await connectSession(page, EXPIRED_JWT);
    await expect(page.locator("#session-chip")).toContainText("Expirada");

    await page.click("#session-chip");
    await page.click("#session-clear-btn");
    const cleared = await page.evaluate(() => sessionStorage.getItem("procurement_jwt"));
    expect(cleared).toBeNull();
    await expect(page.locator("#session-chip")).toContainText("Conectar sessão");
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

  test("3. Direct order form sends Idempotency-Key and renders PT-BR status label", async ({ page }) => {
    let capturedIdempotencyKey = null;

    await page.route("**/api/orders", async (route) => {
      if (route.request().method() === "POST") {
        capturedIdempotencyKey = route.request().headers()["idempotency-key"];
        return route.fulfill({
          status: 201,
          contentType: "application/json",
          body: JSON.stringify({
            id: 42,
            status: "APPROVED",
            totalAmount: 350.0,
            ruleTriggered: "AUTO_APPROVAL_UP_TO_500",
            justification: "Aprovado automaticamente.",
          }),
        });
      }
      return route.fulfill({ status: 200, contentType: "application/json", body: "[]" });
    });

    await page.goto("/");
    await connectSession(page, SAMPLE_JWT);

    const directForm = page.locator("form").first();
    await directForm.locator('input[name="requester"]').fill("joao");
    await directForm.locator('input[name="department"]').fill("TI");
    await directForm.locator('input[name="itemName"]').fill("Mouse Ergonomico");
    await directForm.locator('input[name="quantity"]').fill("1");
    await directForm.locator('button[type="submit"]').click();

    expect(capturedIdempotencyKey).toBeTruthy();
    await expect(page.locator("body")).toContainText("Aprovado");
    await expect(page.locator("body")).toContainText("AUTO_APPROVAL_UP_TO_500");
  });

  test("4. Agent order form submits natural language request to /api/agent/orders", async ({ page }) => {
    await page.route("**/api/orders", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );
    await page.route("**/api/agent/orders", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          purchaseOrderId: 99,
          status: "REJECTED",
          totalAmount: 0,
          promptTokens: 80,
          completionTokens: 40,
          justification: "Shadow IT detectado: use Jira Software.",
        }),
      }),
    );

    await page.goto("/");
    await connectSession(page, SAMPLE_JWT);

    const agentForm = page.locator("form").nth(1);
    await agentForm.locator('input[name="requester"]').fill("joao");
    await agentForm.locator('textarea[name="message"]').fill("Quero comprar Trello gratuito para o time");
    await agentForm.locator('button[type="submit"]').click();

    await expect(page.locator("body")).toContainText("Shadow IT");
    await expect(page.locator("body")).toContainText("Rejeitado");
    await expect(page.locator("body")).toContainText("99");
  });

  test("5. Unauthorized UX shows guided 401 empty state across all 4 views without JWT", async ({ page }) => {
    await page.route("**/api/**", (route) =>
      route.fulfill({
        status: 401,
        contentType: "application/problem+json",
        body: JSON.stringify({ title: "Unauthorized", status: 401, detail: "Missing Bearer token" }),
      }),
    );

    for (const view of ["orders", "approvals", "resources", "audit"]) {
      await page.goto(`/#${view}`);
      await expect(page.locator("body")).toContainText("Sessão necessária (401)");
      await expect(page.getByRole("button", { name: "Conectar sessão" }).first()).toBeVisible();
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

    await page.goto("/");
    await connectSession(page, SAMPLE_JWT);

    const directForm = page.locator("form").first();
    await directForm.locator('input[name="requester"]').fill("joao");
    await directForm.locator('input[name="department"]').fill("TI");
    await directForm.locator('input[name="itemName"]').fill("Trello");
    await directForm.locator('input[name="quantity"]').fill("1");
    await directForm.locator('button[type="submit"]').click();

    const banner = page.locator("#banner");
    await expect(banner).toBeVisible();
    await expect(banner).toHaveAttribute("role", "alert");
    await expect(banner).toHaveClass(/error/);
    await expect(banner).toContainText("Shadow IT: ferramenta não homologada");
    await expect(banner).toContainText("SHADOW_IT_UNSANCTIONED_TOOL");

    await page.click("#banner-dismiss");
    await expect(banner).toHaveClass(/hidden/);
  });

  test("6b. Approvals master-detail inbox handles inline approval, SoD warning, Hold TTL, and XSS safely", async ({
    page,
  }) => {
    const xssItem = '<img src=x onerror="window.__xss=1">Notebook';
    const holdExpiresAt = new Date(Date.now() + 12 * 3600 * 1000).toISOString();
    let dialogOpened = false;
    page.on("dialog", async (dialog) => {
      dialogOpened = true;
      await dialog.dismiss();
    });

    await page.route("**/api/orders", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            id: 77,
            itemName: xssItem,
            requester: "joao",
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
            holdExpiresAt: null,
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
    await expect(page.locator("body")).toContainText("Aviso prévio de SoD");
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

    // Keyboard shortcuts J/K, R, Esc and quick chips
    await page.keyboard.press("j");
    await expect(page.locator(".detail-title")).toContainText("Monitor 27");
    await page.keyboard.press("k");
    await expect(page.locator(".detail-title")).toContainText("Notebook");
    await page.keyboard.press("r");
    await expect(page.locator("#inline-reject-reason")).toBeVisible();
    await page.getByRole("button", { name: "Fora do orçamento" }).click();
    await expect(page.locator("#inline-reject-reason")).toHaveValue("Fora do orçamento");
    await page.keyboard.press("Escape");
    await expect(page.locator("#inline-reject-reason")).toBeHidden();
  });

  test("7. Resources view handles partial failure (budgets ok, inventory 500)", async ({ page }) => {
    await page.route("**/api/budgets", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            department: "TI",
            expenseType: "OPEX",
            totalBudget: 50000,
            availableBudget: 40000,
            reservedBudget: 5000,
            spentBudget: 5000,
          },
        ]),
      }),
    );
    await page.route("**/api/inventory", (route) =>
      route.fulfill({ status: 500, contentType: "application/json", body: '{"detail":"DB error"}' }),
    );

    await page.goto("/#resources");
    await expect(page.locator("body")).toContainText("Custeio (OPEX)");
    await expect(page.locator("body")).toContainText("DB error");
  });

  test("8. Audit view filters by order ID and clears filter", async ({ page }) => {
    let filteredCalled = false;
    await page.route("**/api/audit", (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            id: 1,
            purchaseOrderId: 10,
            decision: "APPROVED",
            ruleTriggered: "AUTO_APPROVAL_UP_TO_500",
            promptTokens: 50,
            completionTokens: 30,
            estimatedCostUsd: 0.00012,
          },
        ]),
      }),
    );
    await page.route("**/api/audit/orders/10", (route) => {
      filteredCalled = true;
      return route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify([
          {
            id: 1,
            purchaseOrderId: 10,
            decision: "APPROVED",
            ruleTriggered: "AUTO_APPROVAL_UP_TO_500",
            promptTokens: 50,
            completionTokens: 30,
            estimatedCostUsd: 0.00012,
          },
        ]),
      });
    });

    await page.goto("/#audit");
    await expect(page.locator("body")).toContainText("Aprovação automática (até R$ 500)");
    await expect(page.locator("body")).toContainText("AUTO_APPROVAL_UP_TO_500");

    await page.fill('input[placeholder="Filtrar por ID do pedido"]', "10");
    await page.getByRole("button", { name: "Filtrar" }).click();
    expect(filteredCalled).toBe(true);

    await page.getByRole("button", { name: "Limpar" }).click();
    await expect(page.locator('input[placeholder="Filtrar por ID do pedido"]')).toHaveValue("");
  });
});
