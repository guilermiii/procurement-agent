# Documentação — Procurement Agent

Mapa central da documentação de produto, arquitetura e especificações técnicas do **Procurement Agent**.

---

## Estrutura de Pastas

```text
docs/
├── README.md        # Este índice
├── adr/             # Architecture Decision Records (decisões e trade-offs duráveis)
├── architecture/    # Modelo de dados, ERD (V1..V16) e ordem de locks
├── prd/             # Product Requirements Documents (problema, KPIs, MoSCoW, jornadas)
├── specs/           # Specs técnicas locais (local-only, ignoradas no .gitignore)
└── product/         # Regras de negócio, catálogo vivo gerado, matrizes, tools, fluxos e glossário
```

---

## 1. Produto e Regras de Negócio (`docs/product/`)

| Documento | Descrição |
| :--- | :--- |
| [business-rules.md](product/business-rules.md) | **Fonte de verdade operacional** das regras determinísticas (`RN-00`..`RN-27`), precedência, locks, *Budget Hold*, RBAC e fronteira do agente. |
| [rule-catalog.md](product/rule-catalog.md) | **Catálogo vivo gerado automaticamente** (`@BusinessRule` / `@BusinessRules` × `RuleCode`, 54 códigos), validado por `BusinessRuleCatalogTest` no CI. |
| [decision-tables.md](product/decision-tables.md) | Tabelas de decisão explícitas (DoA/Anti-Split 24h, TCV/CAPEX/OPEX, InfoSec/LGPD, Estoque Interno, `AgentIntentClassifier` e `DepartmentScopeGuard`). |
| [agent-tools.md](product/agent-tools.md) | Catálogo das **7 `@Tool`s** do agente (`ProcurementTools.java`), separando `@ToolParam` (LLM) de `ToolContext` (backend) e *allowlist* fechada. |
| [flows.md](product/flows.md) | Diagramas de fluxo ponta a ponta (API direta, agente conversacional V1–V3, SSE, preview/confirmação, inclusão no catálogo, aprovação humana HITL, expiração TTL/LGPD e cadastros mestres). |
| [use-cases.md](product/use-cases.md) | Catálogo de casos de uso (`UC-01`..`UC-16`) com atores, pré-condições, fluxos principais/alternativos e regras `RN-*` vinculadas. |
| [personas-and-roles.md](product/personas-and-roles.md) | Personas de produto × roles JWT (`SecurityConfig`), matriz de permissões por endpoint/view e regras de Segregação de Funções (SoD). |
| [glossary.md](product/glossary.md) | Glossário do domínio (CAPEX/OPEX, TCV, DoA, SoD, *Shadow IT*, *Budget Hold*, *Anti-Split 24h*, InfoSec/DPA, `beneficiaryTeam`, `responseMode`). |

---

## 2. Arquitetura e Dados (`docs/architecture/`)

| Documento | Descrição |
| :--- | :--- |
| [data-model.md](architecture/data-model.md) | ERD completo, constraints, índices e ordem canônica de locks do schema `V1..V16` (PostgreSQL 17 + `pgvector`). |

---

## 3. PRDs (`docs/prd/`)

| Documento | Status | Resumo |
| :--- | :--- | :--- |
| [conversational-agent.md](prd/conversational-agent.md) | Approved v1 | Evolução *one-shot* → copiloto conversacional (*multi-turn*, modo consulta sem efeitos colaterais, busca flexível, itens fora do catálogo e chat guiado). |
| [role-based-platform-and-executive-agent.md](prd/role-based-platform-and-executive-agent.md) | Approved v1 | Identidade Opção A (Plataforma com IA Embutida), entrada *Agent-First* + Backoffice sob demanda, RBAC estrito (Operacional vs Gestão), Agente Executivo com autonomia segura e evolução de Estoque, Fornecedores/Catálogo e Auditoria. |
| [frontend-best-practices-evolution.md](prd/frontend-best-practices-evolution.md) | Draft v1 | Evolução de UX, segurança visual de LLM (OWASP LLM01/LLM05, proveniência e recibo executivo), Backoffice *keyboard-first* e APIs nativas *zero-build* (Baseline 2025/2026) alinhada ao ADR-0001 e às Fases 1–3. |

---

## 4. Decisões de Arquitetura (`docs/adr/`)

| ADR | Status | Tema |
| :--- | :--- | :--- |
| [ADR-0001](adr/0001-minimalist-frontend-stack.md) | Accepted | Stack e arquitetura do front-end minimalista (HTML5/CSS3/Vanilla JS sem bundler). |
| [ADR-0002](adr/0002-backend-stack-and-architecture.md) | Accepted | Stack e arquitetura do backend (Java 25, Spring Boot 3.4.5, Spring AI 1.0.0, PG 17). |
| [ADR-0003](adr/0003-conversational-multi-turn-and-query-mode.md) | Accepted | Conversa *multi-turn* persistida (`V11`), separação `QUERY` vs `TRANSACTION` e contrato unificado. |
| [ADR-0004](adr/0004-deterministic-lexical-catalog-search.md) | Accepted | Busca lexical determinística no catálogo (V1) vs busca semântica (`pgvector`, V3). |
| [ADR-0005](adr/0005-department-scope-guard-and-beneficiary-team.md) | Accepted | Separação entre departamento orçamentário, `beneficiary_team` e `DepartmentScopeGuard`. |
| [ADR-0006](adr/0006-guided-chat-ui-and-progressive-feedback.md) | Accepted | Evolução incremental do chat guiado na UI Vanilla (sem SPA nem SSE no V1). |
| [ADR-0007](adr/0007-authenticated-step-event-streaming.md) | Accepted | Streaming autenticado de eventos por etapa via `fetch` SSE (`POST /api/agent/orders/stream`). |

---

## 5. Especificações Técnicas (`docs/specs/` — *local-only*)

> **Nota de versionamento:** `docs/specs/` é ignorado no Git (`.gitignore`) — as especificações técnicas são artefatos locais de apoio à implementação por IA/TDD e não são versionadas para evitar conflitos e confusão entre múltiplos desenvolvedores. A documentação versionada de referência é composta por `docs/product/`, `docs/prd/` e `docs/adr/`.

| Arquivo local | Status | Escopo |
| :--- | :--- | :--- |
| `docs/specs/frontend-redesign-spec.md` | Implemented | Redesign clean Obsidian `#0F172A`, App Shell `236px`, modularização `styles/*` + `js/ui/*` + `js/views/*`, `#assistant` split-view 3 colunas, `#orders` 6 colunas, modais CRUD e hardening pós-Red-Team (`RED-01`..`RED-08`). |
| `docs/specs/performance-optimization-spec.md` | Implemented | Otimização de desempenho `HIGH`/`MEDIUM`, `V15`, paginação retrocompatível e linters zero-dep (`PROCU-50`..`PROCU-54`). |
| `docs/specs/conversational-agent-spec.md` | Implemented | Experiência conversacional V1 (`RF-01`..`RF-06` + correções Red-Team `RT-01`..`RT-08`). |
| `docs/specs/frontend-ux-evolution-spec.md` | Implemented | Evolução UX do front-end e gestão de cadastros mestres (`PROCU-22`..`PROCU-27`). |
| `docs/specs/v3-platform-spec.md` | Implemented *(histórica)* | OAuth2/JWT, TTL de *Budget Hold* e observabilidade (`PROCU-12`..`PROCU-14`). |
| `docs/specs/quality-gates-remediation-spec.md` | Concluída | Remediação de Spotless, SpotBugs/FindSecBugs, Biome e Pitest. |
| `docs/specs/post-v2-hardening-spec.md` | Concluída | Hardening de concorrência, evals V2 e CI automatizado. |
| `docs/specs/it-procurement-spec.md` | Referência histórica V2 | Especificação fundacional do motor determinístico de compras de TI. |

---

## Onde Colocar Novos Documentos

- Nova decisão arquitetural ou *trade-off* de stack → `docs/adr/000N-<tema-em-kebab-case>.md`
- Novo problema, KPIs, personas e priorização MoSCoW → `docs/prd/<escopo>.md`
- Nova especificação técnica em slices verticais (TDD, *local-only*) → `docs/specs/<escopo>-spec.md`
- Regra de negócio, fluxo, caso de uso, RBAC ou glossário → `docs/product/<documento>.md`
