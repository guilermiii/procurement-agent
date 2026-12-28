# IT Procurement Agent

Agente de compras corporativas do departamento de **TI** construído sob o padrão ***Thin Agent / Fat Platform***: a IA interpreta pedidos em linguagem natural e conduz a triagem conversacional, enquanto **regras financeiras, patrimoniais, de segurança, de autenticação e de auditoria 100% determinísticas** vivem no backend Java com PostgreSQL 17.

> **Princípio central:** *O LLM propõe; o motor determinístico dispõe.* O modelo nunca decide `totalAmount`, `idempotencyKey`, `requester`, `department`, `approverRole` ou status transacional final.

---

## Stack Técnica

- **Java 25** · **Spring Boot 3.4.5** · **Maven**
- **Spring AI 1.0.0** (DeepSeek via API compatível com OpenAI, `temperature: 0.0`)
- **Spring Security OAuth2 Resource Server** (JWT *stateless* via `JWK Set URI`, `Issuer URI` ou `HS256`)
- **PostgreSQL 17** (Docker Compose) + **Flyway** (`V1..V10`, `ddl-auto: validate`)
- **Observabilidade:** Spring Boot Actuator (`/actuator/health/**`, `/actuator/prometheus`, `/actuator/info`) · Micrometer Prometheus · OpenTelemetry OTLP · MDC (`traceId`/`spanId`)
- **Front-end minimalista ([ADR-0001](docs/adr/0001-minimalist-frontend-stack.md)):** HTML5 + CSS3 + Vanilla JS ES Modules (`src/main/resources/static/`) servido diretamente pelo Spring Boot (sem bundler em runtime)
- **Qualidade & Testes:** JUnit 5 · Mockito · Testcontainers (`postgres:17-alpine`) · ArchUnit · Spotless · SpotBugs + FindSecBugs · JaCoCo · PIT (opcional) · Biome · Playwright E2E
- **Padrões de código:** sem Lombok (`record` para DTOs), configuração em YAML (`application.yml`), SLF4J

---

## Arquitetura

```mermaid
flowchart TD
    UI(["Front-end Web (static/)"]) -->|"Bearer JWT"| Sec["SecurityFilterChain (OAuth2 Resource Server)"]
    User(["Solicitante / API"]) -->|"POST /api/agent/orders ou /api/orders"| Sec
    Sec -->|"401/403 ProblemDetail"| Denied["Rejeição Stateless"]
    Sec -->|"sub, department_id, roles"| AgentCtrl["AgentController"]
    Sec -->|"sub, department_id, roles"| OrderCtrl["OrderController"]
    Sec -->|"IT_MANAGER / IT_DIRECTOR"| ApprovalCtrl["ApprovalController"]
    Sec -->|"GET autenticado / POST,PATCH IT_DIRECTOR ou ADMIN"| MasterCtrl["CatalogController / SupplierController"]

    AgentCtrl --> Agent["ProcurementAgent (Spring AI + ToolContext)"]
    Agent --> T1["checkInternalInventoryAndCatalog"]
    Agent --> T2["listQuotesForItem (InfoSec UTC)"]
    Agent --> T3["getDepartmentBudgets (CAPEX/OPEX)"]
    Agent -->|"Max 1x submitPurchaseOrder"| OrderSvc["OrderService (@Transactional)"]
    OrderCtrl --> OrderSvc
    ApprovalCtrl --> OrderSvc

    OrderSvc --> P1["Fase 1: Depto TI, Shadow IT & Estoque/Pool SaaS"]
    P1 --> P2["Fase 2: Fornecedor, >=3 Cotações, InfoSec, SLA & TCV"]
    P2 --> Locks["pg_advisory_xact_lock(requester) → Budget FOR UPDATE"]
    Locks --> DoA["Alçada Multinível + Anti-Split 24h + Budget Hold (TTL)"]
    DoA --> TTL["BudgetHoldExpirationJob (@Scheduled, FOR UPDATE SKIP LOCKED)"]
    DoA --> HITL(["Aprovador Humano: POST /api/approvals/{id}/decision"])
```

### Estrutura de Pacotes
- `controller/` — Endpoints REST (`AgentController`, `OrderController`, `ApprovalController`, `BudgetController`, `InventoryController`, `CatalogController`, `SupplierController`, `AuditController`, `GlobalExceptionHandler`)
- `dto/` — Contratos de entrada/saída (`record` + Bean Validation)
- `service/` — Regras determinísticas (`PolicyService`), orquestração transacional (`OrderService`), expiração TTL (`BudgetHoldExpirationJob`), lookup (`CatalogLookupService`), gestão RBAC de cadastros (`MasterDataAdminService`), idempotência (`IdempotencyService`) e auditoria (`AuditService`)
- `security/` — `SecurityConfig` (OAuth2 Resource Server *stateless* + RBAC + `ProblemDetail`) e `JwtClaimExtractor`
- `observability/` — `ProcurementMetrics` (contadores Micrometer/Prometheus)
- `agent/` e `agent/tools/` — `ProcurementAgent`, `CostTracker` e `ProcurementTools` (blindagem via `ToolContext` e fallbacks determinísticos para Shadow IT e estoque/pool SaaS)
- `model/` e `repository/` — Entidades JPA e repositórios Spring Data
- `config/` — `ClockConfig` (relógio canônico em UTC)
- `src/main/resources/prompts/` — System prompt externo (`procurement-system.md`)
- `src/main/resources/static/` — Interface web minimalista (5 views: Pedidos, Aprovações *Master-Detail*, Orçamento & Estoque, Fornecedores & Catálogo e Auditoria; `api.js`, `app.js`, `domain.js`, `views.js`, `styles.css`)
- `src/main/resources/db/migration/` — Migrations Flyway imutáveis (`V1`–`V10`)

---

## Capacidades Implementadas

| Área | Destaques Técnicos |
| :--- | :--- |
| **Fundação Determinística** | `Clock` UTC, catálogo tipado (`catalog_items`), pipeline bifásico, cálculo de TCV (`MONTHLY * 12`), SLA/melhor cotação determinística, idempotência `SHA-256` na entrada do agente e da API direta, `ToolContext` com guard de chamada única. |
| **Orçamentos `CAPEX`/`OPEX` & *Budget Hold*** | Buckets independentes (`TI/CAPEX` R\$ 50.000,00 e `TI/OPEX` R\$ 20.000,00), reserva transacional (`RESERVED`) e ordem canônica de locks (`FOR NO KEY UPDATE` / `FOR UPDATE SKIP LOCKED` → `Budget FOR UPDATE`). |
| **TTL de *Budget Hold* (`V10`)** | `hold_expires_at` (`PT24H` default) + `BudgetHoldExpirationJob` (`@Scheduled`, `FOR UPDATE SKIP LOCKED`) liberando reserva automaticamente (`BUDGET_HOLD_EXPIRED`) e impedindo decisão humana em holds vencidos (`409 Conflict`). |
| **Alçada Multinível & *SoD*** | Auto-aprovação até R\$ 500,00 (`qty == 1`); `IT_MANAGER` (R\$ 500,01–5.000,00 ou `qty > 1`); `IT_DIRECTOR` (R\$ 5.000,01–25.000,00); rejeição `> R\$ 25.000,00`. Violação de *SoD* ou cargo grava `APPROVAL_DENIED` (`noRollbackFor`) e retorna HTTP `422`. |
| ***Anti-Split PO* (Janela 24h)** | `pg_advisory_xact_lock(hashtext(LOWER(TRIM(requester))))` + soma móvel de 24h na escada monotônica (`> 500 → IT_MANAGER`, `> 5.000 → IT_DIRECTOR`, `> 25.000 → REJECTED`). |
| **Estoque Interno & *Shadow IT*** | Bloqueio de ferramentas não homologadas (`SHADOW_IT_UNSANCTIONED_TOOL`) com alternativas e deduplicação por `SUM(available_quantity)` em `HARDWARE_STOCK` / `SAAS_LICENSE_POOL`. |
| **Gate InfoSec / SOC 2 / LGPD** | Validação em UTC (`infosec_certified`, `infosec_expires_at`, `dpa_signed`) para `SAAS`/`CLOUD`/`SERVICE` com dados `CONFIDENTIAL`/`RESTRICTED_PII`. |
| **Autenticação OAuth2/JWT & RBAC** | API *stateless* (`401`/`403` em `ProblemDetail`); `requester`, `department`, `approver` e `approverRole` vinculados exclusivamente às claims JWT (`sub`, `department_id`, `roles`/`scope`/`scp`). |
| **Cadastros Mestres (Lookup & Admin)** | Consulta de catálogo/fornecedores (`GET`) autenticada e gestão de fornecedores, itens de catálogo e cotações (`POST`/`PATCH`) restrita a `IT_DIRECTOR`/`ADMIN` com TCV anual e elegibilidade InfoSec calculados no backend. |
| **Observabilidade** | Probes públicos (`/actuator/health/**`), métricas Prometheus protegidas (`/actuator/prometheus`: `procurement.orders.created`, `procurement.orders.rejected`, `procurement.budget_holds.expired`, `procurement.approvals.decisions`, `procurement.agent.llm.tokens`, `procurement.agent.llm.cost_usd`) e tracing OpenTelemetry OTLP com `traceId`/`spanId` no MDC. |
| **Front-end Minimalista** | Sessão JWT via modal (apenas UX), dicionário PT-BR (`domain.js`), intake unificado (Assistente IA + Pedido Estruturado com autocomplete), Inbox de Aprovações *Master-Detail* com countdown TTL e aviso de SoD, painel CAPEX/OPEX, auditoria explicável com deep-link e tela administrativa de Fornecedores & Catálogo. |

---

## Endpoints REST e Observabilidade

| Método | Rota | Autenticação / Role | Descrição |
| :--- | :--- | :--- | :--- |
| `POST` | `/api/agent/orders` | JWT autenticado + `Idempotency-Key` | Intake conversacional via IA |
| `POST` | `/api/orders` | JWT autenticado + `Idempotency-Key` | Criação determinística direta sem LLM |
| `GET` | `/api/orders` / `/api/orders/{id}` | JWT autenticado | Consulta de pedidos (inclui `holdExpiresAt`) |
| `POST` | `/api/approvals/{orderId}/decision` | `IT_MANAGER` ou `IT_DIRECTOR` | Aprovação/rejeição humana (*HITL* com *SoD*, cargo e guarda TTL) |
| `GET` | `/api/budgets?department=TI` | JWT autenticado | Saldos `CAPEX` e `OPEX` (`total`, `reserved`, `spent`, `available`) |
| `GET` | `/api/inventory` | JWT autenticado | Lotes de estoque interno e pool de licenças SaaS |
| `GET` | `/api/catalog?q=` | JWT autenticado | Lookup somente leitura do catálogo com estoque e contagem de cotações |
| `POST` | `/api/catalog` | `IT_DIRECTOR` ou `ADMIN` | Criação de item de catálogo |
| `GET` | `/api/suppliers?q=&status=` | JWT autenticado | Lookup somente leitura de fornecedores e status InfoSec |
| `POST` | `/api/suppliers` | `IT_DIRECTOR` ou `ADMIN` | Criação de fornecedor |
| `PATCH` | `/api/suppliers/{id}` | `IT_DIRECTOR` ou `ADMIN` | Atualização de nome, status e conformidade InfoSec/DPA |
| `GET` | `/api/suppliers/{id}/quotes` | JWT autenticado | Cotações do fornecedor (com `annualTcv` e `infosecEligible`) |
| `POST` | `/api/suppliers/{id}/quotes` | `IT_DIRECTOR` ou `ADMIN` | Cadastro de cotação |
| `PATCH` | `/api/suppliers/{id}/quotes/{quoteId}` | `IT_DIRECTOR` ou `ADMIN` | Atualização de preço unitário e prazo de entrega |
| `GET` | `/api/audit` / `/api/audit/orders/{orderId}` | JWT autenticado | Histórico imutável de auditoria com tokens e custo USD |
| `GET` | `/actuator/health` (`/liveness`, `/readiness`) | Público | Health check e probes Kubernetes |
| `GET` | `/actuator/prometheus` / `/actuator/info` | `OPS` ou `ADMIN` | Métricas Prometheus e metadados da aplicação |

Erros seguem **RFC 7807 (`ProblemDetail`)**: `400`, `401`, `403`, `404`, `409` e `422` (com propriedade `ruleTriggered`).

---

## Como Executar Localmente

### 1. Pré-requisitos
- Java 25
- Maven 3.9+
- Docker & Docker Compose
- Node.js 22+ (apenas para Biome e Playwright E2E)
- Chave de API da DeepSeek (apenas para `/api/agent/orders` e evals)

### 2. Variáveis de Ambiente
```bash
# LLM (obrigatório apenas para /api/agent/orders e evals)
export DEEPSEEK_API_KEY="sk-..."
export DEEPSEEK_BASE_URL="https://api.deepseek.com"
export DEEPSEEK_MODEL="deepseek-chat"

# Segurança JWT (configure jwk-set-uri, issuer-uri ou secret HS256; sem nenhum, gera chave efêmera)
export JWT_JWK_SET_URI=""
export JWT_ISSUER_URI=""
export JWT_SECRET=""

# Budget Hold TTL (valores padrão do application.yml)
export BUDGET_HOLD_SWEEP_ENABLED="true"
export BUDGET_HOLD_TTL="PT24H"
export BUDGET_HOLD_SWEEP_INTERVAL="PT5M"
export BUDGET_HOLD_BATCH_SIZE="50"

# OpenTelemetry (opcional)
export OTEL_SAMPLING_PROBABILITY="1.0"
export OTEL_EXPORTER_OTLP_ENABLED="false"
export OTEL_EXPORTER_OTLP_ENDPOINT="http://localhost:4318/v1/traces"
```

### 3. Subir PostgreSQL 17 e a Aplicação
```bash
docker compose up -d --wait
mvn spring-boot:run
```

A interface web fica disponível em `http://localhost:8080/`.

---

## Estratégia de Testes e Quality Gates

O repositório segue **TDD rigoroso** em 3 camadas (unitários, integração/E2E com PostgreSQL real e evals de IA), detalhadas em [.agents/rules/testing-strategy.md](.agents/rules/testing-strategy.md):

```bash
# Quality gates completos do backend sem custo de LLM (CI: job verify)
# Executa testes unitários + Testcontainers PG 17, ArchUnit, Spotless, SpotBugs+FindSecBugs e JaCoCo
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

# Evals com LLM (requer DEEPSEEK_API_KEY; 19 casos no golden dataset)
set -a && source .env && set +a && mvn test -Dgroups=eval
```

**Status atual (último relatório Surefire em `target/surefire-reports/`):** `106/106` testes passando em `23` suítes (`73` unitários + `25` integração/E2E com PostgreSQL 17 via Testcontainers + `7` ArchUnit + `1` smoke test de assets estáticos, `0` falhas, `0` skipped). Golden dataset atual: `19` casos (`5` normal, `5` borda, `5` adversarial, `4` ambíguo).

---

## Documentação Complementar
- Índice da documentação: [docs/README.md](docs/README.md)
- Regras de negócio vigentes: [docs/product/business-rules.md](docs/product/business-rules.md)
- ADR-0001 (Front-end minimalista): [docs/adr/0001-minimalist-frontend-stack.md](docs/adr/0001-minimalist-frontend-stack.md)
- ADR-0002 (Stack e arquitetura do backend): [docs/adr/0002-backend-stack-and-architecture.md](docs/adr/0002-backend-stack-and-architecture.md)
- Especificação histórica V2: `docs/specs/it-procurement-spec.md` *(artefato local em `docs/specs/`, ignorado no Git)*
- Regras do agente e invariantes: [AGENTS.md](AGENTS.md)
- Padrões de código backend: [.agents/rules/code-standards.md](.agents/rules/code-standards.md)
- Padrões de front-end: [.agents/rules/frontend-standards.md](.agents/rules/frontend-standards.md)
- Estratégia de testes: [.agents/rules/testing-strategy.md](.agents/rules/testing-strategy.md)
- Fluxo de entrega `PROCU-*`: [.agents/rules/procu-workflow.md](.agents/rules/procu-workflow.md)
