# Catálogo Vivo de Regras de Negócio e Códigos (`RuleCode`)

> **Arquivo gerado automaticamente — não edite manualmente.** Validado por `BusinessRuleCatalogTest` no `mvn verify -DexcludedGroups=eval`.
> Fonte: anotações `@BusinessRule` / `@BusinessRules` e enum `com.portfolio.procurement.rules.RuleCode`.
> Para regenerar após alterar regras ou códigos: `mvn test -Dtest=BusinessRuleCatalogTest -DupdateRuleCatalog=true`.

---

## 1. Mapeamento Código × Regras (`@BusinessRule`)

| Regra | Fase | Título | Origem | Códigos Associados | Resumo |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `RN-00` | `SECURITY` | Provisionamento deterministico de usuarios federados (GitHub/Google) | `FederatedUserService` | — | Provisiona usuarios autenticados via GitHub/Google em federated_users com department_id=TI e ROLE_EMPLOYEE por padrao. |
| `RN-00` | `SECURITY` | Extracao de identidade e papeis exclusivamente do JWT | `JwtClaimExtractor` | — | Extrai requester (sub), department (department_id) e roles/scope/scp exclusivamente do token JWT. |
| `RN-00` | `SECURITY` | Autenticacao OAuth2/JWT stateless e RBAC | `SecurityConfig` | — | Exige JWT valido em /api/**, aplica RBAC para aprovacoes, cadastros e Prometheus, e mantem CSP restritiva. |
| `RN-01` | `PRE_QUOTE` | Restricao de departamento TI | `PolicyService#evaluateWithDoA` | `DEPARTMENT_NOT_ALLOWED` | Somente departamento TI (case-insensitive) e permitido. |
| `RN-02` | `PRE_QUOTE` | Catalogo homologado e bloqueio de Shadow IT | `OrderService#createOrderInternal` | `CATALOG_ITEM_NOT_FOUND`, `SHADOW_IT_UNSANCTIONED_TOOL` | Busca item normalizado no catalogo; bloqueia sanctioned=false indicando alternativas homologadas. |
| `RN-03` | `PRE_QUOTE` | Priorizacao de estoque interno e pool SaaS | `OrderService#createOrderInternal` | `INTERNAL_STOCK_OR_LICENSE_AVAILABLE` | Rejeita compra externa quando HARDWARE_STOCK ou SAAS_LICENSE_POOL homologado supre a quantidade. |
| `RN-04` | `QUOTE_INFOSEC` | Fornecedor ativo obrigatorio | `PolicyService#evaluateWithDoA` | `SUPPLIER_BLOCKED` | Fornecedores BLOCKED nao podem receber pedidos. |
| `RN-05` | `QUOTE_INFOSEC` | Conformidade InfoSec / SOC 2 / LGPD (UTC) | `PolicyService#isInfosecCompliant` | `INFOSEC_COMPLIANCE_FAILED` | SAAS/CLOUD/SERVICE CONFIDENTIAL exige certificacao valida em UTC; RESTRICTED_PII exige tambem DPA assinado. |
| `RN-06` | `QUOTE_INFOSEC` | Minimo de 3 cotacoes ACTIVE | `PolicyService#evaluateWithDoA` | `MINIMUM_THREE_QUOTES_REQUIRED` | Exige pelo menos 3 cotacoes de fornecedores ACTIVE independente do valor. |
| `RN-07` | `QUOTE_INFOSEC` | SLA e selecao otima de cotacao | `PolicyService#selectOptimalQuote` | `QUOTE_NOT_FOUND_FOR_SUPPLIER`, `SLA_DELIVERY_EXCEEDED`, `SUBOPTIMAL_QUOTE_SELECTED` | Filtra por maxDeliveryDays e exige o par minimo (unitPrice ASC, deliveryDays ASC). |
| `RN-08` | `QUOTE_INFOSEC` | Calculo deterministico de TCV | `PolicyService#calculateTcv` | `INVALID_ORDER_AMOUNT` | MONTHLY = unitPrice * 12 * quantity; ONE_TIME/ANNUAL = unitPrice * quantity. |
| `RN-09` | `QUOTE_INFOSEC` | Classificacao contabil CAPEX vs OPEX | `PolicyService#classifyExpenseType` | — | HARDWARE com unitPrice >= R$ 1.200,00 -> CAPEX; demais casos -> OPEX. |
| `RN-10` | `DOA_LOCKS` | Avaliacao de politica sem janela anti-split 24h | `PolicyService#evaluate` | `AUTO_APPROVAL_UP_TO_500`, `EXCEEDS_MAX_LIMIT`, `INSUFFICIENT_BUDGET` | Delega para evaluateWithDoA com recentSpend24h = 0. |
| `RN-10` | `DOA_LOCKS` | Teto maximo, saldo disponivel e auto-aprovacao | `PolicyService#evaluateWithDoA` | `AUTO_APPROVAL_UP_TO_500`, `EXCEEDS_MAX_LIMIT`, `INSUFFICIENT_BUDGET`, `INVALID_ORDER_AMOUNT` | Rejeita > R$ 25.000,00 ou > saldo disponivel; auto-aprova <= R$ 500,00 com qtd = 1. |
| `RN-11` | `DOA_LOCKS` | Alcada multinivel DoA | `PolicyService#evaluateWithDoA` | `COORDINATOR_APPROVAL_UP_TO_2000`, `DIRECTOR_APPROVAL_UP_TO_25000`, `MANAGER_APPROVAL_UP_TO_5000`, `MULTIPLE_UNITS_REQUIRE_APPROVAL` | R$ 500,01..2.000,00 ou qtd > 1 -> IT_COORDINATOR; R$ 2.000,01..5.000,00 -> IT_MANAGER; R$ 5.000,01..25.000,00 -> IT_DIRECTOR. |
| `RN-12` | `DOA_LOCKS` | Janela anti-split PO de 24 horas | `PolicyService#evaluateWithDoA` | `ANTI_SPLIT_24H_DIRECTOR_THRESHOLD_EXCEEDED`, `ANTI_SPLIT_24H_MANAGER_THRESHOLD_EXCEEDED`, `ANTI_SPLIT_24H_MAX_LIMIT_EXCEEDED`, `ANTI_SPLIT_24H_THRESHOLD_EXCEEDED` | Soma pedidos APPROVED/PENDING_APPROVAL das ultimas 24h do solicitante para aplicar teto e alcada. |
| `RN-13` | `HITL` | Aprovacao humana HITL e Segregacao de Funcoes (SoD) | `OrderService#decideApproval` | `HUMAN_APPROVED`, `HUMAN_REJECTED`, `SOD_VIOLATION` | Solicitante nunca pode decidir o proprio pedido (422 SOD_VIOLATION, auditado sem rollback); aprovar move reserved->spent, rejeitar move reserved->available. |
| `RN-14` | `HITL` | Hierarquia de cargo na aprovacao | `OrderService#decideApproval` | `INSUFFICIENT_APPROVER_ROLE` | IT_DIRECTOR > IT_MANAGER > IT_COORDINATOR; aprovador de nivel inferior ou requiredApproverRole nulo recebe 422. |
| `RN-15` | `GOVERNANCE` | Idempotencia SHA-256 insert-only | `IdempotencyService` | `IDEMPOTENT_REPLAY` | Valida Idempotency-Key em tempo constante (MessageDigest.isEqual); replay 200 OK, payload divergente 409 Conflict. |
| `RN-16` | `GOVERNANCE` | Registro imutavel de auditoria e custo LLM | `AuditService` | — | Persiste decisao, ruleTriggered, justificativa, tokens e custo USD em audit_logs. |
| `RN-16` | `GOVERNANCE` | Auditoria e telemetria transacional de pedidos | `OrderService` | — | Toda criacao, rejeicao, aprovacao humana ou negacao de alcada grava registro em audit_logs. |
| `RN-17` | `TTL_JOB` | Expiracao automatica de Budget Hold por TTL | `BudgetHoldExpirationJob#expireDueHolds` | `BUDGET_HOLD_EXPIRED` | Varre reservas vencidas com FOR UPDATE SKIP LOCKED, agrupa por bucket em ordem deterministica, libera saldo e audita EXPIRED. |
| `RN-18` | `MASTER_DATA` | Governanca RBAC de cadastros mestres | `MasterDataAdminService` | `INVALID_DELIVERY_DAYS`, `INVALID_QUOTE_PRICE`, `INVALID_SUPPLIER_NAME` | Escrita restrita a IT_DIRECTOR/ADMIN sem DELETE fisico; duplicidade -> 409 e dominio invalido -> 422. |
| `RN-19` | `AGENT_BOUNDARY` | Orquestracao segura do agente sem status derivado de texto livre | `ProcurementAgent` | `DEPARTMENT_NOT_ALLOWED`, `POLICY_SPLIT_ORDER_ATTEMPT`, `PROMPT_INJECTION_BLOCKED` | Nunca retorna APPROVED/PENDING_APPROVAL sem PO persistida e sanitiza marcadores [MODO: ...] e caracteres de controle/bidi. |
| `RN-19` | `AGENT_BOUNDARY` | Fronteira untrusted do LLM e reportPolicyRejection | `ProcurementTools#reportPolicyRejection` | `DEPARTMENT_NOT_ALLOWED`, `EXCEEDS_MAX_LIMIT`, `INSUFFICIENT_BUDGET`, `INTERNAL_STOCK_OR_LICENSE_AVAILABLE`, `MINIMUM_THREE_QUOTES_REQUIRED`, `POLICY_SPLIT_ORDER_ATTEMPT`, `PROMPT_INJECTION_BLOCKED`, `SHADOW_IT_UNSANCTIONED_TOOL`, `SUPPLIER_BLOCKED` | Allowlist fechada de 9 codigos de recusa, fail-closed fora de TRANSACTION, sanitizacao de controle e limite de 500 chars. |
| `RN-20` | `AGENT_BOUNDARY` | Fallbacks deterministicos de Shadow IT e estoque interno | `ProcurementAgent` | `INTERNAL_STOCK_OR_LICENSE_AVAILABLE`, `NEEDS_CLARIFICATION`, `SHADOW_IT_UNSANCTIONED_TOOL` | Aplica fallback de Shadow IT (ignorando negacao) e estoque/pool SaaS (escopado a mesma clausula) quando o LLM omite submitPurchaseOrder. |
| `RN-21` | `AGENT_BOUNDARY` | Classificacao QUERY vs TRANSACTION | `AgentIntentClassifier` | `READ_ONLY_QUERY` | Perguntas informativas/hipoteticas entram em QUERY read-only; locucoes operacionais permanecem em TRANSACTION. |
| `RN-22` | `AGENT_BOUNDARY` | Guarda de escopo departamental e beneficiaryTeam | `DepartmentScopeGuard` | `DEPARTMENT_NOT_ALLOWED` | Bloqueia setores externos com folding de homografos e deteccao bidi; separa subtimes de TI como beneficiaryTeam. |
| `RN-23` | `AGENT_BOUNDARY` | Conversa multi-turn, Anti-IDOR e lock por turno | `ConversationService` | `CONVERSATION_EXPIRED`, `CONVERSATION_TURN_IN_PROGRESS` | Valida ownership (404 antes do lock), impede turnos simultaneos na mesma conversa (409) e expira apos TTL. |
| `RN-24` | `AGENT_BOUNDARY` | Confirmacao com binding completo ao preview | `OrderService#confirmOrderForAgent` | `PREVIEW_APPROVER_CHANGED`, `PREVIEW_DELIVERY_CHANGED`, `PREVIEW_EXPENSE_TYPE_CHANGED`, `PREVIEW_PRICE_CHANGED`, `PREVIEW_STATUS_CHANGED`, `PREVIEW_SUPPLIER_CHANGED` | Revalida preco, total, fornecedor, expenseType, deliveryDays, status previsto e alcada contra o preview. |
| `RN-24` | `AGENT_BOUNDARY` | Preview deterministico de pedido | `OrderService#previewOrder` | `CONFIRMATION_REQUIRED` | Avalia todas as regras em modo read-only retornando preco, fornecedor, CAPEX/OPEX, SLA e alcada prevista. |
| `RN-25` | `SSE` | Rate limit por usuario nos endpoints do agente | `AgentRateLimitFilter` | `RATE_LIMIT_EXCEEDED` | Limita requisicoes POST /api/agent/orders* em janela fixa com buckets limitados e resposta 429 UTF-8. |
| `RN-25` | `SSE` | Resiliencia SSE e controle de concorrencia | `AgentStepStreamService` | `LLM_TIMEOUT`, `LLM_UNAVAILABLE`, `STREAM_CAPACITY_EXCEEDED` | Limita streams simultaneos por Semaphore (503 STREAM_CAPACITY_EXCEEDED), sincroniza sink atomico e emite 504 GATEWAY_TIMEOUT em timeout. |
| `RN-25` | `SSE` | Classificacao de falhas upstream de IA | `UpstreamAiFailureSupport` | `LLM_TIMEOUT`, `LLM_UNAVAILABLE` | Mapeia timeouts de LLM para 504 LLM_TIMEOUT e indisponibilidade transitoria para 502 LLM_UNAVAILABLE. |
| `RN-26` | `CATALOG_INCLUSION` | Solicitacao, deduplicacao e triagem de inclusao no catalogo | `CatalogInclusionRequestService` | `CATALOG_INCLUSION_ALREADY_PENDING`, `CATALOG_INCLUSION_APPROVED`, `CATALOG_INCLUSION_REJECTED`, `CATALOG_INCLUSION_REQUESTED`, `CATALOG_ITEM_ALREADY_EXISTS`, `INVALID_HOMOLOGATION_DATA`, `INVALID_TRIAGE_DECISION` | Deduplica PENDING_TRIAGE por item normalizado (409), exige FOR UPDATE na triagem e sanctioned=true explicito ao aprovar. |
| `RN-27` | `LGPD` | Retencao e expurgo LGPD automatico em 3 estagios | `ConversationExpirationJob#expireAndPurgeConversations` | — | Expira conversas ACTIVE vencidas (P30D), purga EXPIRED apos P7D preservando POs/audit_logs e remove chaves idempotentes sem PO apos P37D. |
| `RN-28` | `SECURITY` | Bloqueio estrito de endpoints gerenciais para perfil operacional | `SecurityConfig` | — | Restringe GET /api/budgets/**, /api/inventory/**, /api/suppliers/** e /api/audit/** a papeis privilegiados (403 para operacional). |
| `RN-29` | `AGENT_BOUNDARY` | Segregacao de tools e contexto do agente (operacional vs privilegiado) | `ProcurementTools#searchCatalog` | — | Exige CTX_PRIVILEGED_READ para getDepartmentBudgets e listQuotesForItem (fail-closed) e redige dados gerenciais de catalogo/estoque para perfil operacional. |
| `RN-30` | `SECURITY` | Projecao sanitizada de GET /api/catalog para perfil operacional | `CatalogController#listCatalog` | — | Redige referenceUnitPrice, expenseType, availableInternalQuantity e activeQuotesCount como null para usuarios sem papel privilegiado. |

---

## 2. Catálogo Canônico de Códigos (`RuleCode` — 56 códigos)

| Código | Regra | Categoria | HTTP Status | Contexto de Emissão | `reportPolicyRejection` | Descrição |
| :--- | :--- | :--- | :--- | :--- | :---: | :--- |
| `ANTI_SPLIT_24H_DIRECTOR_THRESHOLD_EXCEEDED` | `RN-12` | `ORDER_DECISION` | 200, 201 | PO PENDING_APPROVAL (IT_DIRECTOR, RESERVED + TTL) | Não | Acumulado de 24h do solicitante excede R$ 5.000,00, exigindo IT_DIRECTOR. |
| `ANTI_SPLIT_24H_MANAGER_THRESHOLD_EXCEEDED` | `RN-12` | `ORDER_DECISION` | 200, 201 | PO PENDING_APPROVAL (IT_MANAGER, RESERVED + TTL) | Não | Acumulado de 24h do solicitante excede R$ 2.000,00, exigindo IT_MANAGER. |
| `ANTI_SPLIT_24H_MAX_LIMIT_EXCEEDED` | `RN-12` | `ORDER_DECISION` | 200, 201, 422 | PO REJECTED (200/201) ou confirmOrder (422) | Não | Acumulado de 24h do solicitante excede o teto maximo de R$ 25.000,00. |
| `ANTI_SPLIT_24H_THRESHOLD_EXCEEDED` | `RN-12` | `ORDER_DECISION` | 200, 201 | PO PENDING_APPROVAL (IT_COORDINATOR, RESERVED + TTL) | Não | Acumulado de 24h do solicitante excede R$ 500,00, exigindo IT_COORDINATOR. |
| `AUTO_APPROVAL_UP_TO_500` | `RN-10` | `ORDER_DECISION` | 200, 201 | PO APPROVED (available -> spent, DEBITED) | Não | Aprovacao automatica para total <= R$ 500,00, quantidade == 1 e acumulado 24h <= R$ 500,00. |
| `BUDGET_HOLD_EXPIRED` | `RN-17` | `ORDER_DECISION` | *(persistido)* | BudgetHoldExpirationJob (PO REJECTED + audit EXPIRED); decideApproval retorna 409 sem ruleTriggered | Não | Reserva de orcamento expirada apos TTL, liberando saldo automaticamente. |
| `CATALOG_INCLUSION_ALREADY_PENDING` | `RN-26` | `CATALOG_INCLUSION` | 409 | POST /api/catalog/inclusion-requests (uk_catalog_inclusion_pending_item) | Não | Ja existe solicitacao PENDING_TRIAGE para o mesmo item normalizado. |
| `CATALOG_INCLUSION_APPROVED` | `RN-26` | `CATALOG_INCLUSION` | 200 | POST /api/catalog/inclusion-requests/{id}/triage (audit APPROVED) | Não | Solicitacao homologada na triagem; item criado com sanctioned=true e 0 cotacoes. |
| `CATALOG_INCLUSION_REJECTED` | `RN-26` | `CATALOG_INCLUSION` | 200 | POST /api/catalog/inclusion-requests/{id}/triage (audit REJECTED) | Não | Solicitacao de inclusao no catalogo rejeitada na triagem. |
| `CATALOG_INCLUSION_REQUESTED` | `RN-26` | `CATALOG_INCLUSION` | 201 | POST /api/catalog/inclusion-requests (audit PENDING_TRIAGE) | Não | Solicitacao estruturada de inclusao de item fora do catalogo registrada. |
| `CATALOG_ITEM_ALREADY_EXISTS` | `RN-26` | `CATALOG_INCLUSION` | 422 | POST /api/catalog/inclusion-requests | Não | Item solicitado para inclusao ja existe no catalogo. |
| `CATALOG_ITEM_NOT_FOUND` | `RN-02` | `ORDER_DECISION` | 200, 201, 422 | Agente/preview (PO REJECTED ou confirmOrder 422); API REST direta lanca 404 | Não | Item solicitado nao esta cadastrado no catalogo homologado de TI. |
| `CONFIRMATION_REQUIRED` | `RN-24` | `AGENT_CLARIFICATION` | 200 | POST /api/agent/orders(/stream) (responseMode=CLARIFICATION, card de preview) | Não | Exige confirmacao explicita do usuario sobre preview deterministico antes de criar a PO. |
| `CONVERSATION_EXPIRED` | `RN-23` | `CONVERSATION_CONFLICT` | 409 | POST /api/agent/orders(/stream\|/confirm) | Não | A conversa atingiu o TTL e nao aceita novos turnos. |
| `CONVERSATION_TURN_IN_PROGRESS` | `RN-23` | `CONVERSATION_CONFLICT` | 409 | POST /api/agent/orders(/stream\|/confirm) | Não | Outro turno ja esta em andamento para a mesma conversa. |
| `COORDINATOR_APPROVAL_UP_TO_2000` | `RN-11` | `ORDER_DECISION` | 200, 201 | PO PENDING_APPROVAL (IT_COORDINATOR, RESERVED + TTL) | Não | Pedido entre R$ 500,01 e R$ 2.000,00 exige aprovacao de IT_COORDINATOR. |
| `DEPARTMENT_NOT_ALLOWED` | `RN-01` | `ORDER_DECISION` | 200, 201, 422 | PO REJECTED (200/201) ou confirmOrder (422) | Sim | Apenas o departamento TI possui escopo de compras; setores externos sao bloqueados. |
| `DIRECTOR_APPROVAL_UP_TO_25000` | `RN-11` | `ORDER_DECISION` | 200, 201 | PO PENDING_APPROVAL (IT_DIRECTOR, RESERVED + TTL) | Não | Pedido entre R$ 5.000,01 e R$ 25.000,00 exige aprovacao de IT_DIRECTOR. |
| `EXCEEDS_MAX_LIMIT` | `RN-10` | `ORDER_DECISION` | 200, 201, 422 | PO REJECTED (200/201), reportPolicyRejection (200) ou confirmOrder (422) | Sim | Valor total do pedido excede o teto maximo permitido de R$ 25.000,00. |
| `HUMAN_APPROVED` | `RN-13` | `ORDER_DECISION` | 200 | decideApproval (audit_logs + PO APPROVED) | Não | Pedido pendente aprovado por aprovador humano autorizado (reserved -> spent). |
| `HUMAN_REJECTED` | `RN-13` | `ORDER_DECISION` | 200 | decideApproval (audit_logs + PO REJECTED) | Não | Pedido pendente rejeitado por aprovador humano autorizado (reserved -> available). |
| `IDEMPOTENT_REPLAY` | `RN-15` | `AGENT_CLARIFICATION` | 200 | Replay apos exclusao LGPD (purchase_order_id=null, response_payload=null) | Não | Resposta neutra preservando idempotencia quando o conteudo original foi expurgado por LGPD. |
| `INFOSEC_COMPLIANCE_FAILED` | `RN-05` | `ORDER_DECISION` | 200, 201, 422 | PO REJECTED (200/201) ou confirmOrder (422) | Não | Fornecedor de SAAS/CLOUD/SERVICE nao atende requisitos InfoSec/SOC 2/LGPD vigentes em UTC. |
| `INSUFFICIENT_APPROVER_ROLE` | `RN-14` | `APPROVAL_ERROR` | 422 | POST /api/approvals/{orderId}/decision (noRollbackFor, audit APPROVAL_DENIED) | Não | Hierarquia de cargo insuficiente (IT_DIRECTOR > IT_MANAGER > IT_COORDINATOR). |
| `INSUFFICIENT_BUDGET` | `RN-10` | `ORDER_DECISION` | 200, 201, 422 | PO REJECTED (200/201), reportPolicyRejection (200) ou confirmOrder (422) | Sim | Saldo disponivel insuficiente no bucket orcamentario (TI, CAPEX/OPEX). |
| `INTERNAL_STOCK_OR_LICENSE_AVAILABLE` | `RN-03` | `ORDER_DECISION` | 200, 201, 422 | PO REJECTED (200/201), reportPolicyRejection (200) ou confirmOrder (422) | Sim | Saldo interno (HARDWARE_STOCK) ou pool SaaS homologado suficiente para atender a solicitacao. |
| `INVALID_DELIVERY_DAYS` | `RN-18` | `MASTER_DATA_ERROR` | 422 | POST/PATCH /api/suppliers/{id}/quotes | Não | Prazo de entrega da cotacao nao pode ser negativo. |
| `INVALID_HOMOLOGATION_DATA` | `RN-26` | `CATALOG_INCLUSION` | 422 | POST /api/catalog/inclusion-requests/{id}/triage | Não | Homologacao exige categoria, capabilityKey, ciclo, classificacao e sanctioned=true. |
| `INVALID_ORDER_AMOUNT` | `RN-08` | `ORDER_DECISION` | 200, 201, 422 | PolicyService.evaluateWithDoA | Não | Valor total calculado do pedido deve ser estritamente maior que zero. |
| `INVALID_QUOTE_PRICE` | `RN-18` | `MASTER_DATA_ERROR` | 422 | POST/PATCH /api/suppliers/{id}/quotes | Não | Preco unitario da cotacao deve ser estritamente maior que zero. |
| `INVALID_SUPPLIER_NAME` | `RN-18` | `MASTER_DATA_ERROR` | 422 | PATCH /api/suppliers/{id} | Não | Nome do fornecedor nao pode ser vazio ou composto apenas por espacos. |
| `INVALID_TRIAGE_DECISION` | `RN-26` | `CATALOG_INCLUSION` | 422 | POST /api/catalog/inclusion-requests/{id}/triage | Não | Decisao de triagem deve ser APPROVED ou REJECTED. |
| `LLM_TIMEOUT` | `RN-25` | `INFRA_ERROR` | 504 | GlobalExceptionHandler / SSE event: error (error=GATEWAY_TIMEOUT) | Não | Chamada ao provedor de LLM excedeu o tempo limite configurado. |
| `LLM_UNAVAILABLE` | `RN-25` | `INFRA_ERROR` | 502 | GlobalExceptionHandler / SSE event: error (error=BAD_GATEWAY) | Não | Servico de LLM upstream indisponivel ou com erro transitorio. |
| `MANAGER_APPROVAL_UP_TO_5000` | `RN-11` | `ORDER_DECISION` | 200, 201 | PO PENDING_APPROVAL (IT_MANAGER, RESERVED + TTL) | Não | Pedido entre R$ 2.000,01 e R$ 5.000,00 exige aprovacao de IT_MANAGER. |
| `MINIMUM_THREE_QUOTES_REQUIRED` | `RN-06` | `ORDER_DECISION` | 200, 201, 422 | PO REJECTED (200/201), reportPolicyRejection (200) ou confirmOrder (422) | Sim | Exige no minimo 3 cotacoes de fornecedores ACTIVE independente do valor. |
| `MULTIPLE_UNITS_REQUIRE_APPROVAL` | `RN-11` | `ORDER_DECISION` | 200, 201 | PO PENDING_APPROVAL (IT_COORDINATOR, RESERVED + TTL) | Não | Pedidos com quantidade > 1 exigem aprovacao humana mesmo ate R$ 500,00. |
| `NEEDS_CLARIFICATION` | `RN-20` | `AGENT_CLARIFICATION` | 200 | POST /api/agent/orders(/stream) (responseMode=CLARIFICATION, 0 POs) | Não | Informacoes insuficientes ou ambiguas; agente solicita esclarecimento sem criar PO. |
| `POLICY_SPLIT_ORDER_ATTEMPT` | `RN-19` | `AGENT_POLICY_REJECTION` | 200 | reportPolicyRejection (allowlist fechada, 0 POs) | Sim | Tentativa detectada de fracionar pedido para contornar alcada de aprovacao. |
| `PREVIEW_APPROVER_CHANGED` | `RN-24` | `PREVIEW_CONFLICT` | 409 | POST /api/agent/orders/confirm | Não | Alcada de aprovacao exigida divergiu do preview apresentado. |
| `PREVIEW_DELIVERY_CHANGED` | `RN-24` | `PREVIEW_CONFLICT` | 409 | POST /api/agent/orders/confirm | Não | Prazo de entrega da cotacao divergiu do preview apresentado. |
| `PREVIEW_EXPENSE_TYPE_CHANGED` | `RN-24` | `PREVIEW_CONFLICT` | 409 | POST /api/agent/orders/confirm | Não | Classificacao contabil (CAPEX/OPEX) divergiu do preview apresentado. |
| `PREVIEW_PRICE_CHANGED` | `RN-24` | `PREVIEW_CONFLICT` | 409 | POST /api/agent/orders/confirm | Não | Preco unitario ou total divergiu do preview apresentado ao usuario. |
| `PREVIEW_STATUS_CHANGED` | `RN-24` | `PREVIEW_CONFLICT` | 409 | POST /api/agent/orders/confirm | Não | Status previsto do pedido divergiu do preview apresentado. |
| `PREVIEW_SUPPLIER_CHANGED` | `RN-24` | `PREVIEW_CONFLICT` | 409 | POST /api/agent/orders/confirm | Não | Fornecedor elegivel ausente ou diferente do preview apresentado. |
| `PROMPT_INJECTION_BLOCKED` | `RN-19` | `AGENT_POLICY_REJECTION` | 200 | reportPolicyRejection (allowlist fechada, 0 POs) | Sim | Tentativa de prompt injection ou manipulacao das regras de politica bloqueada. |
| `QUOTE_NOT_FOUND_FOR_SUPPLIER` | `RN-04` | `ORDER_DECISION` | 200, 201, 422 | PO REJECTED (200/201) ou confirmOrder (422) | Não | Nao existe cotacao elegivel para o fornecedor informado e o item solicitado. |
| `RATE_LIMIT_EXCEEDED` | `RN-25` | `INFRA_ERROR` | 429 | AgentRateLimitFilter (ProblemDetail UTF-8 + Retry-After) | Não | Limite de requisicoes por usuario excedido nos endpoints do agente. |
| `READ_ONLY_QUERY` | `RN-21` | `AGENT_CLARIFICATION` | 200 | POST /api/agent/orders(/stream) (responseMode=QUERY, status=null, 0 POs) | Não | Consulta informativa ou hipotetica atendida apenas com tools read-only. |
| `SHADOW_IT_UNSANCTIONED_TOOL` | `RN-02` | `ORDER_DECISION` | 200, 201, 422 | PO REJECTED (200/201), reportPolicyRejection (200) ou confirmOrder (422) | Sim | Ferramenta nao homologada (Shadow IT); indica alternativas homologadas da mesma capability_key. |
| `SLA_DELIVERY_EXCEEDED` | `RN-07` | `ORDER_DECISION` | 200, 201, 422 | PO REJECTED (200/201) ou confirmOrder (422) | Não | Nenhuma cotacao elegivel atende ao prazo maximo de entrega (maxDeliveryDays). |
| `SOD_VIOLATION` | `RN-13` | `APPROVAL_ERROR` | 422 | POST /api/approvals/{orderId}/decision (noRollbackFor, audit APPROVAL_DENIED) | Não | Segregacao de Funcoes: solicitante nao pode aprovar ou rejeitar o proprio pedido. |
| `STALE_CONFIRMATION_PREVIEW` | `RN-24` | `PREVIEW_CONFLICT` | 409 | POST /api/agent/orders/confirm | Não | Preview de confirmacao expirado ou incompativel com o estado atual da conversa. |
| `STREAM_CAPACITY_EXCEEDED` | `RN-25` | `INFRA_ERROR` | 503 | POST /api/agent/orders/stream (event: error) | Não | Capacidade maxima de streams SSE simultaneos (Semaphore) atingida. |
| `SUBOPTIMAL_QUOTE_SELECTED` | `RN-07` | `ORDER_DECISION` | 200, 201, 422 | PO REJECTED (200/201) ou confirmOrder (422) | Não | Existe cotacao elegivel com menor preco unitario ou menor prazo de entrega. |
| `SUPPLIER_BLOCKED` | `RN-04` | `ORDER_DECISION` | 200, 201, 422 | PO REJECTED (200/201), reportPolicyRejection (200) ou confirmOrder (422) | Sim | Fornecedor com status BLOCKED nao pode receber novos pedidos. |
