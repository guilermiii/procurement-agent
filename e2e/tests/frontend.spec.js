const { test, expect } = require("@playwright/test");

const SAMPLE_JWT = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiJqb2FvIn0.signature";

test.describe("Procurement Agent Minimalist Frontend E2E", () => {
  test("1. JWT session flow: saves token in sessionStorage and clears it", async ({ page }) => {
    await page.route("**/api/**", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );

    await page.goto("/");
    await page.fill("#jwt-input", SAMPLE_JWT);
    await page.click("#save-token-btn");

    const stored = await page.evaluate(() => sessionStorage.getItem("procurement_jwt"));
    expect(stored).toBe(SAMPLE_JWT);

    await page.fill("#jwt-input", "");
    await page.click("#save-token-btn");
    const cleared = await page.evaluate(() => sessionStorage.getItem("procurement_jwt"));
    expect(cleared).toBeNull();
  });

  test("2. Hash navigation switches views and supports deep-link", async ({ page }) => {
    await page.route("**/api/**", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: "[]" }),
    );

    await page.goto("/#audit");
    await expect(page).toHaveURL(/#audit$/);
    await expect(page.locator('.nav-btn[data-view="audit"]')).toHaveClass(/active/);

    await page.click('.nav-btn[data-view="resources"]');
    await expect(page).toHaveURL(/#resources$/);

    await page.click('.nav-btn[data-view="approvals"]');
    await expect(page).toHaveURL(/#approvals$/);

    await page.click('.nav-btn[data-view="orders"]');
    await expect(page).toHaveURL(/#orders$/);
  });

  test("3. Direct order form sends Idempotency-Key and renders result card", async ({ page }) => {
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
    await page.fill("#jwt-input", SAMPLE_JWT);
    await page.click("#save-token-btn");

    const directForm = page.locator("form").first();
    await directForm.locator('input[name="requester"]').fill("joao");
    await directForm.locator('input[name="department"]').fill("TI");
    await directForm.locator('input[name="itemName"]').fill("Mouse Ergonomico");
    await directForm.locator('input[name="quantity"]').fill("1");
    await directForm.locator('button[type="submit"]').click();

    expect(capturedIdempotencyKey).toBeTruthy();
    await expect(page.locator("body")).toContainText("APPROVED");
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
    await page.fill("#jwt-input", SAMPLE_JWT);
    await page.click("#save-token-btn");

    const agentForm = page.locator("form").nth(1);
    await agentForm.locator('input[name="requester"]').fill("joao");
    await agentForm.locator('textarea[name="message"]').fill("Quero comprar Trello gratuito para o time");
    await agentForm.locator('button[type="submit"]').click();

    await expect(page.locator("body")).toContainText("Shadow IT");
    await expect(page.locator("body")).toContainText("99");
  });

  test("5. Unauthorized UX shows readable 401 message across all 4 views without JWT", async ({ page }) => {
    await page.route("**/api/**", (route) =>
      route.fulfill({
        status: 401,
        contentType: "application/problem+json",
        body: JSON.stringify({ title: "Unauthorized", status: 401, detail: "Missing Bearer token" }),
      }),
    );

    for (const view of ["orders", "approvals", "resources", "audit"]) {
      await page.goto(`/#${view}`);
      await expect(page.locator("body")).toContainText(/401|Unauthorized|token/i);
    }
  });

  test("6. Resources view handles partial failure (budgets ok, inventory 500)", async ({ page }) => {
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
    await expect(page.locator("body")).toContainText("OPEX");
    await expect(page.locator("body")).toContainText("DB error");
  });

  test("7. Audit view filters by order ID and clears filter", async ({ page }) => {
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
    await expect(page.locator("body")).toContainText("AUTO_APPROVAL_UP_TO_500");

    await page.fill('input[placeholder="Filtrar por ID do pedido"]', "10");
    await page.getByRole("button", { name: "Filtrar" }).click();
    expect(filteredCalled).toBe(true);

    await page.getByRole("button", { name: "Limpar" }).click();
    await expect(page.locator('input[placeholder="Filtrar por ID do pedido"]')).toHaveValue("");
  });
});
