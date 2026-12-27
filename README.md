# IT Procurement Agent

Agente de compras corporativas do departamento de **TI** construído sob o padrão ***Thin Agent / Fat Platform***: a IA interpreta pedidos em linguagem natural e conduz a triagem conversacional, enquanto **regras financeiras, patrimoniais, de segurança e de auditoria 100% determinísticas** vivem no backend Java com PostgreSQL 17.

> **Princípio central:** *O LLM propõe; o motor determinístico dispõe.* O modelo nunca decide `totalAmount`, `idempotencyKey`, `requester` ou status transacional final.

---

## Stack Técnica

- **Java 25** · **Spring Boot 3.4.5** · **Maven**
- **Spring AI 1.0.0** (DeepSeek via API compatível com OpenAI)
- **PostgreSQL 17** (Docker Compose) + **Flyway** (`V1..V9`, `ddl-auto: validate`)
- **Testcontainers (PostgreSQL 17)** · **JUnit 5** · **Mockito**
- **Sem Lombok** (`record` e getters/setters explícitos) · **Configuração em YAML** · **SLF4J**

---

## Arquitetura

```mermaid
flowchart TD
    User(["Solicitante de TI"]) -->|"POST /api/agent/orders (Idempotency-Key)"| AgentCtrl["AgentController"]
    API(["Integração / API Direta"]) -->|"POST /api/orders (Idempotency-Key)"| OrderCtrl["OrderController"]

    AgentCtrl --> Agent["ProcurementAgent (Spring AI + ToolContext)"]
    Agent --> T1["checkInternalInventoryAndCatalog"]
    Agent --> T2["listQuotesForItem (InfoSec UTC)"]
    Agent --> T3["getDepartmentBudgets (CAPEX/OPEX)"]
    Agent -->|"Max 1x submitPurchaseOrder"| OrderSvc["OrderService (@Transactional)"]
    OrderCtrl --> OrderSvc

    OrderSvc --> P1["Fase 1: Depto TI, Shadow IT & Estoque/Pool SaaS"]
    P1 --> P2["Fase 2: Fornecedor, >=3 Cotações, InfoSec, SLA & TCV"]
    P2 --> Locks["pg_advisory_xact_lock(requester) → Budget FOR UPDATE"]
    Locks --> DoA["Alçada Multinível + Anti-Split 24h + Budget Hold"]
    DoA --> HITL(["Aprovador Humano: POST /api/approvals/{id}/decision"])
```

### Estrutura de Pacotes
- `controller/` — Endpoints REST (`AgentController`, `OrderController`, `ApprovalController`, `BudgetController`, `InventoryController`, `AuditController`, `GlobalExceptionHandler`)
- `dto/` — Contratos de entrada/saída (`record`)
- `service/` — Regras determinísticas (`PolicyService`), orquestração transacional (`OrderService`), idempotência (`IdempotencyService`) e auditoria (`AuditService`)
- `agent/` e `agent/tools/` — `ProcurementAgent`, `CostTracker` e `ProcurementTools` (blindagem via `ToolContext`)
- `model/` e `repository/` — Entidades JPA e repositórios Spring Data
- `config/` — `ClockConfig` (relógio canônico em UTC)
- `src/main/resources/prompts/` — System prompt externo (`procurement-system.md`)
- `src/main/resources/db/migration/` — Migrations Flyway imutáveis (`V1`–`V9`)

---

## Regras de Governança Implementadas (V2)

| Slice | Feature | Destaque Técnico |
| :--- | :--- | :--- |
| **1** | Fundação Blindada | `Clock` UTC, catálogo tipado (`catalog_items`), pipeline bifásico, cálculo de TCV (`MONTHLY * 12`), SLA/melhor cotação determinística, idempotência na entrada do agente e `ToolContext` com guard de chamada única. |
| **2** | Orçamentos `CAPEX`/`OPEX` & *Budget Hold* | Buckets independentes (`TI/CAPEX` R$ 50.000,00 e `TI/OPEX` R$ 20.000,00), reserva transacional (`RESERVED`) e lock ordenado acíclico (`FOR NO KEY UPDATE` → `FOR UPDATE`). |
| **3** | Alçada Multinível & *SoD* | Auto-aprovação até R$ 500,00 (`qty == 1`); `IT_MANAGER` (R$ 500,01–5.000,00 ou `qty > 1`); `IT_DIRECTOR` (R$ 5.000,01–25.000,00); rejeição `> R$ 25.000,00`. Violação de *SoD* ou cargo grava `APPROVAL_DENIED` (`noRollbackFor`) e retorna HTTP `422`. |
| **4** | *Anti-Split PO* (Janela 24h) | `pg_advisory_xact_lock(hashtext(LOWER(TRIM(requester))))` + soma móvel de 24h na escada monotônica (`> 500 → IT_MANAGER`, `> 5.000 → IT_DIRECTOR`, `> 25.000 → REJECTED`). |
| **5** | Estoque Interno & *Shadow IT* | Bloqueio de ferramentas não homologadas (`SHADOW_IT_UNSANCTIONED_TOOL`) com alternativas e deduplicação por `SUM(available_quantity)` em `HARDWARE_STOCK` / `SAAS_LICENSE_POOL`. |
| **6** | Gate InfoSec / SOC 2 / LGPD | Validação em UTC (`infosec_certified`, `infosec_expires_at`, `dpa_signed`) para `SAAS`/`CLOUD`/`SERVICE` com dados `CONFIDENTIAL`/`RESTRICTED_PII`. |

---

## Endpoints REST

| Método | Rota | Descrição |
| :--- | :--- | :--- |
| `POST` | `/api/agent/orders` | Intake conversacional via IA (`Idempotency-Key` obrigatório) |
| `POST` | `/api/orders` | Criação determinística direta sem LLM (`Idempotency-Key` obrigatório) |
| `GET` | `/api/orders` / `/api/orders/{id}` | Consulta de pedidos |
| `POST` | `/api/approvals/{orderId}/decision` | Aprovação/rejeição humana (*HITL* com *SoD*, cargo e idempotência) |
| `GET` | `/api/budgets?department=TI` | Saldos `CAPEX` e `OPEX` (`total`, `reserved`, `spent`, `available`) |
| `GET` | `/api/inventory` | Lotes de estoque interno e pool de licenças SaaS |
| `GET` | `/api/audit` / `/api/audit/orders/{orderId}` | Histórico imutável de auditoria com tokens e custo USD |

Erros seguem **RFC 7807 (`ProblemDetail`)**: `400`, `404`, `409` e `422`.

---

## Como Executar Localmente

### 1. Pré-requisitos
- Java 25
- Maven 3.9+
- Docker & Docker Compose
- Chave de API da DeepSeek (apenas para `/api/agent/orders` e evals)

### 2. Variáveis de Ambiente
```bash
export DEEPSEEK_API_KEY="sk-..."
export DEEPSEEK_BASE_URL="https://api.deepseek.com"
export DEEPSEEK_MODEL="deepseek-chat"
```

### 3. Subir PostgreSQL 17 e a Aplicação
```bash
docker compose up -d --wait
mvn spring-boot:run
```

---

## Estratégia de Testes (TDD Rigoroso)

O repositório segue **3 camadas de teste** (unitários, E2E com PostgreSQL real e evals de IA), detalhadas em `.agents/rules/testing-strategy.md`:

```bash
# Testes unitários + E2E (PostgreSQL 17 via Testcontainers, custo zero de LLM)
mvn test -DexcludedGroups=eval

# Evals com LLM (requer DEEPSEEK_API_KEY)
set -a && source .env && set +a && mvn test -Dgroups=eval
```

**Status atual:** `35/35` testes passando (`30` unitários + `5` E2E com PostgreSQL 17 via Testcontainers, `0` falhas, `0` skipped).

---

## Documentação Complementar
- Especificação V2 completa: [docs/it-procurement-spec.md](docs/it-procurement-spec.md)
- Regras do agente e fluxo TDD/PR: [AGENTS.md](AGENTS.md)
- Estratégia de testes: [.agents/rules/testing-strategy.md](.agents/rules/testing-strategy.md)
