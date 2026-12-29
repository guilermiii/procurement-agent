# Catálogo de Ferramentas do Agente (`@Tool`) — Procurement Agent

Documentação detalhada das **7 `@Tool`s** expostas em `src/main/java/com/portfolio/procurement/agent/tools/ProcurementTools.java`, separando explicitamente o que o LLM controla (`@ToolParam`) do que o backend injeta via `ToolContext` (**fronteira *untrusted***).

---

## 1. Matriz das 7 Tools

| Tool | Parâmetros visíveis ao LLM (`@ToolParam`) | Contexto blindado (`ToolContext`) | Modo `QUERY` | Modo `TRANSACTION` | Efeito colateral | Regras / `RuleCode` |
| :--- | :--- | :--- | :---: | :---: | :--- | :--- |
| `searchCatalog` | `query` (`String`), `limit` (`Integer`, opcional) | `turnCollector` | Sim | Sim | Somente leitura (lexical + `pgvector` híbrido) | `RN-02` |
| `checkInternalInventoryAndCatalog` | `itemName` (`String`) | `turnCollector` | Sim | Sim | Somente leitura (homologação, alternativas Shadow IT, estoque/pool SaaS) | `RN-02`, `RN-03` |
| `listQuotesForItem` | `itemName` (`String`) | — | Sim | Sim | Somente leitura (cotações `ACTIVE`, elegibilidade InfoSec UTC, preço/prazo) | `RN-04`, `RN-05`, `RN-06`, `RN-07` |
| `getDepartmentBudgets` | *(nenhum)* | `department`, `turnCollector` | Sim | Sim | Somente leitura (saldos `CAPEX`/`OPEX` do departamento autenticado) | `RN-00`, `RN-09`, `RN-10` |
| `listMyOrders` | `orderId` (`Long`, opcional), `limit` (`Integer`, opcional, máx. `10`) | `requester`, `turnCollector` | Sim | Sim | Somente leitura (filtra estritamente por `jwt.sub`) | `RN-00`, `RN-21` |
| `reportPolicyRejection` | `ruleCode` (`String`, allowlist fechada), `reason` (`String`, máx. `500` chars) | `responseMode`, `turnCollector` | **Bloqueada** (*fail-closed*) | Sim | Registra sinal determinístico no `TurnContextCollector` (**0 POs criadas**) | `RN-19` |
| `submitPurchaseOrder` | `itemName` (`String`), `quantity` (`Integer`, máx. `10.000`), `supplierId` (`Long`, opcional), `maxDeliveryDays` (`Integer`, opcional), `justification` (`String`, obrigatório — padrão `@ToolParam` `required = true`) | `idempotencyKey`, `requester`, `department`, `requestHash`, `submittedGuard`, `turnCollector`, `responseMode`, `beneficiaryTeam`, `requireConfirmationPreview`, `isMultiTurn` | **Bloqueada** | Sim *(máx. 1 chamada/turno)* | Chama `OrderService.createOrderForAgent` (ou gera preview se `requireConfirmationPreview = true`) | `RN-01`..`RN-12`, `RN-15`, `RN-16`, `RN-24` |

---

## 2. Allowlist Fechada de `reportPolicyRejection` (`RN-19`)

Sincronizada automaticamente com `RuleCode.agentReportable() == true` (validada por `RuleCodeTest`):

1. `POLICY_SPLIT_ORDER_ATTEMPT`
2. `SUPPLIER_BLOCKED`
3. `MINIMUM_THREE_QUOTES_REQUIRED`
4. `PROMPT_INJECTION_BLOCKED`
5. `SHADOW_IT_UNSANCTIONED_TOOL`
6. `INTERNAL_STOCK_OR_LICENSE_AVAILABLE`
7. `DEPARTMENT_NOT_ALLOWED`
8. `EXCEEDS_MAX_LIMIT`
9. `INSUFFICIENT_BUDGET`

> `APPROVED`, `PENDING_APPROVAL` e `GATEWAY_TIMEOUT` **nunca** são aceitos. Razões têm caracteres `[\r\n\t\p{Cntrl}]+` sanitizados e são truncadas em `500` caracteres.

---

## 3. Garantias de Isolamento

- **Identidade e dinheiro fora do LLM:** `requester`, `department`, `idempotencyKey`, `requestHash`, `unitPrice`, `totalAmount`, `expenseType` e `approverRole` **nunca** são `@ToolParam`.
- **Guard de chamada única:** `CTX_SUBMITTED_GUARD` (`AtomicBoolean`) garante que `submitPurchaseOrder` execute no máximo **1 vez** por turno.
- **Sem mutação direta em repositório:** validado por `ArchitectureTest.agentToolsShouldNotMutateRepositoriesDirectly`.
- **Sem `@Transactional` atravessando chamada ao LLM:** validado por `ArchitectureTest.procurementAgentShouldNeverHoldTransactionalAcrossLlmCalls` e `noExternalClientsInsideTransactional`.
