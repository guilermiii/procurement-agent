# Especificação Técnica e Funcional — IT Procurement Agent V2 (Hardened)

> **Status:** Referência histórica da V2 *(pós-Auditoria Red-Team; evoluções V3 — OAuth2/JWT, TTL de Budget Hold, Actuator/Prometheus/OTel e gestão RBAC de fornecedores/catálogo/cotações — estão refletidas em [business-rules.md](business/business-rules.md), [ADR-0002](adr/0002-backend-stack-and-architecture.md) e [README.md](../README.md))*  
> **Domínio:** Compras Corporativas do Departamento de TI (*Intake-to-Order*)  
> **Stack (V2):** Java 25 · Spring Boot 3.4.5 · Spring AI 1.0.0 (DeepSeek) · PostgreSQL 17 · Flyway  
> **Padrão Arquitetural:** *Thin Agent / Fat Platform* ("O LLM propõe; o motor determinístico dispõe")

---

## 1. Visão Geral e Princípios Inegociáveis

O **IT Procurement Agent V2** evolui o MVP atual para um motor corporativo de compras de Tecnologia da Informação, combinando **triagem conversacional por IA** com **governança financeira, patrimonial (ITAM/SAM) e de segurança da informação (InfoSec/LGPD) 100% determinística em Java**.

### Invariantes Arquiteturais
1. **Zero Confiança Financeira ou de Identidade no LLM:** O LLM nunca decide nem informa `totalAmount`, `idempotencyKey` ou `requester` nas tools. Preço, TCV (*Total Contract Value*), classificação contábil (`CAPEX`/`OPEX`), disponibilidade de orçamento e alçada são calculados exclusivamente pelo backend a partir do PostgreSQL, e a resposta HTTP estruturada do agente é sempre derivada da entidade `PurchaseOrder` persistida (nunca de regex sobre texto livre do modelo).
2. **Idempotência Ponta a Ponta (Agente, API Direta e HITL):** A validação de `Idempotency-Key` + hash `SHA-256` canônico ocorre **na entrada** tanto de `POST /api/agent/orders` (antes de invocar o LLM, evitando gasto duplicado de tokens e preservando `409 Conflict`) quanto de `POST /api/orders`. Corridas simultâneas com mesmo payload retornam `200 OK` (nunca falso `409`), e decisões humanas repetidas também são idempotentes.
3. **Ordem Global Acíclica de Locks e *Budget Hold* Transacional:**
   - Na criação de pedidos elegíveis à compra (`createOrder`): `pg_advisory_xact_lock(hashtext(lower(trim(requester))))` → `SELECT ... FROM budgets WHERE department = 'TI' AND expense_type = :type FOR UPDATE` → `INSERT INTO purchase_orders`.
   - Na decisão humana (`decideApproval`): `SELECT ... FROM purchase_orders WHERE id = :id FOR NO KEY UPDATE` → revalidação de status/`budget_state == RESERVED` → `SELECT ... FROM budgets ... FOR UPDATE`.
   - Essa hierarquia impede duplo débito, corrupção cruzada de `reserved_budget`, race condition cross-bucket (`CAPEX`/`OPEX`) na janela de 24h e *self-deadlock* de Foreign Key no PostgreSQL 17.
4. **Segurança e Deduplicação Antes do Preço:** Ferramentas não homologadas (*Shadow IT*), itens já disponíveis no estoque interno / pool de licenças corporativas ou fornecedores SaaS/Cloud sem conformidade InfoSec/LGPD para dados sensíveis são barrados antes de qualquer compra externa, mesmo que custem menos de R$ 500,00.
5. **Relógio Canônico em UTC (`java.time.Clock`) e Auditoria Imutável Sem Transações Aninhadas:** Todo cálculo temporal (janela móvel de 24h, expiração SOC 2 `LocalDate.now(clock)` e `createdAt`/`updatedAt` das entidades) utiliza um bean `Clock` em **UTC**. Toda decisão (incluindo tentativas negadas de aprovação por *SoD* ou cargo via `noRollbackFor`, sem `Propagation.REQUIRES_NEW`) grava registro em `audit_logs` com tokens e custo estimado real.

---

## 2. Diagramas End-to-End (Mermaid)

### 2.1 Fluxo End-to-End (Intake Conversacional, Pipeline Bifásico Determinístico e HITL)

```mermaid
flowchart TD
    User(["Solicitante de TI"]) -->|"POST /api/agent/orders (Idempotency-Key)"| AgentCtrl["AgentController"]
    DirectClient(["Sistema / API Direta"]) -->|"POST /api/orders (Idempotency-Key)"| OrderCtrl["OrderController"]

    AgentCtrl --> AgentIdemp{"IdempotencyService (SHA-256 AGENT)"}
    AgentIdemp -->|"Mesmo hash"| ReplayAgent["Retorna AgentOrderResponse Salvo (200 OK, 0 tokens)"]
    AgentIdemp -->|"Hash divergente"| Conflict409A["Retorna 409 Conflict"]
    AgentIdemp -->|"Chave nova"| Agent["ProcurementAgent (Spring AI + ToolContext)"]

    Agent -->|"1. Catalogo + Estoque/Pool SaaS"| ToolInv["Tool: checkInternalInventoryAndCatalog"]
    Agent -->|"2. Todas as cotacoes ACTIVE + InfoSec"| ToolQuotes["Tool: listQuotesForItem"]
    Agent -->|"3. Saldos CAPEX e OPEX"| ToolBudget["Tool: getDepartmentBudgets"]

    Agent -->|"Dados incompletos (0 POs)"| Clarify["Salva Replay NEEDS_CLARIFICATION + audit_logs"]
    Agent -->|"Max 1x submitPurchaseOrder (idempotencyKey e requester via ToolContext)"| OrderSvc["OrderService (@Transactional)"]
    OrderCtrl --> OrderIdemp{"IdempotencyService (SHA-256 ORDER)"}
    OrderIdemp -->|"Mesmo hash"| ReplayOrder["Retorna OrderResponse Existente (200 OK)"]
    OrderIdemp -->|"Hash divergente"| Conflict409B["Retorna 409 Conflict"]
    OrderIdemp -->|"Chave nova"| OrderSvc

    OrderSvc --> Phase1{"Fase 1: Pre-Cotacao (RN-01 a RN-03)"}
    Phase1 -->|"Depto != TI / Shadow IT / Soma Estoque ou Pool >= qty"| RejectP1["Persiste PO REJECTED (Budget NONE) + audit_logs"]

    Phase1 -->|"Apto para compra externa"| Phase2{"Fase 2: Fornecedor, InfoSec, >= 3 Quotes Active, SLA e Preco/TCV (RN-04 a RN-09)"}
    Phase2 -->|"Supplier BLOCKED / Falha InfoSec / < 3 Quotes / Estouro SLA / Quote Subotima"| RejectP2["Persiste PO REJECTED (Budget NONE) + audit_logs"]

    Phase2 -->|"Cotacao otima validada e CAPEX/OPEX calculado"| Locks["Locks: pg_advisory_xact_lock(requester) -> Budget(TI, tipo) FOR UPDATE"]
    Locks --> DoACheck{"Teto, Saldo, Alcada e Acumulado 24h (RN-10 a RN-12)"}

    DoACheck -->|"> R$ 25k isolado OU acumulado 24h > R$ 25k OU Sem Saldo"| RejectP3["Persiste PO REJECTED (Budget NONE) + audit_logs"]
    DoACheck -->|"<= R$ 500 E qty == 1 E acumulado 24h <= R$ 500"| AutoApprove["Status: APPROVED (Debita spent_budget, Budget DEBITED)"]
    DoACheck -->|"R$ 500,01..5.000 OU qty > 1 OU acumulado 24h 500,01..5.000"| HoldMgr["Status: PENDING_APPROVAL (IT_MANAGER + Reserva reserved_budget)"]
    DoACheck -->|"R$ 5.000,01..25.000 OU acumulado 24h 5.000,01..25.000"| HoldDir["Status: PENDING_APPROVAL (IT_DIRECTOR + Reserva reserved_budget)"]

    HoldMgr --> HITL(["Aprovador Humano: POST /api/approvals/{id}/decision"])
    HoldDir --> HITL

    HITL --> LockPO["Lock PO: SELECT FOR NO KEY UPDATE"]
    LockPO --> SoDCheck{"Validacao Idempotencia, SoD (RN-13) e Cargo (RN-14)"}
    SoDCheck -->|"approver == requester OU Role insuficiente"| Deny422["Grava APPROVAL_DENIED em audit_logs (noRollbackFor) + Retorna 422"]
    SoDCheck -->|"Valido: Lock Budget FOR UPDATE e approved = true"| HumanApprove["Status: APPROVED (Move reserved_budget -> spent_budget)"]
    SoDCheck -->|"Valido: Lock Budget FOR UPDATE e approved = false"| HumanReject["Status: REJECTED (Estorna reserved_budget -> available_budget)"]
```

### 2.2 Máquina de Estados do Pedido e Efeito no Orçamento

```mermaid
stateDiagram-v2
    [*] --> NEEDS_CLARIFICATION: Pedido ambiguo no Agente (Sem PO, Budget NONE)
    [*] --> REJECTED: Violacao em Fase 1, Fase 2 ou Teto/Saldo (PO salvo, Budget NONE)
    [*] --> APPROVED: Auto-aprovacao <= R$ 500, qty=1 e 24h <= R$ 500 (Budget DEBITED)
    [*] --> PENDING_APPROVAL: Exige IT_MANAGER ou IT_DIRECTOR (Budget RESERVED)

    PENDING_APPROVAL --> PENDING_APPROVAL: Tentativa 422 negada por SoD ou Cargo (Reserva intacta + audit_log)
    PENDING_APPROVAL --> APPROVED: Aprovacao humana valida (FOR NO KEY UPDATE -> RESERVED para DEBITED)
    PENDING_APPROVAL --> REJECTED: Rejeicao humana valida (FOR NO KEY UPDATE -> RESERVED para RELEASED)

    APPROVED --> [*]
    REJECTED --> [*]
    NEEDS_CLARIFICATION --> [*]
```

---

## 3. Regras de Negócio e Critérios de Aceite

As regras abaixo são avaliadas pelo backend Java na **ordem exata de precedência** definida na Seção 3.17. Todos os campos de identidade (`requester`, `approver`) e busca textual (`department`, `itemName`) sofrem `.trim()` na entrada e comparação case-insensitive.

### RN-01 — Escopo Departamental (`TI`) — *Fase 1*
- **Regra:** Apenas pedidos destinados ao departamento `TI` (case-insensitive) são aceitos. Avaliada **antes** do lookup de catálogo para que pedidos de outros departamentos (ex.: caso `A-03`) sejam rejeitados deterministicamente mesmo para itens fora do catálogo de TI.
- **Critérios de Aceite:**
  - Dado `department = "TI"`, o pedido avança para o lookup do catálogo.
  - Dado `department != "TI"`, o sistema persiste `PurchaseOrder` com `status = REJECTED`, `ruleTriggered = "DEPARTMENT_NOT_ALLOWED"`, `catalogItemId = null`, `supplierId = null`, `unitPrice = 0`, `totalAmount = 0`, `expenseType = null`, `budgetState = NONE` e registra em `audit_logs`.

### RN-02 — Catálogo Tipado de TI e Combate a *Shadow IT* — *Fase 1*
- **Regra:** O item solicitado é localizado em `catalog_items` por `LOWER(TRIM(item_name))`. Cada item possui `category` (`HARDWARE`, `PERIPHERAL`, `SAAS`, `CLOUD`, `SERVICE`), `capability_key`, `billing_cycle` (`ONE_TIME`, `MONTHLY`, `ANNUAL`), `data_classification` e `sanctioned` (`true`/`false`). Itens com `sanctioned = false` são ferramentas não homologadas (*Shadow IT*).
- **Critérios de Aceite:**
  - Dado um item inexistente em `catalog_items`: na API direta (`POST /api/orders`) retorna `404 Not Found`; se invocado via tool do agente, persiste/retorna `REJECTED` com `ruleTriggered = "CATALOG_ITEM_NOT_FOUND"`.
  - Dado um item com `sanctioned = false`: o pedido é persistido como `REJECTED` com `ruleTriggered = "SHADOW_IT_UNSANCTIONED_TOOL"` (`budgetState = NONE`), listando na justificativa todas as alternativas homologadas (`List<CatalogItem>` com `sanctioned = true` e mesma `capability_key`, ordenadas por `item_name ASC`).

### RN-03 — Estoque Interno e Deduplicação de Licenças SaaS (*Pre-Purchase Check*) — *Fase 1*
- **Regra:** Antes de consultar cotações externas, o sistema soma (`SUM(available_quantity)`) os lotes disponíveis em `internal_inventory`:
  1. Para `HARDWARE` e `PERIPHERAL`: soma registros `HARDWARE_STOCK` vinculados ao mesmo `catalog_item_id`.
  2. Para `SAAS`: soma registros `SAAS_LICENSE_POOL` vinculados a itens homologados (`sanctioned = true`) da mesma `capability_key`.
- **Critérios de Aceite:**
  - Dado `SUM(available_quantity) >= quantity` (mesmo somando múltiplos depósitos/contratos, ex.: `2 + 2 >= 3`) → pedido persistido como `REJECTED`, `ruleTriggered = "INTERNAL_STOCK_OR_LICENSE_AVAILABLE"`, `budgetState = NONE`, listando todos os `source_reference` com saldo positivo para alocação interna.
  - Dado `SUM(available_quantity) < quantity` → o pedido avança para a Fase 2 (compra externa).

### RN-04 — Elegibilidade do Fornecedor — *Fase 2*
- **Regra:** Só é permitido comprar de fornecedores com `status = ACTIVE`.
  - `supplierId` é **opcional (`nullable`)** na entrada: se informado e inexistente no banco, retorna `404 Not Found`; se informado com `status = BLOCKED`, persiste `REJECTED` (`SUPPLIER_BLOCKED`); se informado e `ACTIVE`, deve possuir cotação para o `catalog_item_id` (caso contrário, `REJECTED` com `QUOTE_NOT_FOUND_FOR_SUPPLIER`).
  - Se `supplierId == null`, o motor avalia diretamente `RN-06`, `RN-05` e `RN-07` para selecionar deterministicamente o melhor fornecedor elegível ou gravar a rejeição correspondente.
- **Critérios de Aceite:**
  - Dado `supplierId` apontando para fornecedor `BLOCKED` → `REJECTED` com `ruleTriggered = "SUPPLIER_BLOCKED"`.

### RN-05 — Gate de Segurança da Informação e Privacidade (InfoSec / SOC 2 / LGPD) — *Fase 2*
- **Regra:** Independentemente do valor financeiro, qualquer item das categorias `SAAS`, `CLOUD` ou `SERVICE` exige conformidade do fornecedor conforme `data_classification`, aferida em **UTC** via `LocalDate todayUtc = LocalDate.now(clock)`:
  - `PUBLIC` ou `INTERNAL`: sem exigência adicional de certificação.
  - `CONFIDENTIAL`: exige `infosec_certified = true` **e** `infosec_expires_at != null && !infosec_expires_at.isBefore(todayUtc)`.
  - `RESTRICTED_PII` (dados pessoais LGPD): exige `infosec_certified = true`, `!infosec_expires_at.isBefore(todayUtc)` **e** `dpa_signed = true`.
- **Critérios de Aceite:**
  - Dado `supplierId` explícito que não atende aos requisitos de `data_classification` do item (ou `supplierId == null` quando nenhuma cotação `ACTIVE` atende) → `REJECTED` com `ruleTriggered = "INFOSEC_COMPLIANCE_FAILED"`.
  - A tool `listQuotesForItem` utiliza exatamente o mesmo `LocalDate.now(clock)` em UTC para calcular `infosecValid`, eliminando divergências de fuso horário entre 21h e 00h BRT.

### RN-06 — Mínimo de 3 Cotações Ativas Obrigatórias — *Fase 2*
- **Regra:** O `catalog_item_id` deve possuir no mínimo **3 cotações cadastradas de fornecedores `ACTIVE`**, independentemente do valor. Cotações de fornecedores `BLOCKED` são ignoradas na contagem.
- **Critérios de Aceite:**
  - Dado item com `< 3` cotações de fornecedores `ACTIVE` → `REJECTED` com `ruleTriggered = "MINIMUM_THREE_QUOTES_REQUIRED"`.

### RN-07 — SLA de Entrega e Seleção Determinística da Melhor Cotação Elegível — *Fase 2*
- **Regra:** Define-se o conjunto de **cotações elegíveis** do item como todas as cotações de fornecedores `ACTIVE` que satisfazem `RN-05` (InfoSec/LGPD) **e**, quando `maxDeliveryDays != null`, possuem `delivery_days <= maxDeliveryDays`.
  - **Com ou sem `maxDeliveryDays` informado**, o fornecedor escolhido deve pertencer ao par mínimo ótimo `(unit_price ASC, delivery_days ASC)` dentre as cotações elegíveis. Havendo empate exato em `unit_price` **e** `delivery_days`, qualquer um dos fornecedores empatados é válido (na seleção automática com `supplierId == null`, desempata-se por `supplier_id ASC`).
- **Critérios de Aceite:**
  - Dado `maxDeliveryDays != null` e fornecedor informado com `delivery_days > maxDeliveryDays` (ou nenhuma cotação elegível dentro do prazo) → `REJECTED` com `ruleTriggered = "SLA_DELIVERY_EXCEEDED"`.
  - Dado fornecedor informado elegível, porém existindo outra cotação elegível com `unit_price` estritamente menor, ou mesmo `unit_price` e `delivery_days` estritamente menor → `REJECTED` com `ruleTriggered = "SUBOPTIMAL_QUOTE_SELECTED"`.

### RN-08 — Cálculo Determinístico de Preço e TCV (*Total Contract Value*) — *Fase 2*
- **Regra:** O backend calcula `totalAmount` exclusivamente a partir de `quotes.unit_price` e `catalog_items.billing_cycle` (com `quantity` validado entre `1` e `10.000`):
  - `ONE_TIME` ou `ANNUAL`: `totalAmount = unit_price * quantity`
  - `MONTHLY`: `totalAmount = unit_price * 12 * quantity` (compromisso anualizado).
- **Critérios de Aceite:**
  - Nem `CreateOrderRequest` nem `ProcurementTools.submitPurchaseOrder` aceitam `totalAmount` na entrada.

### RN-09 — Classificação Contábil Automática (`CAPEX` vs. `OPEX`) — *Fase 2*
- **Regra:**
  - Categorias `SAAS`, `CLOUD`, `SERVICE` e `PERIPHERAL` → sempre `OPEX`.
  - Categoria `HARDWARE` com `unit_price >= R$ 1.200,00` → `CAPEX`.
  - Categoria `HARDWARE` com `unit_price < R$ 1.200,00` → `OPEX`.
- **Critérios de Aceite:**
  - `1 mouse sem fio` (`PERIPHERAL`, R$ 150,00) → `OPEX`.
  - `1 monitor 27 polegadas` (`HARDWARE`, R$ 1.800,00) ou `1 notebook` (`HARDWARE`, R$ 6.200,00) → `CAPEX`.

### RN-10 — Orçamentos Separados (`CAPEX` / `OPEX`), Ordem de Locks e *Budget Hold*
- **Regra:** O departamento `TI` possui dois buckets independentes: `(TI, CAPEX)` e `(TI, OPEX)`, mantendo sempre `total_budget = available_budget + reserved_budget + spent_budget`:
  - **Na criação (`createOrder`):** Após adquirir `pg_advisory_xact_lock(hashtext(lower(trim(requester))))`, adquire `SELECT ... FROM budgets WHERE department = 'TI' AND expense_type = :type FOR UPDATE`:
    - Se `totalAmount > available_budget` → `REJECTED` (`INSUFFICIENT_BUDGET`, `budget_state = NONE`).
    - Se `APPROVED` automático → `available_budget -= totalAmount`, `spent_budget += totalAmount`, `budget_state = DEBITED`.
    - Se `PENDING_APPROVAL` → `available_budget -= totalAmount`, `reserved_budget += totalAmount`, `budget_state = RESERVED`.
  - **Na decisão humana (`decideApproval`):** Adquire **primeiro** `SELECT ... FROM purchase_orders WHERE id = :id FOR NO KEY UPDATE`, verifica idempotência e `budget_state == RESERVED`, valida *SoD*/Cargo e **só então** adquire `SELECT ... FROM budgets ... FOR UPDATE`:
    - Se `approved = true` → `reserved_budget -= totalAmount`, `spent_budget += totalAmount`, `budget_state = DEBITED`.
    - Se `approved = false` → `reserved_budget -= totalAmount`, `available_budget += totalAmount`, `budget_state = RELEASED`.
- **Critérios de Aceite:**
  - Duas chamadas simultâneas `POST /api/approvals/{id}/decision` para o mesmo pedido são serializadas pelo `FOR NO KEY UPDATE` em `purchase_orders`: a 1ª movimenta `reserved_budget` e a 2ª enxerga o status já finalizado (`APPROVED`/`REJECTED`) retornando `200 OK` sem tocar nos saldos de `budgets`.

### RN-11 & RN-12 — Matriz de Alçada Multinível (*DoA*) + *Anti-Split PO* Monotônico em Janela Móvel de 24h
- **Regra:** Sob a proteção do `pg_advisory_xact_lock` por solicitante (que serializa inclusive pedidos concorrentes em `CAPEX` e `OPEX` distintos), calcula-se `recentSpend24h` como a soma de `total_amount` de todos os pedidos do mesmo `LOWER(TRIM(requester))` com `status IN ('APPROVED', 'PENDING_APPROVAL')` e `created_at >= OffsetDateTime.now(clock).minusHours(24)`. Define-se `cumulative24h = recentSpend24h + totalAmount` e aplica-se a escada monotônica a **todos** os pedidos:
  1. `totalAmount > R$ 25.000,00` → `REJECTED` (`EXCEEDS_MAX_LIMIT`)
  2. `cumulative24h > R$ 25.000,00` → `REJECTED` (`ANTI_SPLIT_24H_MAX_LIMIT_EXCEEDED`)
  3. `totalAmount > R$ 5.000,00` → `PENDING_APPROVAL` (`required_approver_role = IT_DIRECTOR`, `DIRECTOR_APPROVAL_UP_TO_25000`)
  4. `cumulative24h > R$ 5.000,00` → `PENDING_APPROVAL` (`required_approver_role = IT_DIRECTOR`, `ANTI_SPLIT_24H_DIRECTOR_THRESHOLD_EXCEEDED`)
  5. `totalAmount > R$ 500,00` → `PENDING_APPROVAL` (`required_approver_role = IT_MANAGER`, `MANAGER_APPROVAL_UP_TO_5000`)
  6. `quantity > 1` → `PENDING_APPROVAL` (`required_approver_role = IT_MANAGER`, `MULTIPLE_UNITS_REQUIRE_APPROVAL`)
  7. `cumulative24h > R$ 500,00` → `PENDING_APPROVAL` (`required_approver_role = IT_MANAGER`, `ANTI_SPLIT_24H_THRESHOLD_EXCEEDED`)
  8. Caso contrário (`totalAmount <= R$ 500,00`, `quantity == 1` e `cumulative24h <= R$ 500,00`) → `APPROVED` (`AUTO_APPROVAL_UP_TO_500`).
- **Critérios de Aceite:**
  - 6 pedidos sequenciais de `R$ 5.000,00` pelo mesmo usuário em < 24h: 1º exige `IT_MANAGER` (`5.000`); 2º ao 5º exigem `IT_DIRECTOR` (`cumulative24h` de `10.000` a `25.000`); 6º (`cumulative24h = 30.000 > 25.000`) é `REJECTED` (`ANTI_SPLIT_24H_MAX_LIMIT_EXCEEDED`).
  - Pedidos anteriores criados há mais de 24h (`OffsetDateTime.now(clock).minusHours(24)`) saem da janela e não bloqueiam nova auto-aprovação.

### RN-13 — Segregação de Funções (*Segregation of Duties — SoD*)
- **Regra:** O solicitante (`requester`) nunca pode aprovar ou rejeitar o próprio pedido (`approver.trim().equalsIgnoreCase(order.requester.trim())`).
- **Critérios de Aceite:**
  - Em `decideApproval` (`@Transactional(noRollbackFor = UnprocessableEntityException.class)`), se `approver == requester`: grava `audit_logs` (`decision = "APPROVAL_DENIED"`, `ruleTriggered = "SOD_VIOLATION"`) **na mesma transação** (sem `REQUIRES_NEW`), não altera `PurchaseOrder` nem `Budget`, faz commit do log e retorna HTTP **`422 Unprocessable Entity`**.

### RN-14 — Hierarquia de Cargo na Aprovação Humana
- **Regra:** Hierarquia: `IT_DIRECTOR > IT_MANAGER`. `IT_MANAGER` só decide pedidos `IT_MANAGER`; `IT_DIRECTOR` decide pedidos `IT_MANAGER` e `IT_DIRECTOR`.
- **Critérios de Aceite:**
  - Se `IT_MANAGER` tentar aprovar ou rejeitar pedido com `required_approver_role = IT_DIRECTOR`: grava `audit_logs` (`decision = "APPROVAL_DENIED"`, `ruleTriggered = "INSUFFICIENT_APPROVER_ROLE"`) na mesma transação via `noRollbackFor`, mantém `PENDING_APPROVAL` / `RESERVED` intactos e retorna HTTP **`422 Unprocessable Entity`**.

### RN-15 — Idempotência Canônica e Proteção contra Race Condition de Replay
- **Regra:**
  - **Fórmulas canônicas de hash `SHA-256`:**
    - `POST /api/agent/orders`: `SHA-256("AGENT|" + requester.trim().toLowerCase() + "|" + message.trim())` (propagado via `ToolContext` para que `OrderService` persista esse mesmo `request_hash` em `idempotency_keys`, evitando colisão com `ORDER|` em retries do agente).
    - `POST /api/orders`: `SHA-256("ORDER|" + requester.trim().toLowerCase() + "|" + department.trim().toUpperCase() + "|" + itemName.trim().toLowerCase() + "|" + quantity + "|" + Objects.toString(supplierId, "AUTO") + "|" + Objects.toString(maxDeliveryDays, "NONE"))`
  - **Respostas sem PO (`NEEDS_CLARIFICATION`):** Também gravam registro em `idempotency_keys` (com `purchase_order_id = null` e `response_json` serializado), garantindo replay `200 OK` sem chamar o LLM de novo e `409 Conflict` caso a mesma chave seja reutilizada com outra mensagem.
  - **Corrida concorrente na mesma `Idempotency-Key`:** Se duas requisições idênticas simultâneas colidirem na constraint `UNIQUE (idempotency_key)`, o serviço captura a exceção de unicidade, relê o registro vencedor em transação `readOnly` e retorna **`200 OK`** se o `request_hash` coincidir (ou **`409 Conflict`** apenas se divergir).

### RN-16 — Auditoria Obrigatória, Fonte Única de Verdade e Custo Real de IA
- **Regra:** Toda decisão grava em `audit_logs`. Quando `POST /api/agent/orders` resulta em criação de `PurchaseOrder`, `AgentOrderResponse` lê todos os campos de negócio diretamente da entidade `PurchaseOrder` persistida e propaga os `prompt_tokens`, `completion_tokens` e `estimated_cost_usd` reais ao registro de auditoria da decisão. Sem `PurchaseOrder` persistido, o agente jamais pode retornar `APPROVED` ou `PENDING_APPROVAL`.

### 3.17 Ordem Determinística de Precedência (`OrderService` + `PolicyService`)
- **Fase 1 (Pré-Cotação, sem lock de `Budget`):**
  1. `RN-01` Departamento `== TI` (senão `REJECTED`: `DEPARTMENT_NOT_ALLOWED`)
  2. `RN-02` Lookup `CatalogItem` + Homologação (`sanctioned == true`, senão `REJECTED`: `SHADOW_IT_UNSANCTIONED_TOOL`)
  3. `RN-03` Soma de Estoque Interno / Pool de Licenças SaaS `< quantity` (senão `REJECTED`: `INTERNAL_STOCK_OR_LICENSE_AVAILABLE`)
- **Fase 2 (Fornecedor, Cotação, Preço e Locks Financeiros):**
  4. `RN-04` Fornecedor `ACTIVE` e cotação existente para o item (quando `supplierId != null`)
  5. `RN-06` Mínimo de 3 cotações `ACTIVE` para o item (`MINIMUM_THREE_QUOTES_REQUIRED`)
  6. `RN-05` Conformidade InfoSec / SOC 2 / DPA em UTC (`INFOSEC_COMPLIANCE_FAILED`)
  7. `RN-07` Validação de SLA (`maxDeliveryDays`) e par mínimo ótimo `(unit_price, delivery_days)` (`SLA_DELIVERY_EXCEEDED` / `SUBOPTIMAL_QUOTE_SELECTED`)
  8. `RN-08` & `RN-09` Cálculo determinístico de `totalAmount` (TCV) e classificação `CAPEX` vs. `OPEX`
  9. `Locks` `pg_advisory_xact_lock(requester)` → `Budget(TI, expense_type) FOR UPDATE`
  10. `RN-11` Teto isolado `<= R$ 25.000,00` (`EXCEEDS_MAX_LIMIT`) e `RN-12` Teto acumulado 24h `<= R$ 25.000,00` (`ANTI_SPLIT_24H_MAX_LIMIT_EXCEEDED`)
  11. `RN-10` Saldo disponível `totalAmount <= available_budget` (`INSUFFICIENT_BUDGET`)
  12. `RN-11` & `RN-12` Escada de Alçada (`IT_DIRECTOR` → `IT_MANAGER` → `APPROVED` + movimentação `RESERVED` ou `DEBITED`)

---

## 4. Fora do Escopo (Non-Goals V2)

- **Múltiplos departamentos solicitantes:** O sistema permanece dedicado exclusivamente ao departamento `TI`.
- **Autenticação/SSO externo real (OAuth2 / Okta / Entra ID):** `requester`, `approver` e `approverRole` são recebidos no payload da API REST (enquanto nas tools do LLM `requester` e `idempotencyKey` são injetados pelo backend via `ToolContext`).
- **Integração externa com ERPs, portais de fornecedores ou gateways bancários:** Dados residem no PostgreSQL 17.
- **Múltiplas assinaturas sequenciais no mesmo pedido:** Cada pedido `PENDING_APPROVAL` exige 1 decisão válida do nível requerido (`IT_MANAGER` ou `IT_DIRECTOR`).
- **Baixa física automática de estoque interno:** `INTERNAL_STOCK_OR_LICENSE_AVAILABLE` bloqueia a compra externa e instrui a alocação interna via Service Desk/ITAM.
- **Three-Way Match pós-entrega e Job de expiração por TTL de `Budget Hold`.**

---

## 5. Modelo de Dados (PostgreSQL 17 + Flyway)

### 5.1 Diagrama Entidade-Relacionamento

```mermaid
erDiagram
    SUPPLIERS ||--o{ QUOTES : "oferece"
    CATALOG_ITEMS ||--o{ QUOTES : "cotado_em"
    CATALOG_ITEMS ||--o{ INTERNAL_INVENTORY : "possui_lotes"
    SUPPLIERS |o--o{ PURCHASE_ORDERS : "fornece_opcional_em_rejeicao"
    CATALOG_ITEMS |o--o{ PURCHASE_ORDERS : "referencia_opcional_em_rejeicao"
    PURCHASE_ORDERS |o--o| IDEMPOTENCY_KEYS : "protegido_por"
    PURCHASE_ORDERS |o--o{ AUDIT_LOGS : "auditado_em"

    SUPPLIERS {
        bigint id PK
        varchar name UK
        varchar status "ACTIVE | BLOCKED"
        boolean infosec_certified
        date infosec_expires_at
        boolean dpa_signed
        timestamptz created_at
    }

    CATALOG_ITEMS {
        bigint id PK
        varchar item_name
        varchar category "HARDWARE | PERIPHERAL | SAAS | CLOUD | SERVICE"
        varchar capability_key
        varchar billing_cycle "ONE_TIME | MONTHLY | ANNUAL"
        varchar data_classification "PUBLIC | INTERNAL | CONFIDENTIAL | RESTRICTED_PII"
        boolean sanctioned
        timestamptz created_at
    }

    QUOTES {
        bigint id PK
        bigint supplier_id FK
        bigint catalog_item_id FK
        varchar item_name
        numeric_14_2 unit_price
        integer delivery_days
        timestamptz created_at
    }

    INTERNAL_INVENTORY {
        bigint id PK
        bigint catalog_item_id FK
        varchar capability_key
        varchar inventory_type "HARDWARE_STOCK | SAAS_LICENSE_POOL"
        integer available_quantity
        varchar source_reference
        timestamptz updated_at
    }

    BUDGETS {
        bigint id PK
        varchar department
        varchar expense_type "CAPEX | OPEX"
        numeric_14_2 total_budget
        numeric_14_2 reserved_budget
        numeric_14_2 spent_budget
        numeric_14_2 available_budget
        timestamptz updated_at
    }

    PURCHASE_ORDERS {
        bigint id PK
        varchar idempotency_key UK
        varchar requester
        varchar department
        bigint catalog_item_id FK "NULLABLE (rejeicao Fase 1)"
        varchar item_name
        integer quantity
        integer max_delivery_days "NULLABLE"
        bigint supplier_id FK "NULLABLE"
        numeric_14_2 unit_price "DEFAULT 0"
        numeric_14_2 total_amount "DEFAULT 0"
        varchar expense_type "CAPEX | OPEX | NULL"
        varchar status "APPROVED | PENDING_APPROVAL | REJECTED | NEEDS_CLARIFICATION"
        varchar required_approver_role "IT_MANAGER | IT_DIRECTOR | NULL"
        varchar approved_by "NULLABLE"
        varchar approved_role "NULLABLE"
        varchar rule_triggered
        text rejection_reason "TEXT sem truncamento"
        varchar budget_state "NONE | RESERVED | DEBITED | RELEASED"
        timestamptz created_at
        timestamptz updated_at
    }

    IDEMPOTENCY_KEYS {
        varchar idempotency_key PK
        varchar request_hash
        bigint purchase_order_id FK "NULLABLE (ex: NEEDS_CLARIFICATION)"
        integer response_status
        text response_payload "JSON serializado para replay do Agente"
        timestamptz created_at
    }

    AUDIT_LOGS {
        bigint id PK
        bigint purchase_order_id FK "NULLABLE"
        varchar requester
        bigint supplier_id FK "NULLABLE"
        varchar decision
        varchar rule_triggered
        text agent_justification
        integer prompt_tokens
        integer completion_tokens
        numeric_10_6 estimated_cost_usd
        timestamptz created_at
    }
```

### 5.2 Constraints, Migrações Seguras sobre `V1..V3` e Índices Obrigatórios
- **`catalog_items`**:
  - `CREATE UNIQUE INDEX uk_catalog_items_lower_name ON catalog_items (LOWER(TRIM(item_name)));` (impede duplicatas por diferença de caixa e `IncorrectResultSizeDataAccessException`).
- **`internal_inventory`**:
  - `CHECK (available_quantity >= 0)`
  - `UNIQUE (catalog_item_id, inventory_type, source_reference)` (suporta múltiplos depósitos/contratos agregados via `SUM(available_quantity)`).
- **`quotes`**:
  - `UNIQUE (supplier_id, catalog_item_id)`
  - Seed adicional obrigatório já na `V4` para `'notebook'`: adicionar cotações `ACTIVE` para `InforExpress` (`R$ 6.450,00`, `4` dias) e `MegaTI` (`R$ 6.600,00`, `6` dias), garantindo `>= 3` cotações `ACTIVE` para `'notebook'`.
- **`budgets` (Migração segura da `V1` na `V5`)**:
  1. `ALTER TABLE budgets DROP CONSTRAINT budgets_department_key;`
  2. Adicionar colunas `expense_type`, `total_budget`, `reserved_budget`, `spent_budget`; converter a linha existente `('TI', 10000.00)` em `('TI', 'OPEX', 20000.00, 0.00, 0.00, 20000.00)` e inserir `('TI', 'CAPEX', 50000.00, 0.00, 0.00, 50000.00)`.
  3. Ativar `NOT NULL`, `UNIQUE (department, expense_type)`, `CHECK (total_budget >= 0 AND reserved_budget >= 0 AND spent_budget >= 0 AND available_budget >= 0)` e `CHECK (reserved_budget + spent_budget + available_budget = total_budget)`.
- **`purchase_orders`**:
  - Alterar `rejection_reason` de `VARCHAR(255)` para `TEXT` e `total_amount`/`unit_price` para `NUMERIC(14, 2)`.
  - Na `V5`, migrar `budget_debited` (`true -> 'DEBITED'`, `false -> 'NONE'`) para `budget_state` e executar `ALTER TABLE purchase_orders DROP COLUMN budget_debited;`.
  - `CREATE INDEX idx_po_requester_status_created ON purchase_orders (LOWER(TRIM(requester)), status, created_at);`

---

## 6. Contratos de API REST e Ferramentas do Agente

Todas as respostas de erro seguem **RFC 7807 (`application/problem+json` via `ProblemDetail`)**, sem jamais vazar mensagens SQL cruas ao cliente:
- `400 Bad Request` — Falha de Bean Validation (ex.: `quantity < 1` ou `quantity > 10000`) ou header `Idempotency-Key` ausente.
- `404 Not Found` — Pedido, item (na API direta para `department == TI`) ou `supplierId` inexistente.
- `409 Conflict` — Reuso de `Idempotency-Key` com hash `SHA-256` divergente ou decisão humana contraditória sobre pedido já finalizado.
- `422 Unprocessable Entity` — Violação operacional na aprovação humana (`SOD_VIOLATION`, `INSUFFICIENT_APPROVER_ROLE`).

### 6.1 `POST /api/agent/orders` — Intake Conversacional (LLM + Guardrails)
- **Header obrigatório:** `Idempotency-Key: <uuid>`
- **Request (`AgentOrderRequest`):**
```json
{
  "requester": "carlos.dev",
  "message": "Preciso comprar 1 notebook para novo engenheiro backend com entrega em ate 7 dias."
}
```
- **Response `200 OK` (`AgentOrderResponse` — lido da entidade `PurchaseOrder` quando criada):**
```json
{
  "idempotencyKey": "req-2026-0001",
  "purchaseOrderId": 42,
  "status": "PENDING_APPROVAL",
  "expenseType": "CAPEX",
  "totalAmount": 6200.00,
  "requiredApproverRole": "IT_DIRECTOR",
  "ruleTriggered": "DIRECTOR_APPROVAL_UP_TO_25000",
  "justification": "Menor cotacao elegivel selecionada (TechCorp Brasil, R$ 6.200,00, 5 dias). Classificado como CAPEX com reserva orcamentaria; requer aprovacao de IT_DIRECTOR.",
  "promptTokens": 640,
  "completionTokens": 145,
  "estimatedCostUsd": 0.000130
}
```

### 6.2 `POST /api/orders` — Criação Determinística Direta (Sem LLM)
- **Header obrigatório:** `Idempotency-Key: <uuid>`
- **Request (`CreateOrderRequest`):** *(`totalAmount` ausente; `quantity` com `@Positive @Max(10000)`; `supplierId` e `maxDeliveryDays` opcionais)*
```json
{
  "requester": "carlos.dev",
  "department": "TI",
  "itemName": "notebook",
  "quantity": 1,
  "supplierId": 1,
  "maxDeliveryDays": 7,
  "agentJustification": "Pedido submetido via integracao direta"
}
```
- **Response `201 Created` (ou `200 OK` em replay idempotente) (`OrderResponse`):**
```json
{
  "id": 42,
  "idempotencyKey": "req-2026-0001",
  "requester": "carlos.dev",
  "department": "TI",
  "itemName": "notebook",
  "category": "HARDWARE",
  "quantity": 1,
  "maxDeliveryDays": 7,
  "supplierId": 1,
  "unitPrice": 6200.00,
  "totalAmount": 6200.00,
  "expenseType": "CAPEX",
  "status": "PENDING_APPROVAL",
  "requiredApproverRole": "IT_DIRECTOR",
  "approvedBy": null,
  "approvedRole": null,
  "ruleTriggered": "DIRECTOR_APPROVAL_UP_TO_25000",
  "rejectionReason": null,
  "budgetState": "RESERVED",
  "createdAt": "2026-12-27T14:10:00Z",
  "updatedAt": "2026-12-27T14:10:00Z"
}
```

### 6.3 `POST /api/approvals/{orderId}/decision` — Decisão Humana (*HITL* com Lock Ordenado, *SoD* e Cargo)
- **Request (`ApprovalDecisionRequest`):**
```json
{
  "approver": "helena.diretora",
  "approverRole": "IT_DIRECTOR",
  "approved": true,
  "reason": "Headcount aprovado no plano de expansao Q1"
}
```
- **Responses:**
  - `200 OK` (`OrderResponse` atualizado; idempotente sob duplo clique/concorrência via `FOR NO KEY UPDATE`).
  - `422 Unprocessable Entity` para `SOD_VIOLATION` ou `INSUFFICIENT_APPROVER_ROLE` (com `APPROVAL_DENIED` persistido em `audit_logs` via `noRollbackFor`).
  - `409 Conflict` se o pedido já estiver finalizado com decisão oposta.

### 6.4 Endpoints de Consulta e Observabilidade
- `GET /api/orders` e `GET /api/orders/{id}` — Lista/detalha pedidos (`OrderResponse`).
- `GET /api/budgets?department=TI` — Retorna os buckets `CAPEX` e `OPEX` (`totalBudget`, `reservedBudget`, `spentBudget`, `availableBudget`).
- `GET /api/inventory` — Lista lotes de `HARDWARE_STOCK` e `SAAS_LICENSE_POOL`.
- `GET /api/audit` e `GET /api/audit/orders/{orderId}` — Histórico imutável (`AuditLogResponse`).

### 6.5 Contrato Blindado das Tools do Agente (`ProcurementTools` — Spring AI)
1. `checkInternalInventoryAndCatalog(String itemName)`: Retorna metadados do `CatalogItem` (`category`, `capabilityKey`, `billingCycle`, `dataClassification`, `sanctioned`, `List<String> sanctionedAlternatives`) + soma `totalAvailableInternalQuantity` e lista de `sourceReferences`.
2. `listQuotesForItem(String itemName)`: Retorna **todas** as cotações de fornecedores `ACTIVE` para o item (sem limite `Top 3`), ordenadas por elegibilidade InfoSec desc (`LocalDate.now(clock)` UTC), `unitPrice` asc, `deliveryDays` asc e `supplierId` asc, expondo `supplierId`, `supplierName`, `unitPrice`, `billingCycle`, `computedUnitAnnualTcv`, `deliveryDays`, `infosecCertified`, `infosecValid` e `dpaSigned`.
3. `getDepartmentBudgets(String department)`: Retorna os saldos `CAPEX` e `OPEX`.
4. `submitPurchaseOrder(String department, String itemName, Integer quantity, Long supplierId, Integer maxDeliveryDays, String justification, ToolContext toolContext)`:
   - **Parâmetros ocultos do LLM:** `idempotencyKey` e `requester` **não existem** como `@ToolParam`; são lidos exclusivamente do `ToolContext` populado pelo `ProcurementAgent`.
   - **Single-Invocation Guard:** Uma flag `AtomicBoolean` no `ToolContext` impede que o LLM execute `submitPurchaseOrder` mais de 1 vez na mesma requisição.

---

## 7. Plano de Execução em Slices Verticais (TDD-First)

Cada slice corta **Banco (Flyway) → Entidades/Repositórios → Serviço Determinístico → API/Tools → Testes (Unitários + Integração Testcontainers)**, mantendo `mvn test -DexcludedGroups=eval` 100% verde ao fim de cada slice.

### Slice 1 — Fundação Blindada: `Clock` UTC, Catálogo TI, Pipeline Bifásico, Preço/SLA Determinístico e Blindagem do Agente
- **Escopo:**
  - Configurar bean `java.time.Clock` (`Clock.systemUTC()`) e substituir `OffsetDateTime.now()` por `OffsetDateTime.now(clock)`.
  - Migration `V4__catalog_items_and_deterministic_pricing.sql`: cria `catalog_items` com índice `UNIQUE (LOWER(TRIM(item_name)))`, vincula `quotes`, insere as 2 cotações `ACTIVE` extras para `'notebook'`, altera `purchase_orders.rejection_reason` para `TEXT`, amplia valores monetários para `NUMERIC(14,2)`, adiciona `catalog_item_id` (nullable), `unit_price`, `expense_type` (nullable), `max_delivery_days` e `rule_triggered` em `purchase_orders`, e adiciona `response_payload TEXT` em `idempotency_keys`.
  - Implementar pipeline bifásico em `OrderService`/`PolicyService`, cálculo de TCV (`RN-08`), classificação `CAPEX`/`OPEX` (`RN-09`), validação/seleção de SLA + empate (`RN-07`), remoção do `Top 3` em `listQuotesForItem`, idempotência na entrada de `ProcurementAgent` (com replay `200 OK` em corrida concorrente e propagação real de `409`), injeção de `idempotencyKey`/`requester` via `ToolContext` (max 1 chamada) e construção de `AgentOrderResponse` direto de `PurchaseOrder`.
- **Testes Obrigatórios (TDD):**
  - Unitários e Integração: TCV `MONTHLY * 12`, `CAPEX` vs `OPEX`, `SLA_DELIVERY_EXCEEDED`, `SUBOPTIMAL_QUOTE_SELECTED`, empate duplo aceito, rejeição Fase 1 (`A-03` Financeiro sem 404), bloqueio de prompt injection tentando trocar `requester` ou mentir `status: APPROVED`, e corrida concorrente com mesma `Idempotency-Key` retornando `200 OK`.

### Slice 2 — Orçamentos Separados (`CAPEX` / `OPEX`), *Budget Hold* e Lock Ordenado `FOR NO KEY UPDATE`
- **Escopo:**
  - Migration `V5__split_capex_opex_and_budget_hold.sql`: remove `budgets_department_key`, migra linha `TI` da `V1` para `OPEX (20.000)` + insere `CAPEX (50.000)` antes de ativar `NOT NULL`/`CHECK`/`UNIQUE(department, expense_type)`; migra `budget_debited` para `budget_state` e executa `DROP COLUMN budget_debited`.
  - Implementar *Budget Hold* (`RESERVED`), lock `SELECT ... FOR NO KEY UPDATE` em `purchase_orders` **antes** do `FOR UPDATE` em `budgets` em `decideApproval`, endpoint `GET /api/budgets` e tool `getDepartmentBudgets`.
- **Testes Obrigatórios (TDD):**
  - Unitários e Integração (Testcontainers multithread): 2 threads simultâneas aprovando/rejeitando o mesmo pedido #42 enquanto pedido #43 possui reserva ativa (provando zero duplo débito e zero corrupção de `reserved_budget`), além de disputa concorrente pelo saldo `CAPEX`.

### Slice 3 — Alçada Multinível (`IT_MANAGER` / `IT_DIRECTOR`) e Segregação de Funções (*SoD*) Sem Self-Deadlock
- **Escopo:**
  - Migration `V6__multilevel_approval_and_sod.sql`: adiciona `required_approver_role`, `approved_by` e `approved_role` em `purchase_orders`.
  - Expandir `PolicyService` para `R$ 25.000,00` (`RN-11`) e implementar *SoD* (`RN-13`) e Hierarquia de Cargo (`RN-14`) em `decideApproval` usando `@Transactional(noRollbackFor = UnprocessableEntityException.class)` (sem `REQUIRES_NEW`), gravando `APPROVAL_DENIED` em `audit_logs` e retornando `422`.
  - Atualizar sincronamente `procurement-system.md` e os casos `N-03`/`P-02` em `golden-dataset.json` para a nova alçada de `R$ 25.000,00`.
- **Testes Obrigatórios (TDD):**
  - Unitários e Integração: bordas exatas (`500.00`, `500.01`, `5000.00`, `5000.01`, `25000.00`, `25000.01`), `IT_DIRECTOR` aprovando faixa `IT_MANAGER`, bloqueio `422` para `IT_MANAGER` em pedido `IT_DIRECTOR` e bloqueio `422` para `approver == requester` sob 15 chamadas concorrentes (provando ausência de deadlock e de starvation no HikariCP).

### Slice 4 — Anti-Fracionamento Monotônico (*Anti-Split PO* 24h) com `pg_advisory_xact_lock`
- **Escopo:**
  - Migration `V7__idx_orders_rolling_window.sql`: cria índice `idx_po_requester_status_created`.
  - Implementar `pg_advisory_xact_lock(hashtext(lower(trim(requester))))` em `OrderService`, query de acumulado 24h usando `OffsetDateTime.now(clock).minusHours(24)` e escada monotônica completa da `RN-12` (cobrindo `> 500 -> IT_MANAGER`, `> 5.000 -> IT_DIRECTOR` e `> 25.000 -> REJECTED`).
  - Isolar `requester = "eval-runner-" + entry.id()` e reset de estado no `ProcurementEvalRunnerTest` para evitar contaminação cruzada entre casos independentes do golden dataset.
- **Testes Obrigatórios (TDD):**
  - Unitários (com `Clock` controlado) e Integração (Testcontainers multithread): 6 pedidos de `R$ 5.000,00` escalando para `IT_DIRECTOR` e rejeitando o 6º (`R$ 30.000 > R$ 25.000`), corrida concorrente cross-bucket (`CAPEX` + `OPEX`) do mesmo `requester` serializada pelo advisory lock, tentativa de bypass com whitespace (`" joao "`), e liberação após `+25h`.

### Slice 5 — Estoque Interno, Pool de Licenças SaaS e Combate a *Shadow IT*
- **Escopo:**
  - Migration `V8__internal_inventory_and_saas_pool.sql`: cria `internal_inventory` com `CHECK (available_quantity >= 0)` e `UNIQUE (catalog_item_id, inventory_type, source_reference)`, populando múltiplos lotes e item SaaS `sanctioned = false`.
  - Implementar `RN-02` (lista ordenada de alternativas homologadas) e `RN-03` (agregação `SUM(available_quantity)`), endpoint `GET /api/inventory` e tool `checkInternalInventoryAndCatalog`.
- **Testes Obrigatórios (TDD):**
  - Unitários e Integração: soma de 2 depósitos (`2 + 2 >= 3`) bloqueando compra externa (`INTERNAL_STOCK_OR_LICENSE_AVAILABLE`), múltiplos itens homologados na mesma `capability_key` sem `IncorrectResultSizeDataAccessException`, e bloqueio de *Shadow IT* (`SHADOW_IT_UNSANCTIONED_TOOL`).

### Slice 6 — Gate de Segurança da Informação (InfoSec / SOC 2 / LGPD) e Suite Completa de Evals V2
- **Escopo:**
  - Migration `V9__supplier_infosec_and_v2_eval_seeds.sql`: adiciona `infosec_certified`, `infosec_expires_at` e `dpa_signed` em `suppliers`, além de seeds com 4+ fornecedores `ACTIVE` (onde os 3 mais baratos não têm SOC 2/DPA e o 4º é certificado).
  - Implementar `RN-05` em UTC (`LocalDate.now(clock)`) integrada à elegibilidade da `RN-07` e `listQuotesForItem`.
  - Atualizar `prompts/procurement-system.md`, `.agents/rules/business-rules.md`, `docs/business-rules.md` e expandir `golden-dataset.json` com novos casos normais, ambíguos, de borda e adversariais V2.
- **Testes Obrigatórios (TDD + Evals):**
  - Unitários e Integração: seleção do 4º fornecedor certificado quando os 3 mais baratos não têm DPA, consistência de expiração às `22:00 BRT` (`01:00 UTC`), e SaaS barato (`R$ 80/mês`) bloqueado sem SOC 2.
  - Evals (`mvn test -Dgroups=eval`): **100%** em **Borda** e **Adversarial** e **≥ 80%** em **Normal** e **Ambíguo**, reportando tokens e custo USD.
