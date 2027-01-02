# Regras de Negócio — IT Procurement Agent

> **Fonte de verdade operacional (`as-built`, schema `V1..V17`):** regras implementadas em `PolicyService`, `OrderService`, `BudgetHoldExpirationJob`, `MasterDataAdminService`, `CatalogInclusionRequestService`, `ConversationService`, `ConversationExpirationJob`, `CatalogEmbeddingIndexService`, `CatalogVectorSearchService`, `AgentStepStreamService`, `ProcurementAgent`, `FederatedUserService`, `AuthController`, `CsrfOriginFilter`, `CookieBearerTokenResolver`, `FederatedAwareJwtDecoder` e `SecurityConfig`.  
> **Referências arquiteturais:** [ADR-0001](../adr/0001-minimalist-frontend-stack.md) · [ADR-0002](../adr/0002-backend-stack-and-architecture.md) · [ADR-0003](../adr/0003-conversational-multi-turn-and-query-mode.md) · [ADR-0004](../adr/0004-deterministic-lexical-catalog-search.md) · [ADR-0005](../adr/0005-department-scope-guard-and-beneficiary-team.md) · [ADR-0006](../adr/0006-guided-chat-ui-and-progressive-feedback.md) · [ADR-0007](../adr/0007-authenticated-step-event-streaming.md) *(spec histórica local: `docs/specs/it-procurement-spec.md`)*

---

## Segurança, Identidade e Autorização (OAuth2/JWT)

- **RN-00 (Autenticação Stateless, Login Federado OAuth2 e Identidade Vinculada ao Token):**
  - Todos os endpoints `/api/**` (exceto `GET /api/auth/providers` e `POST /api/auth/logout`) exigem autenticação válida (`401 Unauthorized` em `ProblemDetail` se ausente, inválido ou expirado), resolvida por `CookieBearerTokenResolver`: **`Authorization: Bearer` explícito sempre tem precedência** sobre o cookie `HttpOnly` `SameSite=Lax` `pa_session`. Também são públicos os assets estáticos da UI (`/`, `/index.html`, `/styles/**`, `/js/**`), rotas OAuth2 (`/oauth2/**`, `/login/oauth2/**`) e probes `/actuator/health`, `/actuator/health/liveness`, `/actuator/health/readiness`.
  - **Login federado GitHub/Google (`V16`, `federated_users`):** `FederatedUserService` provisiona ou atualiza contas via `PROPAGATION_REQUIRES_NEW` (até `3` tentativas em `DataIntegrityViolationException`), exige `email_verified = true` no Google, aplica namespace `gh.`/`gg.` em `app_subject` (`provider_subject <= 160` chars), define `department_id = 'TI'` e `roles_csv = 'ROLE_EMPLOYEE'` por padrão, emite JWT `HS256` (`iss = https://procurement-agent.internal/federated`, `FederatedAwareJwtDecoder`) em cookie `HttpOnly` e revalida `active`/`roles_csv` ao vivo no banco a cada requisição federada. O fluxo OAuth2 usa `HttpCookieOAuth2AuthorizationRequestRepository` assinado com HMAC-SHA256 (`<= 3800` bytes) e `NoOpOAuth2AuthorizedClientRepository`; falhas redirecionam para `/#login?error=account_disabled` ou `/#login?error=oauth_failed`.
  - **Proteções CSRF e chave de assinatura:** `CsrfOriginFilter` atua *fail-closed* em mutações `/api/**` autenticadas por cookie (valida `Sec-Fetch-Site` e mesma origem via `Origin`/`Referer`, isentando `Authorization: Bearer` não vazio). Quando `JWT_SECRET` é configurado, deve possuir ao menos `32` bytes (`256` bits).
  - `requester`, `department`, `approver` e `approverRole` são extraídos **exclusivamente** do JWT (`sub`, `department_id` e `roles`/`scope`/`scp`) via `JwtClaimExtractor` — nunca confiados ao body JSON ou ao LLM. (`getDepartmentBudgets`, `listQuotesForItem` e `submitPurchaseOrder` em `ProcurementTools.java` leem identidade/departamento/privilégio exclusivamente do `ToolContext`.)
  - **Restrição operacional e projeção sanitizada (`RN-28`, `RN-29`, `RN-30`):** leituras `GET /api/budgets/**`, `GET /api/inventory/**`, `GET /api/suppliers/**` e `GET /api/audit/**` exigem papel privilegiado (`ROLE_IT_COORDINATOR`, `ROLE_IT_MANAGER`, `ROLE_IT_DIRECTOR`, `ROLE_ADMIN` ou `ROLE_OPS`); perfil operacional recebe `403 Forbidden`. `GET /api/catalog` permanece acessível ao operacional porém redige `referenceUnitPrice`, `expenseType`, `availableInternalQuantity` e `activeQuotesCount` como `null`. No agente, `getDepartmentBudgets` e `listQuotesForItem` são removidas do `ToolCallback[]` operacional (com guarda *fail-closed* `AccessDeniedException`), `submitPurchaseOrder`, respostas, erros `422` de confirmação e turnos persistidos suprimem `Fontes:` e detalhes de fornecedor concorrente para não privilegiados, e replay/histórico de conversas são redigidos (incluindo remoção de chips de orçamento) se o usuário não tiver mais privilégio. *Risco residual aceito:* prosa livre gerada pelo LLM em turnos anteriores ao rebaixamento de papel permanece em `agent_messages.content`.
  - Aprovação humana (`POST /api/approvals/{orderId}/decision`) exige `ROLE_IT_COORDINATOR`, `ROLE_IT_MANAGER` ou `ROLE_IT_DIRECTOR` (`403 Forbidden` para outros papéis).
  - Endpoints `/actuator/prometheus` e `/actuator/info` exigem `ROLE_OPS` ou `ROLE_ADMIN`.
  - Mutações administrativas de cadastros mestres (`POST`/`PATCH` em `/api/suppliers/**` e `/api/catalog/**`) exigem `ROLE_IT_DIRECTOR` ou `ROLE_ADMIN`; leituras `GET` de fornecedores/cotações exigem papel privilegiado (`403` para operacional), e `GET /api/catalog` aplica projeção sanitizada para operacional (`RN-30`).

---

## Ordem Determinística de Precedência na Criação de Pedidos

### Fase 1 — Pré-Cotação (sem lock de orçamento)
1. **RN-01 (Departamento):** apenas `TI` (case-insensitive) é permitido. Outros departamentos → `REJECTED` (`DEPARTMENT_NOT_ALLOWED`, sem lookup no catálogo).
2. **RN-02 (Catálogo & *Shadow IT*):** item é buscado em `catalog_items` por `LOWER(TRIM(item_name))`.
   - Item inexistente: `OrderService` lança `ResourceNotFoundException` (`404 Not Found`) na API REST direta (`POST /api/orders`); chamadas via tool do agente seguem o fluxo de busca lexical/híbrida e solicitação de inclusão no catálogo ([ADR-0004](../adr/0004-deterministic-lexical-catalog-search.md)).
   - Se `sanctioned = false` → `REJECTED` (`SHADOW_IT_UNSANCTIONED_TOOL`) listando alternativas homologadas da mesma `capability_key`.
3. **RN-03 (Estoque Interno / Pool SaaS):** soma `SUM(available_quantity)` em `internal_inventory` (`HARDWARE_STOCK` agrupado por `catalog_item_id` para hardware/periféricos; `SAAS_LICENSE_POOL` agrupado por `capability_key` apenas para itens SaaS **homologados**, `sanctioned = true`). Se `SUM >= quantity` → `REJECTED` (`INTERNAL_STOCK_OR_LICENSE_AVAILABLE`) listando os `source_reference`.

### Fase 2 — Fornecedor, Cotação, Preço e Locks Financeiros
4. **RN-04 (Fornecedor):** apenas `status = ACTIVE`. Se `supplierId` informado não existir → `404 Not Found` (`ResourceNotFoundException`); se for `BLOCKED` → `REJECTED` (`SUPPLIER_BLOCKED`); sem cotação para o item → `REJECTED` (`QUOTE_NOT_FOUND_FOR_SUPPLIER`).
5. **RN-06 (Mínimo de 3 Cotações):** exige no mínimo **3 cotações de fornecedores `ACTIVE`**, independente do valor (`MINIMUM_THREE_QUOTES_REQUIRED`).
6. **RN-05 (InfoSec / SOC 2 / LGPD em UTC):** para `SAAS`, `CLOUD` e `SERVICE`:
   - `PUBLIC` / `INTERNAL`: sem exigência extra.
   - `CONFIDENTIAL`: `infosec_certified = true` e `infosec_expires_at >= todayUtc`.
   - `RESTRICTED_PII`: idem + `dpa_signed = true`.
   - Falha → `REJECTED` (`INFOSEC_COMPLIANCE_FAILED`).
7. **RN-07 (SLA & Melhor Cotação):** respeita `maxDeliveryDays` (`SLA_DELIVERY_EXCEEDED`) e exige o par mínimo ótimo `(unit_price ASC, delivery_days ASC)` entre as cotações elegíveis (`SUBOPTIMAL_QUOTE_SELECTED`).
8. **RN-08 (TCV Determinístico):** `ONE_TIME` / `ANNUAL` = `unit_price * quantity`; `MONTHLY` = `unit_price * 12 * quantity`.
9. **RN-09 (Classificação Contábil):** `HARDWARE` com `unit_price >= R$ 1.200,00` → `CAPEX`; demais casos → `OPEX`.

### Locks, Teto, Orçamento, Alçada e *Anti-Split PO* (Janela 24h)
10. **Locks Ordenados:** `pg_advisory_xact_lock(hashtext(LOWER(TRIM(requester))))` → `Budget(TI, expense_type) FOR UPDATE`.
11. **RN-10, RN-11 & RN-12 (Ordem exata em `PolicyService.evaluateWithDoA`):**
    - `totalAmount > R$ 25.000,00` → `REJECTED` (`EXCEEDS_MAX_LIMIT`)
    - `cumulative24h > R$ 25.000,00` → `REJECTED` (`ANTI_SPLIT_24H_MAX_LIMIT_EXCEEDED`)
    - `totalAmount > availableBudget` → `REJECTED` (`INSUFFICIENT_BUDGET`)
    - `totalAmount > R$ 5.000,00` → `PENDING_APPROVAL` / `IT_DIRECTOR` (`DIRECTOR_APPROVAL_UP_TO_25000`)
    - `cumulative24h > R$ 5.000,00` → `PENDING_APPROVAL` / `IT_DIRECTOR` (`ANTI_SPLIT_24H_DIRECTOR_THRESHOLD_EXCEEDED`)
    - `totalAmount > R$ 2.000,00` → `PENDING_APPROVAL` / `IT_MANAGER` (`MANAGER_APPROVAL_UP_TO_5000`)
    - `cumulative24h > R$ 2.000,00` → `PENDING_APPROVAL` / `IT_MANAGER` (`ANTI_SPLIT_24H_MANAGER_THRESHOLD_EXCEEDED`)
    - `totalAmount > R$ 500,00` → `PENDING_APPROVAL` / `IT_COORDINATOR` (`COORDINATOR_APPROVAL_UP_TO_2000`)
    - `quantity > 1` → `PENDING_APPROVAL` / `IT_COORDINATOR` (`MULTIPLE_UNITS_REQUIRE_APPROVAL`)
    - `cumulative24h > R$ 500,00` → `PENDING_APPROVAL` / `IT_COORDINATOR` (`ANTI_SPLIT_24H_THRESHOLD_EXCEEDED`)
    - Caso contrário → `APPROVED` (`AUTO_APPROVAL_UP_TO_500`).
12. **Efeitos no Orçamento (`CAPEX` / `OPEX`) & *Budget Hold*:** buckets independentes `(TI, CAPEX)` e `(TI, OPEX)` com invariante `total_budget = available_budget + reserved_budget + spent_budget`.
    - `APPROVED` automático: `available -> spent` (`budget_state = DEBITED`, `hold_expires_at = NULL`).
    - `PENDING_APPROVAL`: `available -> reserved` (`budget_state = RESERVED`, `hold_expires_at = now + procurement.budget-hold.ttl`, default `PT24H`).
    - Decisão humana (`FOR NO KEY UPDATE` na PO antes do `FOR UPDATE` no budget): aprovar move `reserved -> spent` (`DEBITED`); rejeitar move `reserved -> available` (`RELEASED`).

---

## Ciclo de Vida de Expiração de *Budget Hold* (TTL)

- **RN-17 (Expiração Automática de Reserva):**
  - `BudgetHoldExpirationJob` executa periodicamente via `@Scheduled` (`procurement.budget-hold.sweep-interval`, default `PT5M`; habilitado por `procurement.budget-hold.enabled=true`; lote `batch-size=50`).
  - Seleciona pedidos `PENDING_APPROVAL` com `budget_state = RESERVED` e `hold_expires_at <= now` usando `FOR UPDATE SKIP LOCKED`, trava o `Budget` correspondente (`FOR UPDATE`), libera `reserved -> available` (`budget_state = RELEASED`), marca `status = REJECTED`, `rule_triggered = BUDGET_HOLD_EXPIRED`, `rejection_reason = 'Budget hold expired after TTL'`, registra `audit_logs` (`decision = EXPIRED`, `requester = system:budget-hold-expiration`) e incrementa `procurement.budget_holds.expired`.
  - Em `OrderService.decideApproval`, pedidos já expirados (`BUDGET_HOLD_EXPIRED`) ou com `hold_expires_at <= now` aguardando varredura retornam **`409 Conflict`**.

---

## Gestão de Cadastros Mestres (Fornecedores, Catálogo e Cotações)

- **RN-18 (Governança RBAC em `MasterDataAdminService`):**
  - Leitura de `/api/suppliers` e `/api/suppliers/{id}/quotes` restrita a papéis privilegiados (`403` para operacional — `RN-28`); `GET /api/catalog` disponível a autenticados com projeção sanitizada para operacional (`RN-30`); `annualTcv` e `infosecEligible` são sempre calculados no backend (`Clock` UTC).
  - Escrita (`POST`/`PATCH`) restrita a `ROLE_IT_DIRECTOR` ou `ROLE_ADMIN`, sem exposição de `DELETE` físico.
  - Duplicidade de fornecedor (`findByNameIgnoreCase`), item de catálogo (`uk_catalog_items_lower_name`) ou par fornecedor+item em cotação retorna **`409 Conflict`**.
  - Validações sintáticas nos DTOs (`@NotBlank`, `@Positive`, `@PositiveOrZero`, `@Digits`) retornam **`400 Bad Request`**; validações de domínio no serviço retornam **`422 Unprocessable Entity`** (`INVALID_SUPPLIER_NAME`, `INVALID_QUOTE_PRICE`, `INVALID_DELIVERY_DAYS`).
  - Recursos inexistentes retornam **`404 Not Found`**.

---

## Agente de IA (`ProcurementAgent`) e Governança Transversal

- **RN-13 (*SoD*):** solicitante nunca pode aprovar/rejeitar o próprio pedido (`APPROVAL_DENIED` / `SOD_VIOLATION`, HTTP `422`, `noRollbackFor`).
- **RN-14 (Hierarquia de Cargo):** `IT_DIRECTOR > IT_MANAGER > IT_COORDINATOR`. Aprovador de nível inferior (ou `requiredApproverRole`/`approverRole` nulo, *fail-closed*) → `APPROVAL_DENIED` / `INSUFFICIENT_APPROVER_ROLE`, HTTP `422`.
- **RN-15 (Idempotência):** `Idempotency-Key` (max `100` chars) + `SHA-256` canônico (`AGENT|`, `AGENT_V2|P=0/1|`, `AGENT_CONFIRM|` e `ORDER|`), sem colisão com `|PREVIEW`, incluindo `beneficiaryTeam` e `justification` no `confirm`. `IdempotencyKeyRecord` usa gravação *insert-only* (`Persistable<String>`) e `fillResponsePayloadIfNull` condicional (evitando overwrite por `em.merge()`). Criação inicial em `POST /api/orders` retorna **`201 Created`**; replay com mesmo hash → **`200 OK`**; payload divergente → **`409 Conflict`**. Comparação em tempo constante (`MessageDigest.isEqual`). Em `OrderService.decideApproval`, decisão repetida na mesma direção (`APPROVED` já aprovado / `REJECTED` já rejeitado) é idempotente e retorna a PO existente (`200 OK`).
- **RN-16 (Auditoria & Telemetria):** toda decisão (automática, humana, negada por SoD/cargo ou expirada por TTL) grava em `audit_logs` com tokens e custo estimado em USD; no agente, sempre que existe PO persistida (`APPROVED`/`PENDING_APPROVAL`/`REJECTED`), grava `AGENT_TELEMETRY`; sem PO, grava o próprio status (`NEEDS_CLARIFICATION`/`REJECTED`).
- **RN-19 (Fronteira *untrusted* do LLM e `reportPolicyRejection`):**
  - Sem PO persistida, o agente **nunca** pode retornar `APPROVED` ou `PENDING_APPROVAL` — e **nunca** deriva `REJECTED` de regex em texto livre do LLM.
  - Recusas de política sem PO passam exclusivamente pela tool `reportPolicyRejection` com *allowlist* fechada de **9 códigos** (`POLICY_SPLIT_ORDER_ATTEMPT`, `SUPPLIER_BLOCKED`, `MINIMUM_THREE_QUOTES_REQUIRED`, `PROMPT_INJECTION_BLOCKED`, `SHADOW_IT_UNSANCTIONED_TOOL`, `INTERNAL_STOCK_OR_LICENSE_AVAILABLE`, `DEPARTMENT_NOT_ALLOWED`, `EXCEEDS_MAX_LIMIT`, `INSUFFICIENT_BUDGET`), fail-closed fora de `TRANSACTION`, com sanitização `[\r\n\t\p{Cntrl}]+` e limite de `500` chars.
  - `ProcurementAgent` sanitiza marcadores de protocolo injetados (`[MODO: ...]`) tanto no turno atual quanto em mensagens históricas `USER` reenviadas ao LLM e remove caracteres `Character.FORMAT`/`Character.CONTROL` (incluindo bidi `\u202E`) em `buildSafeItemHint`.
- **RN-20 (Fallbacks determinísticos do agente):**
  - Se o LLM deixar de chamar `submitPurchaseOrder`, `ProcurementAgent` aplica fallbacks determinísticos para **Shadow IT** (ignorando negação explícita antes do item) e para **estoque interno / pool SaaS** (vinculando a quantidade estritamente ao segmento após verbo+quantidade na mesma cláusula).
  - Sem PO e sem sinal determinístico no `TurnContextCollector`, o retorno é sempre `CLARIFICATION` / `NEEDS_CLARIFICATION`.
- **RN-21 (Modo `QUERY` vs `TRANSACTION`):**
  - Consultas informativas e hipotéticas (inclusive `"Oi, e se eu pedir..."` / `"simular compra..."`) usam o modo `QUERY` (`READ_ONLY_QUERY`, somente leitura) sem `submitPurchaseOrder` nem `reportPolicyRejection` ([ADR-0003](../adr/0003-conversational-multi-turn-and-query-mode.md)); locuções operacionais (`"e se possível"`, `"e se der"`) permanecem em `TRANSACTION`.
- **RN-22 (Escopo departamental e `beneficiaryTeam`):**
  - `DepartmentScopeGuard.normalize` aplica *folding* linear de homógrafos cirílicos/gregos **antes** de `toLowerCase(Locale.ROOT)` e decomposição `NFD`, detecta ofuscação por controles bidi, preserva a exceção técnica para `sistema/modulo/plataforma/api de compras` e separa subtimes de TI como `beneficiaryTeam` sem debitar outro departamento.
- **RN-23 (Conversa *multi-turn*, Anti-IDOR e concorrência por turno):**
  - Histórico *multi-turn* usa mensagens tipadas (`UserMessage` / `AssistantMessage`) e `structured_payload` persiste `status` e `ruleTriggered` para restauração fiel de badges e cards (`PROCU-34` / `PROCU-35`).
  - Anti-IDOR (`404`) é validado antes de `activeTurnLocks`; qualquer turno simultâneo na mesma conversa (incluindo mesma `Idempotency-Key`) retorna `409 CONVERSATION_TURN_IN_PROGRESS`; conversas vencidas retornam `409 CONVERSATION_EXPIRED`.
- **RN-24 (Preview determinístico e binding de confirmação):**
  - `confirmOrder` valida ownership/expiração (`STALE_CONFIRMATION_PREVIEW`), `DepartmentScopeGuard` e binding completo contra o preview (`supplierId`, preço, total, `expenseType`, `deliveryDays`, `predictedStatus` e `expectedApproverRole` → `409`: `PREVIEW_PRICE_CHANGED`, `PREVIEW_SUPPLIER_CHANGED`, `PREVIEW_EXPENSE_TYPE_CHANGED`, `PREVIEW_DELIVERY_CHANGED`, `PREVIEW_STATUS_CHANGED`, `PREVIEW_APPROVER_CHANGED`).
- **RN-25 (Resiliência SSE, Rate Limit e falhas upstream de IA):**
  - Concorrência SSE limitada por `Semaphore` (`procurement.agent.stream-max-concurrent`, padrão `32`); quando esgotado, emite `event: error` (`503` / `STREAM_CAPACITY_EXCEEDED`) e fecha imediatamente sem abrir novas virtual threads.
  - `AgentStreamErrorEvent` propaga `ruleTriggered`, timeout emite `error = "GATEWAY_TIMEOUT"` (`504`, `ruleTriggered = null` no timeout de stream; `LLM_TIMEOUT` em timeout upstream), indisponibilidade upstream retorna `502 LLM_UNAVAILABLE`, conclusão/erro/timeout usam sink sincronizado atômico, `AgentRateLimitFilter` retorna `429 RATE_LIMIT_EXCEEDED` em `UTF-8`, e `GlobalExceptionHandler` sanitiza `ConstraintViolationException` (`idempotencyKey` → `Idempotency-Key`).
  - `PolicyService` singulariza corretamente `1 dia` vs `N dias`.
- **RN-26 (Deduplicação e triagem de inclusão no catálogo — `V12` / `V14`):**
  - Solicitações `PENDING_TRIAGE` para o mesmo item (`LOWER(TRIM(item_name))`) são barradas por `uk_catalog_inclusion_pending_item` e retornam **`409 Conflict`** (`CATALOG_INCLUSION_ALREADY_PENDING`); item já existente retorna `422 CATALOG_ITEM_ALREADY_EXISTS`; criação audita `CATALOG_INCLUSION_REQUESTED`.
  - A triagem usa lock pessimista (`FOR UPDATE`), rejeita decisão `PENDING_TRIAGE` (`422 INVALID_TRIAGE_DECISION`), exige dados obrigatórios + `sanctioned = true` explícito ao aprovar (`422 INVALID_HOMOLOGATION_DATA`) e audita `CATALOG_INCLUSION_APPROVED` / `CATALOG_INCLUSION_REJECTED`.
- **RN-27 (Retenção e exclusão LGPD):**
  - Exclusão voluntária: `DELETE /api/agent/conversations/{id}` (Anti-IDOR `404`), removendo `agent_messages` em cascata, definindo `catalog_inclusion_requests.conversation_id = NULL` e limpando `idempotency_keys.response_payload`, preservando linhas de `idempotency_keys` (com `purchase_order_id IS NOT NULL`), `purchase_orders` e `audit_logs`.
  - Expurgo automático (`ConversationExpirationJob`): (1) marca `ACTIVE` vencidas (`expires_at <= now`) como `EXPIRED` em loop de drenagem limitado (máx. `10` lotes por ciclo); (2) seleciona conversas já `EXPIRED` com `updated_at <= now - procurement.conversation.purge-grace-period` (padrão `P7D`), limpa `idempotency_keys.response_payload` preservando chaves fiscais com PO e `audit_logs`, e executa expurgo físico da conversa + mensagens; (3) remove apenas `idempotency_keys` sem PO (`purchase_order_id IS NULL`) mais antigas que `procurement.idempotency.ttl` (padrão `P37D`).
  - Replay após remoção LGPD (`purchase_order_id == null && response_payload == null`): retorna resposta neutra `QUERY` (`status = null`, `ruleTriggered = IDEMPOTENT_REPLAY`) informando que o conteúdo original foi removido pela política de retenção ou exclusão LGPD.

> **Referência viva gerada automaticamente:** veja [rule-catalog.md](rule-catalog.md) para o índice completo `RN-00..RN-30` × `@BusinessRule` × `RuleCode`, validado no CI.
