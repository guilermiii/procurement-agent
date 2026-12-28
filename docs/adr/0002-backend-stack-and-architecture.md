# ADR-0002: Stack e Arquitetura do Backend (Retrospectivo / As-Built)

- **Status:** Accepted *(Retrospectivo — documenta a arquitetura já implementada)*
- **Data:** 2026-12-28
- **Escopo:** Backend REST, Persistência, Segurança, Orquestração de IA e Observabilidade
- **Referências:** [AGENTS.md](../../AGENTS.md), [ADR-0001](0001-minimalist-frontend-stack.md), [pom.xml](../../pom.xml), [application.yml](../../src/main/resources/application.yml)

---

## 1. Contexto

O **Procurement Agent** já está implementado e em evolução com os seguintes requisitos estruturais:
- **Regras de negócio determinísticas e auditáveis** para dinheiro, alçadas multinível, Segregação de Funções (SoD), conformidade InfoSec/LGPD, orçamento CAPEX/OPEX e *idempotency keys*.
- **Orquestração de agente de IA** com *tool calling* onde o modelo **nunca** é fonte de verdade para identidade, valores financeiros ou status transacional.
- **Concorrência segura** no banco relacional (evitar *double-spend*, *deadlocks* e duplo estorno de *Budget Hold*).
- **Testabilidade rigorosa e custo zero no CI** (unitários + E2E com PostgreSQL real sem chamar LLM em PRs).

Este ADR registra **retrospectivamente** as decisões já implementadas no backend (nenhuma alteração de código decorre deste documento), preservando o histórico de *trade-offs* para futuras evoluções.

---

## 2. Fatores de Decisão (Decision Drivers)

1. **Consistência transacional e financeira:** precisão decimal (`BigDecimal` / `NUMERIC(14,2)`), transações ACID e controle explícito de locks no banco.
2. **Fronteira segura para IA (*untrusted LLM*):** capacidade de isolar prompts e *tool calling* da camada de domínio determinística.
3. **Simplicidade operacional:** monólito modular em um único JAR/container, sem serviços auxiliares de agendamento ou mensageria desnecessários.
4. **Segurança padronizada:** autenticação *stateless* via OAuth2/JWT sem manter banco de usuários próprio.
5. **Reprodutibilidade de testes:** subir PostgreSQL real em testes de integração e isolar *evals* com LLM em grupo separado.

---

## 3. Opções Consideradas (Trade-offs da Stack)

| Critério | **Opção A (Adotada): Java 25 + Spring Boot 3.4.5 + Spring AI 1.0.0** | Opção B: Python + FastAPI + LangGraph | Opção C: Node.js/TS + NestJS + AI SDK | Opção D: Go + Gin |
| :--- | :--- | :--- | :--- | :--- |
| **Precisão financeira / ACID** | Excelente (`BigDecimal`, JPA/Hibernate, `@Transactional`, `Clock` injetável) | Boa (exige disciplina extra com `Decimal`/SQLAlchemy) | Média (`number` IEEE-754 exige libs externas p/ dinheiro) | Boa (exige boilerplate de tx/decimal) |
| **Ecossistema Enterprise / Segurança** | Excelente (Spring Security OAuth2 Resource Server, Actuator, Micrometer/OTel) | Bom, mas mais fragmentado | Bom, com muitas libs de terceiros | Bom, mais manual |
| **Ecossistema de Agentes IA** | Bom (Spring AI OpenAI-compatible + `@Tool`) | Líder (maior maturidade em evals/agentes) | Bom (evolução rápida) | Menor |
| **Concorrência & Locking no PG** | Nativo e maduro (JDBC/JPA + queries nativas `FOR UPDATE SKIP LOCKED`) | Bom | Bom | Excelente |
| **Tempo de startup / Memória** | Médio/Alto (JVM — aceitável p/ API stateful corporativa) | Baixo/Médio | Baixo/Médio | Muito baixo |
| **Ergonomia de manutenção** | Alta tipagem estática, sem Lombok (`record` + getters/setters explícitos) | Rápida prototipagem, tipagem opcional | Boa (TypeScript) | Simples, mais verbosa em domínio |

---

## 4. Decisões Implementadas

### 4.1 Linguagem, Framework e Estilo
- **Java 25 + Spring Boot 3.4.5 + Maven** em arquitetura em camadas (`controller/` → `service/` → `repository/` → `model/`, com `dto/` em `record` e `agent/` + `agent/tools/` isolados).
- **Sem Lombok** (uso de `record` para DTOs e getters/setters explícitos nas entidades JPA) para reduzir dependências mágicas de compilação e facilitar leitura/manutenção.
- **Configuração em YAML** (`application.yml`), nunca `.properties`.
- **Logging estruturado via SLF4J** (com `traceId`/`spanId` via MDC), sem `System.out.println`.

### 4.2 Persistência, Migrations e Concorrência
- **PostgreSQL 17** com **Flyway** (`ddl-auto: validate`) — migrations imutáveis (`V1..V10`); toda evolução entra como nova migration `Vn+1`.
- **Ordem canônica de locks** para eliminar deadlocks: `purchase_orders` (`FOR NO KEY UPDATE` / `FOR UPDATE SKIP LOCKED`) → `budgets` (`PESSIMISTIC_WRITE`), mais `pg_advisory_xact_lock` para anti-split 24h por solicitante.
- **Expiração de *Budget Hold* (TTL)** via `@Scheduled` nativo + `FOR UPDATE SKIP LOCKED`, evitando introduzir ShedLock, Quartz ou Kafka.
- **Relógio injetável (`Clock` UTC)** para testes determinísticos de expiração e validade InfoSec.

### 4.3 Orquestração de IA e Fronteira de Segurança
- **Spring AI 1.0.0 (`spring-ai-starter-model-openai`)** apontando para **DeepSeek** via API OpenAI-compatível (`DEEPSEEK_BASE_URL`, `DEEPSEEK_MODEL`, `DEEPSEEK_API_KEY`, `temperature: 0.0`).
- **System prompt externalizado** em `src/main/resources/prompts/procurement-system.md` (nunca hardcoded em Java).
- **Fronteira *untrusted*:** identidade (`requester`), `Idempotency-Key` e cálculos financeiros **nunca** são expostos como `@ToolParam` ao LLM; toda decisão passa por `PolicyService`/`OrderService` e grava trilha em `audit_logs` com tokens e custo estimado em USD. *(Nota as-built pré-V1: `getDepartmentBudgets` e `submitPurchaseOrder` em `ProcurementTools.java` ainda expõem `@ToolParam department`, com remoção prevista em [ADR-0005](0005-department-scope-guard-and-beneficiary-team.md).)*

### 4.4 Segurança e Observabilidade
- **Spring Security OAuth2 Resource Server** *stateless* (JWT via `JWK Set URI`, `Issuer URI` ou `HS256` em dev/testes), retornando `ProblemDetail` (RFC 7807) em erros `401`, `403`, `404`, `409`, `422` e `400`.
- **RBAC por role do token:** mutações de aprovação (`/api/approvals/**`) exigem `IT_MANAGER` ou `IT_DIRECTOR`; mutações administrativas de cadastros mestres (`POST`/`PATCH` em `/api/suppliers/**` e `/api/catalog/**`) exigem `IT_DIRECTOR` ou `ADMIN` (leituras `GET` abertas a qualquer usuário autenticado); `/actuator/prometheus` e `/actuator/info` exigem `OPS` ou `ADMIN`; apenas probes `/actuator/health/**` e assets estáticos do front-end são públicos.
- **Observabilidade:** Spring Boot Actuator + Micrometer Prometheus + OpenTelemetry OTLP (desativável por env em testes/dev).

### 4.5 Estratégia de Testes e CI
- **Separação de custo zero:** `mvn test -DexcludedGroups=eval` executa testes unitários e E2E com **Testcontainers (`postgres:17-alpine`)** sem chamar LLM.
- **Evals isolados:** `mvn test -Dgroups=eval` executados apenas sob demanda em mudanças de prompt, agente ou regras.

---

## 5. Consequências

### Positivas
- Alta confiabilidade financeira, tipagem estrita e proteção determinística contra alucinações e *prompt injection*.
- Operação simples: um único artefato JAR/container contendo API REST e front-end estático (`ADR-0001`).
- CI rápido, determinístico e de custo zero com PostgreSQL 17 real via Testcontainers.
- Troca de provedor LLM de baixo atrito (qualquer endpoint OpenAI-compatível via variáveis de ambiente).

### Negativas / Trade-offs aceitos
- Maior consumo de memória e startup mais lento que Go/Node (inerente à JVM).
- Verbosidade explícita por não usar Lombok.
- Ecossistema Spring AI 1.0.0 ainda menos extenso que Python/LangGraph para workflows agênticos avançados (ex.: grafos cíclicos complexos ou frameworks de *evals* especializados).
- Ausência de broker/mensageria limita desacoplamento assíncrono pesado (ex.: notificações externas em massa).

---

## 6. Gatilhos para Revisão (Revisit Triggers)

Reavaliar partes desta arquitetura apenas se:
1. **IA / Agentes:** precisarmos de orquestração multi-agente complexa, *streaming* avançado ou *evals* de mercado que justifiquem um serviço auxiliar em Python/LangGraph (mantendo as regras financeiras no Spring Boot).
2. **Provedor LLM:** precisarmos de recursos nativos fora do contrato OpenAI Chat Completions (ex.: *Responses API* ou *batch API* proprietária).
3. **Agendamento / Escala:** o volume de *holds* ou integrações exigir fila durável (SQS/Kafka) ou múltiplas tarefas distribuídas além de `FOR UPDATE SKIP LOCKED`.
4. **Identidade:** surgir necessidade de emitir tokens/gerenciar usuários internamente em vez de delegar a um IdP externo (Keycloak/Cognito/Auth0).
5. **Domínio:** crescimento de múltiplos domínios independentes com times distintos justificar extração de microserviços.
