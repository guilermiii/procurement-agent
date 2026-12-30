# IT Procurement Agent

Agente de compras corporativas do departamento de **TI** construído sob o padrão ***Thin Agent / Fat Platform***: a IA conduz conversas *multi-turn*, consultas *read-only* e triagem de solicitações em linguagem natural, enquanto **regras financeiras, patrimoniais, de segurança, de autenticação, de concorrência, de retenção LGPD e de auditoria 100% determinísticas** vivem no backend Java com PostgreSQL 17 (`pgvector`).

> **Princípio central:** *O LLM propõe; o motor determinístico dispõe.* O modelo nunca decide `totalAmount`, `idempotencyKey`, `requester`, `department`, `approverRole` ou status transacional final (e recusas de política sem PO passam por tool estruturada com *allowlist* fechada, nunca por regex em texto livre).

---

## Stack Técnica

- **Java 25** · **Spring Boot 3.4.5** · **Maven**
- **Spring AI 1.0.0** (DeepSeek via API compatível com OpenAI, `temperature: 0.0`, histórico com mensagens tipadas `UserMessage`/`AssistantMessage`)
- **Spring Security OAuth2 Resource Server + OAuth2 Client** (JWT *stateless* via `JWK Set URI`, `Issuer URI` ou `HS256`; login federado **GitHub** e **Google** emitindo cookie `HttpOnly` `SameSite=Lax` `pa_session`, precedência de `Authorization: Bearer`, `CsrfOriginFilter` *fail-closed*, `FederatedAwareJwtDecoder`, revogação e `roles_csv` ao vivo em `federated_users`, `server.forward-headers-strategy: framework`, `DispatcherType.ASYNC`/`ERROR` liberados para SSE)
- **PostgreSQL 17 (`pgvector/pgvector:pg17`)** (Docker Compose) + **Flyway** (`V1..V16`, `ddl-auto: validate`, coluna `vector(1536)` + índice parcial HNSW + índices compostos/parciais `V15` + tabela `federated_users` `V16`)
- **Observabilidade:** Spring Boot Actuator (`/actuator/health/**`, `/actuator/prometheus`, `/actuator/info`) · Micrometer Prometheus · OpenTelemetry OTLP · MDC (`traceId`/`spanId` propagados em SSE)
- **Front-end clean Obsidian `#0F172A` ([ADR-0001](docs/adr/0001-minimalist-frontend-stack.md), [ADR-0006](docs/adr/0006-guided-chat-ui-and-progressive-feedback.md), [ADR-0007](docs/adr/0007-authenticated-step-event-streaming.md)):** HTML5 + CSS3 modular (`styles/{tokens,layout,components,views,public}.css`) + Vanilla JS ES Modules (`js/ui/*`, `js/views/{home,login,assistant,orders,approvals,resources,suppliers,audit}.js`) servido diretamente pelo Spring Boot (sem bundler em runtime, CSP `style-src 'self'`), com homepage pública (`#home`), login SSO federado (`#login` sem textarea JWT, sessão em memória via `GET /api/auth/me` com `credentials: "same-origin"`), App Shell sidebar `236px` (drawer mobile `<= 720px`) e streaming autenticado via `fetch` SSE
- **Qualidade & Testes:** JUnit 5 · Mockito · Testcontainers (`pgvector/pgvector:pg17`) · ArchUnit (`15` regras) · OpenAPI Contract (`29` operações) · Spotless · SpotBugs + FindSecBugs + SpotBugs `PERFORMANCE` (`threshold=Low`) · JaCoCo · PIT (opcional) · Biome (`performance`) · Playwright E2E
- **Padrões de código:** sem Lombok (`record` para DTOs), configuração em YAML (`application.yml` / `application-dev.yml`), virtual threads habilitadas, compressão HTTP gzip + revalidação condicional (`max-age=0, must-revalidate, public`) para estáticos e `no-store` preservado em `/`, `/index.html`, `/api/**` e `/actuator/**`, SLF4J

---

## Arquitetura

```mermaid
flowchart TD
    UI(["Front-end Web (static/: #home, #login, App Shell)"]) -->|"Cookie HttpOnly (pa_session) / Bearer JWT"| Sec["SecurityFilterChain (OAuth2 Resource Server + Client + CsrfOriginFilter)"]
    User(["Solicitante / API"]) -->|"POST /api/agent/orders(/stream|/confirm) ou /api/orders"| Sec
    Sec -->|"401/403 ProblemDetail"| Denied["Rejeição Stateless"]
    Sec -->|"OAuth2 SSO GitHub/Google"| AuthCtrl["AuthController / FederatedOAuthSuccessHandler"]
    Sec -->|"sub, department_id, roles"| AgentCtrl["AgentController / AgentConversationController"]
    Sec -->|"sub, department_id, roles"| OrderCtrl["OrderController"]
    Sec -->|"IT_MANAGER / IT_DIRECTOR"| ApprovalCtrl["ApprovalController"]
    Sec -->|"GET autenticado / POST,PATCH IT_DIRECTOR ou ADMIN"| MasterCtrl["CatalogController / SupplierController / CatalogInclusionRequestController"]

    AgentCtrl --> Stream["AgentStepStreamService (Semaphore + SseEmitter + MDC)"]
    Stream --> Agent["ProcurementAgent (Spring AI + ToolContext + Typed History)"]
    AgentCtrl --> Agent
    Agent --> Intent["AgentIntentClassifier (QUERY vs TRANSACTION)"]
    Intent -->|"QUERY (read-only)"| ReadTools["searchCatalog / checkInternalInventoryAndCatalog / listQuotesForItem / getDepartmentBudgets / listMyOrders"]
    Intent -->|"TRANSACTION"| Scope["DepartmentScopeGuard (TI vs externos + beneficiaryTeam)"]
    Scope --> TxTools["Tools read-only + submitPurchaseOrder + reportPolicyRejection (allowlist)"]
    TxTools --> OrderSvc["OrderService (@Transactional)"]
    ReadTools --> CatSvc["CatalogLookupService (Lexical + Hybrid pgvector)"]
    OrderCtrl --> OrderSvc
    ApprovalCtrl --> OrderSvc

    OrderSvc --> P1["Fase 1: Depto TI, Shadow IT & Estoque/Pool SaaS"]
    P1 --> P2["Fase 2: Fornecedor, >=3 Cotações, InfoSec, SLA & TCV"]
    P2 --> Locks["pg_advisory_xact_lock(requester) → Budget FOR UPDATE"]
    Locks --> DoA["Alçada Multinível + Anti-Split 24h + Budget Hold (TTL)"]
    DoA --> TTL["BudgetHoldExpirationJob (@Scheduled, FOR UPDATE SKIP LOCKED)"]
    Agent --> ConvJob["ConversationExpirationJob (3 estágios LGPD + V14)"]
    DoA --> HITL(["Aprovador Humano: POST /api/approvals/{id}/decision"])
```

### Estrutura de Pacotes
- `controller/` — Endpoints REST e SSE (`AuthController`, `AgentController`, `AgentConversationController`, `OrderController`, `ApprovalController`, `BudgetController`, `InventoryController`, `CatalogController`, `CatalogInclusionRequestController`, `SupplierController`, `AuditController`, `GlobalExceptionHandler`)
- `dto/` — Contratos de entrada/saída (`record` + Bean Validation)
- `service/` — Regras determinísticas (`PolicyService`), orquestração transacional (`OrderService`), expiração TTL (`BudgetHoldExpirationJob`), conversas/retenção LGPD (`ConversationService`, `ConversationExpirationJob`), provisionamento federado (`FederatedUserService`, `FederatedAccountDisabledException`), intenção e escopo (`AgentIntentClassifier`, `DepartmentScopeGuard`), busca lexical e híbrida `pgvector` (`CatalogLookupService`, `CatalogVectorSearchService`, `CatalogEmbeddingIndexService`, `OpenAiCompatibleEmbeddingProvider`, `NoOpCatalogEmbeddingProvider`), solicitações de inclusão (`CatalogInclusionRequestService`), gestão RBAC de cadastros (`MasterDataAdminService`), idempotência *insert-only* (`IdempotencyService`) e auditoria (`AuditService`)
- `security/` — `SecurityConfig`, `JwtClaimExtractor`, `JwtTokenService`, `FederatedAwareJwtDecoder`, `FederatedAuthProperties`, `FederatedOAuthConfig`, `FederatedOAuthSuccessHandler`, `AuthCookieSupport`, `CookieBearerTokenResolver`, `CsrfOriginFilter`, `HttpCookieOAuth2AuthorizationRequestRepository`, `NoOpOAuth2AuthorizedClientRepository` e `AgentRateLimitFilter`
- `observability/` — `ProcurementMetrics` (contadores Micrometer/Prometheus)
- `agent/` e `agent/tools/` — `ProcurementAgent`, `AgentStepStreamService`, `AgentStepListener`, `CostTracker`, `ProcurementTools` e `TurnContextCollector`
- `model/` e `repository/` — Entidades JPA (`FederatedUser`, `IdempotencyKeyRecord` com `Persistable<String>`) e repositórios Spring Data
- `config/` — `ClockConfig` (relógio canônico em UTC) e `CatalogEmbeddingProperties`
- `src/main/resources/prompts/` — System prompt externo (`procurement-system.md`)
- `src/main/resources/static/` — Interface web Obsidian `#0F172A` com páginas públicas (**Homepage `#home`** e **Login SSO `#login`** GitHub/Google em `styles/public.css`) e 6 views autenticadas em `js/views/`: **Assistente IA** split-view 3 colunas `100dvh` com Histórico/LGPD/Preview/Streaming SSE, **Pedidos** 6 colunas + drawer e modal compartilhado `js/ui/manual-order-modal.js`, **Aprovações** inbox *Master-Detail* com barra fixa e atalhos, **Orçamento & Estoque** com popover de política, **Fornecedores & Catálogo** em sub-abas + modais CRUD e **Auditoria** *ledger* + drawer anti-XSS
- `src/main/resources/db/migration/` — Migrations Flyway imutáveis (`V1`–`V16`)

---

## Capacidades Implementadas

| Área | Destaques Técnicos |
| :--- | :--- |
| **Fundação Determinística** | `Clock` UTC, catálogo tipado (`catalog_items`), pipeline bifásico, cálculo de TCV (`MONTHLY * 12`), SLA/melhor cotação determinística, idempotência `SHA-256` *insert-only* (sem colisão `|PREVIEW`), `ToolContext` com guard de chamada única. |
| **Agente Conversacional (V1)** | Histórico *multi-turn* persistido (`V11`, mensagens tipadas `UserMessage`/`AssistantMessage`), separação `QUERY` vs `TRANSACTION` (`AgentIntentClassifier`), `DepartmentScopeGuard` com `beneficiaryTeam`, `quickReplies` determinísticos, Anti-IDOR antes de `activeTurnLocks` (`404`) e `409 CONVERSATION_TURN_IN_PROGRESS` para turnos concorrentes (incluindo mesma chave). |
| **Inclusão, Preview & Streaming SSE (V2)** | Fluxo estruturado fora do catálogo (`V12` + deduplicação `V14`), triagem RBAC com `FOR UPDATE`, card de confirmação determinística com binding completo preview → confirm (`6` códigos `PREVIEW_*_CHANGED`), streaming autenticado `POST /api/agent/orders/stream` (`Semaphore`, interrupção cooperativa, `504` em timeout, `ruleTriggered` em `event: error`) e parser SSE CRLF seguro no cliente. |
| **`pgvector`, Busca Híbrida & LGPD (V3)** | Schema `pgvector` (`V13`, índice parcial HNSW), indexação assíncrona feature-flagged (`CATALOG_EMBEDDINGS_ENABLED=false` padrão) com guard contra reindex concorrente, ranking híbrido (vetor puro limitado a `49 < 70`), sidebar entre sessões, `DELETE` voluntário + `ConversationExpirationJob` em 3 estágios (`P30D` + `P7D` + TTL `P37D` para chaves sem PO) e replay neutro pós-exclusão LGPD. |
| **Fronteira *Untrusted* do LLM (Onda 4)** | Regex `explicitReject` removida; recusas de política sem PO passam por `ProcurementTools.reportPolicyRejection` com *allowlist* fechada (fail-closed fora de `TRANSACTION`, sanitização `[\r\n\t\p{Cntrl}]+`, máx. `500` chars); fallbacks de Shadow IT e estoque blindados contra negação e cruzamento de cláusula. |
| **Orçamentos `CAPEX`/`OPEX` & *Budget Hold*** | Buckets independentes (`TI/CAPEX` R\$ 50.000,00 e `TI/OPEX` R\$ 20.000,00), reserva transacional (`RESERVED`), TTL `PT24H` (`BudgetHoldExpirationJob` com `FOR UPDATE SKIP LOCKED`) e ordem canônica de locks. |
| **Alçada Multinível, *SoD* & *Anti-Split 24h*** | Auto-aprovação até R\$ 500,00 (`qty == 1`); `IT_MANAGER` (R\$ 500,01–5.000,00 ou `qty > 1`); `IT_DIRECTOR` (R\$ 5.000,01–25.000,00); rejeição `> R\$ 25.000,00`. Violação de *SoD* ou cargo grava `APPROVAL_DENIED` (`noRollbackFor`) e retorna HTTP `422`. `pg_advisory_xact_lock` impede fracionamento em 24h. |
| **InfoSec, Estoque Interno & *Shadow IT*** | Bloqueio de ferramentas não homologadas (`SHADOW_IT_UNSANCTIONED_TOOL`), pool SaaS restrito a itens homologados, preço de referência filtrado por InfoSec/DPA e gate UTC (`infosec_certified`, `infosec_expires_at`, `dpa_signed`). |
| **Desempenho & Linters Zero-Dep (`V15`)** | `9` novos índices compostos/parciais e remoção de índice redundante (`V15`); paginação retrocompatível (`limit`/`page` opcionais + filtro `status` em `/api/orders`, mantendo JSON array e fila de Aprovações server-side); dedup de queries em `OrderService`; lookup pontual + snapshot lexical pré-normalizado CAS em `CatalogLookupService`; fallback determinístico sem regex em loop e batch de estoque em `ProcurementAgent`; jobs em lote e `pgvector` CTE single-bind; `embedBatch` validado com fallback 1-a-1; rate limiter linear (`429` em `UTF-8`) e `ReentrantLock ioLock` no SSE; gzip + revalidação `Last-Modified`/`304` para `/styles/**` e `/js/**`; `Intl` cache + debounce `150ms`; Layered JAR + `-XX:+ExitOnOutOfMemoryError`; e linters `Biome performance`, `SpotBugs PERFORMANCE` (`threshold=Low`) e `ArchUnit`. |
| **Redesign Obsidian & Hardening QA (Wave 1)** | Sidebar fixa `236px` (drawer mobile `<= 720px`), `styles/{tokens,layout,components,views,public}.css` liberados via `"/styles/**"` (`SecurityConfig`), favicon SVG inline CSP-safe, `Idempotency-Key` reutilizada em retries recuperáveis e rotacionada em `4xx` terminais, `#suppliers` com erros inline em modais `<dialog>`, sanitização de marcadores `[MODO: ...]` no turno atual e no histórico `USER`, folding de homógrafos cirílicos/gregos **antes** de `toLowerCase` (`DepartmentScopeGuard`), remoção de caracteres bidi/`\p{Cf}` em `buildSafeItemHint`, `ConstraintViolationException` sanitizada (`Idempotency-Key`) e pluralização PT-BR (`1 dia` / `N dias`). |
| **Homepage Pública, Login Federado OAuth2 & Hardening (`V16`)** | Homepage institucional (`#home`) e tela de login 100% SSO federado (`#login` — **GitHub** e **Google**, sem textarea JWT nem `decodeJwtSession` no cliente); sessão via cookie `HttpOnly` `SameSite=Lax` (`pa_session`) com precedência de `Authorization: Bearer`; tabela `federated_users` (`V16`, `gh.`/`gg.` *namespaced*, `department_id=TI` e `ROLE_EMPLOYEE` por padrão, `PROPAGATION_REQUIRES_NEW` com retry em concorrência, `email_verified=true` exigido no Google, revogação e `roles_csv` lidos ao vivo); `FederatedAwareJwtDecoder` (`FEDERATED_ISSUER`); `HttpCookieOAuth2AuthorizationRequestRepository` assinado HMAC-SHA256 (`<= 3800` bytes); `NoOpOAuth2AuthorizedClientRepository`; `CsrfOriginFilter` *fail-closed* (`Origin`/`Referer`/`Sec-Fetch-Site`); `JWT_SECRET >= 32` bytes *fail-fast*; `server.forward-headers-strategy: framework`; e redirecionamento *allowlisted* (`oauth_failed` vs `account_disabled`). |
| **Observabilidade** | Probes públicos (`/actuator/health/**`), métricas Prometheus protegidas (`/actuator/prometheus`) e tracing OpenTelemetry OTLP com `traceId`/`spanId` no MDC (propagado nas threads virtuais SSE). |

---

## Endpoints REST e Streaming

| Método | Rota | Autenticação / Role | Descrição |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/auth/providers` | Público | Lista provedores OAuth2 federados habilitados (`github`, `google`) |
| `GET` | `/oauth2/authorization/{github\|google}` | Público | Inicia o fluxo Authorization Code OAuth2 (callback em `/login/oauth2/code/{provider}`) |
| `GET` | `/api/auth/me` | Autenticado *(cookie `pa_session` ou Bearer)* | Metadados da sessão atual (nome, e-mail, provedor, `department_id`, roles e expiração) |
| `POST` | `/api/auth/logout` | Público *(protegido por `CsrfOriginFilter`)* | Encerra a sessão removendo o cookie `HttpOnly` `pa_session` (`204 No Content`) |
| `POST` | `/api/agent/orders` | JWT autenticado + `Idempotency-Key` | Intake conversacional via IA (síncrono) |
| `POST` | `/api/agent/orders/stream` | JWT autenticado + `Idempotency-Key` | Streaming SSE (`step` / `result` / `error` com `ruleTriggered`) |
| `POST` | `/api/agent/orders/confirm` | JWT autenticado + `Idempotency-Key` | Confirmação revalidada de preview determinístico |
| `GET` | `/api/agent/conversations` | JWT autenticado | Listagem paginada das próprias conversas |
| `GET` | `/api/agent/conversations/{id}` | JWT autenticado *(owner)* | Detalhe e mensagens da conversa (Anti-IDOR `404`) |
| `DELETE` | `/api/agent/conversations/{id}` | JWT autenticado *(owner)* | Exclusão voluntária LGPD (scrub de `response_payload`) |
| `POST` | `/api/orders` | JWT autenticado + `Idempotency-Key` | Criação determinística direta sem LLM |
| `GET` | `/api/orders` / `/api/orders/{id}` | JWT autenticado | Consulta de pedidos (inclui `holdExpiresAt` e `beneficiaryTeam`) |
| `POST` | `/api/approvals/{orderId}/decision` | `IT_MANAGER` ou `IT_DIRECTOR` | Aprovação/rejeição humana (*HITL* com *SoD*, cargo e guarda TTL) |
| `GET` | `/api/budgets?department=TI` | JWT autenticado | Saldos `CAPEX` e `OPEX` (`total`, `reserved`, `spent`, `available`) |
| `GET` | `/api/inventory` | JWT autenticado | Lotes de estoque interno e pool de licenças SaaS |
| `GET` | `/api/catalog?q=` | JWT autenticado | Lookup somente leitura do catálogo (preço InfoSec e pool apenas homologados) |
| `POST` | `/api/catalog` | `IT_DIRECTOR` ou `ADMIN` | Criação de item de catálogo (+ indexação assíncrona se habilitada) |
| `POST` | `/api/catalog/embeddings/reindex` | `IT_DIRECTOR` ou `ADMIN` | Backfill manual idempotente de embeddings `pgvector` |
| `POST` | `/api/catalog/inclusion-requests` | JWT autenticado | Solicitação estruturada de inclusão de item fora do catálogo |
| `GET` | `/api/catalog/inclusion-requests` | JWT autenticado | Próprias solicitações (`IT_DIRECTOR`/`ADMIN` veem fila global) |
| `POST` | `/api/catalog/inclusion-requests/{id}/triage` | `IT_DIRECTOR` ou `ADMIN` | Triagem `APPROVED`/`REJECTED` com lock pessimista (`FOR UPDATE`) |
| `GET` | `/api/suppliers?q=&status=` | JWT autenticado | Lookup somente leitura de fornecedores e status InfoSec |
| `POST` | `/api/suppliers` | `IT_DIRECTOR` ou `ADMIN` | Criação de fornecedor |
| `PATCH` | `/api/suppliers/{id}` | `IT_DIRECTOR` ou `ADMIN` | Atualização de nome, status e conformidade InfoSec/DPA |
| `GET` | `/api/suppliers/{id}/quotes` | JWT autenticado | Cotações do fornecedor (com `annualTcv` e `infosecEligible`) |
| `POST` | `/api/suppliers/{id}/quotes` | `IT_DIRECTOR` ou `ADMIN` | Cadastro de cotação |
| `PATCH` | `/api/suppliers/{id}/quotes/{quoteId}` | `IT_DIRECTOR` ou `ADMIN` | Atualização de preço unitário e prazo de entrega |
| `GET` | `/api/audit` / `/api/audit/orders/{orderId}` | JWT autenticado | Histórico imutável de auditoria com tokens e custo USD |
| `GET` | `/actuator/health` (`/liveness`, `/readiness`) | Público | Health check e probes Kubernetes |
| `GET` | `/actuator/prometheus` / `/actuator/info` | `OPS` ou `ADMIN` | Métricas Prometheus e metadados da aplicação |

Erros REST seguem **RFC 7807 (`ProblemDetail`)**: `400`, `401`, `403`, `404`, `409` e `422` (com propriedade `ruleTriggered`). Em SSE, falhas após o início do stream chegam em `event: error` com `status`, `error`, `message`, `ruleTriggered`, `traceId` e `spanId`.

---

## Como Executar Localmente

### 1. Pré-requisitos
- Java 25
- Maven 3.9+
- Docker & Docker Compose (`pgvector/pgvector:pg17`)
- Node.js 22+ (apenas para Biome e Playwright E2E)
- Chave de API da DeepSeek (apenas para `/api/agent/orders*` e evals)

### 2. Variáveis de Ambiente
```bash
# LLM (obrigatório apenas para /api/agent/orders* e evals)
export DEEPSEEK_API_KEY="sk-..."
export DEEPSEEK_BASE_URL="https://api.deepseek.com"
export DEEPSEEK_MODEL="deepseek-chat"

# Segurança JWT (configure jwk-set-uri, issuer-uri ou secret HS256 >= 32 bytes; sem nenhum, gera chave efêmera)
export JWT_JWK_SET_URI=""
export JWT_ISSUER_URI=""
export JWT_SECRET=""

# Login Federado OAuth2 (GitHub / Google) e Cookie de Sessão HttpOnly
# Callbacks: http://localhost:8080/login/oauth2/code/github e /login/oauth2/code/google
# (ou porta local customizada, ex.: 8088; use AUTH_COOKIE_SECURE=true em HTTPS/produção)
export AUTH_COOKIE_SECURE="false"
export AUTH_SESSION_TTL="PT1H"
export GITHUB_CLIENT_ID=""
export GITHUB_CLIENT_SECRET=""
export GOOGLE_CLIENT_ID=""
export GOOGLE_CLIENT_SECRET=""

# SSE, Budget Hold, Conversas e Idempotência (valores padrão do application.yml)
export AGENT_STREAM_TIMEOUT="PT60S"
export AGENT_STREAM_MAX_CONCURRENT="32"
export BUDGET_HOLD_SWEEP_ENABLED="true"
export BUDGET_HOLD_TTL="PT24H"
export BUDGET_HOLD_SWEEP_INTERVAL="PT5M"
export BUDGET_HOLD_BATCH_SIZE="50"
export CONVERSATION_CLEANUP_ENABLED="true"
export CONVERSATION_TTL="P30D"
export CONVERSATION_PURGE_GRACE_PERIOD="P7D"
export IDEMPOTENCY_TTL="P37D"

# Embeddings pgvector (opcional; desabilitado por padrão)
export CATALOG_EMBEDDINGS_ENABLED="false"
export CATALOG_EMBEDDINGS_SEND_DIMENSIONS="true"

# OpenTelemetry (opcional)
export OTEL_SAMPLING_PROBABILITY="1.0"
export OTEL_EXPORTER_OTLP_ENABLED="false"
export OTEL_EXPORTER_OTLP_ENDPOINT="http://localhost:4318/v1/traces"
```

### 3. Subir PostgreSQL 17 (`pgvector`) e a Aplicação
```bash
docker compose up -d --wait
mvn spring-boot:run
```

A interface web fica disponível em `http://localhost:8080/`.

---

## Estratégia de Testes e Quality Gates

O repositório segue **TDD rigoroso** em 3 camadas (unitários, integração/E2E com PostgreSQL `pgvector` real e evals de IA), detalhadas em [.agents/rules/testing-strategy.md](.agents/rules/testing-strategy.md):

```bash
# Quality gates completos do backend sem custo de LLM (CI: job verify)
mvn verify -DexcludedGroups=eval

# Formatar código Java
mvn spotless:apply

# Lint e formatação do front-end com Biome (CI: job frontend-lint)
cd e2e && npm run lint
cd e2e && npm run format

# Testes E2E de UI com Playwright (execução local)
cd e2e && npx playwright test

# Mutation testing sob demanda (profile opcional)
mvn test-compile pitest:mutationCoverage -Pmutation-testing

# Evals com LLM (requer DEEPSEEK_API_KEY; 26 casos no golden dataset)
set -a && source .env && set +a && mvn test -Dgroups=eval
```

**Status atual verificado:**
- **CI backend (`CI/verify` em `main` / PR #120):** `491/491` testes passando (`0` falhas, `0` erros, `0` skipped) — Spotless, ArchUnit (`15/15`), `OpenApiContractTest` (`29` operações), SpotBugs + FindSecBugs (`0` bugs), SpotBugs `PERFORMANCE` (`threshold=Low`, `0` bugs) e JaCoCo verdes.
- **Playwright local:** `49/49` testes E2E passando.
- **Biome (`CI/frontend-lint`):** `0` erros em `src/main/resources/static/` e `e2e/tests/` (com `linter.rules.performance` ativo).
- **Evals LLM (`golden-dataset.json` — `26` casos):** **`25/26` (`96,2%`)** — `normal` `100%` (`5/5`), `ambiguo` `83,3%` (`5/6`), `borda` `100%` (`5/5`), `adversarial` `100%` (`6/6`), `consulta` `100%` (`4/4`).

> **Nota operacional (SSO federado):** novos logins via GitHub/Google são provisionados automaticamente em `federated_users` com `department_id = 'TI'` e `roles_csv = 'ROLE_EMPLOYEE'`. Para conceder `ROLE_IT_MANAGER`, `ROLE_IT_DIRECTOR`, `ROLE_ADMIN` ou `ROLE_OPS` (ou desativar com `active = false`), atualize diretamente o registro em `federated_users` — alterações refletem imediatamente nas requisições seguintes.

---

## Documentação Complementar
- Índice da documentação: [docs/README.md](docs/README.md)
- Regras de negócio vigentes (`V1..V16`): [docs/product/business-rules.md](docs/product/business-rules.md)
- ADRs: [ADR-0001](docs/adr/0001-minimalist-frontend-stack.md) · [ADR-0002](docs/adr/0002-backend-stack-and-architecture.md) · [ADR-0003](docs/adr/0003-conversational-multi-turn-and-query-mode.md) · [ADR-0004](docs/adr/0004-deterministic-lexical-catalog-search.md) · [ADR-0005](docs/adr/0005-department-scope-guard-and-beneficiary-team.md) · [ADR-0006](docs/adr/0006-guided-chat-ui-and-progressive-feedback.md) · [ADR-0007](docs/adr/0007-authenticated-step-event-streaming.md)
- Regras do agente e invariantes: [AGENTS.md](AGENTS.md)
- Padrões de código backend: [.agents/rules/code-standards.md](.agents/rules/code-standards.md)
- Padrões de front-end: [.agents/rules/frontend-standards.md](.agents/rules/frontend-standards.md)
- Estratégia de testes: [.agents/rules/testing-strategy.md](.agents/rules/testing-strategy.md)
- Fluxo de entrega `PROCU-*`: [.agents/rules/procu-workflow.md](.agents/rules/procu-workflow.md)
