# Fila de Execução Ordenada (`PROCU-*`)

Índice **vivo** da ordem recomendada de implementação das issues abertas no Plane (`PROCU`).

> **Regra de manutenção obrigatória (ver `.agents/rules/procu-workflow.md`):**
> Toda vez que uma `PROCU-XX` concluir commit, merge e for fechada como **`Done`** no Plane, o agente **deve remover a linha correspondente deste arquivo**, mantendo apenas as próximas `PROCU-*` ainda abertas na ordem correta.

---

## 1. `Conversational Agent V1` (`Todo`)

| Ordem | ID | Título | Dependência direta | `complexity` / `difficulty` | Paralelizável? |
| :---: | :--- | :--- | :--- | :--- | :--- |
| 1 | **PROCU-39** | `[V1 Slice 2B] Add DepartmentScopeGuard, fix A-03 eval runner, and expand golden dataset` | `PROCU-31` *(concluída)* | `medium` / `medium` | Não |
| 2 | **PROCU-32** | `[V1 Slice 3A] Persist multi-turn conversations (V11), sub isolation, and beneficiary_team` | `PROCU-39` | `medium` / `medium` | Não |
| 3 | **PROCU-40** | `[V1 Slice 3B] Harden multi-turn concurrency, TRANSACTION replay, and LGPD expiration job` | `PROCU-32` | `high` / `medium` | Não |
| 4 | **PROCU-33** | `[V1 Slice 4] Evolve AI Assistant tab into guided chat UI with cards and deterministic quick replies` | `PROCU-40` *(integração real)* | `medium` / `medium` | **Sim** *(com mocks Playwright)* |

### Por que esta ordem?
- **Princípio:** `ferramentas/contratos` → `guarda de intenção e escopo` → `banco/persistência` → `concorrência/replay/TTL` → `interface`.
- **`PROCU-31 → PROCU-39` e `PROCU-32 → PROCU-40`:** os IDs saltam porque o Plane numera sequencialmente ao quebrar issues existentes (`31` virou `2A` e a nova `2B` recebeu `39`; `32` virou `3A` e a nova `3B` recebeu `40`).
- **`PROCU-31` (2A):** cria `AgentIntentClassifier` e `AgentResponseMode` (`QUERY` / `TRANSACTION` / `CLARIFICATION`).
- **`PROCU-39` (2B):** `DepartmentScopeGuard` roda apenas em `TRANSACTION` e os evals validam `responseMode`/`status = null` criados em `2A`.
- **`PROCU-32` (3A):** migration `V11` e `purchase_orders.beneficiary_team` persistem os campos fechados em `2A`/`2B`.
- **`PROCU-40` (3B):** adiciona locks (`FOR UPDATE` / `409`), tratamento `25P02`, replay de `response_payload` e `ConversationExpirationJob` sobre as tabelas `V11` criadas em `3A`.
- **`PROCU-33` (4):** integra tudo ponta a ponta sem mocks (mas pode rodar em paralelo no front-end usando o contrato da spec local + mocks no Playwright).

---

## 2. `Conversational Agent V2` (`Backlog`)

| Ordem | ID | Título | Dependência direta | `complexity` / `difficulty` |
| :---: | :--- | :--- | :--- | :--- |
| 1 | **PROCU-34** | `[V2] Add structured catalog inclusion request flow for uncataloged items (RF-07)` | V1 concluído | `medium` / `medium` |
| 2 | **PROCU-35** | `[V2] Require explicit confirmation preview before submitting multi-turn or high-value orders (RF-08)` | V1 concluído | `medium` / `medium` |
| 3 | **PROCU-36** | `[V2 RF-09A] Add ADR and backend authenticated step-event streaming endpoint` | V1 concluído + nova ADR | `medium` / `medium` |
| 4 | **PROCU-41** | `[V2 RF-09B] Consume progressive step feedback via fetch streaming in AI Assistant UI` | `PROCU-36` | `medium` / `medium` |

---

## 3. `Conversational Agent V3` (`Backlog`)

| Ordem | ID | Título | Dependência direta | `complexity` / `difficulty` |
| :---: | :--- | :--- | :--- | :--- |
| 1 | **PROCU-37** | `[V3 RF-10A] Enable pgvector schema, Docker support, and feature-flagged catalog embedding indexing` | Gatilhos do [ADR-0004](../adr/0004-deterministic-lexical-catalog-search.md) | `medium` / `medium` |
| 2 | **PROCU-42** | `[V3 RF-10B] Implement hybrid lexical+vector catalog ranking and semantic eval suite` | `PROCU-37` | `high` / `medium` |
| 3 | **PROCU-38** | `[V3] Enable cross-session conversation history UI with explicit LGPD retention policy (RF-11)` | V1 concluído (`GET /api/agent/conversations`) | `medium` / `medium` |
