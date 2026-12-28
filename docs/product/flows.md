# Fluxos de Negócio — Procurement Agent

Visão ponta a ponta dos principais fluxos operacionais **vigentes** (*as-built*) e do fluxo conversacional V1 planejado (ver [conversational-agent.md](../prd/conversational-agent.md) e [ADR-0003](../adr/0003-conversational-multi-turn-and-query-mode.md); spec local: `docs/specs/conversational-agent-spec.md`).

> **Referências:** [business-rules.md](business-rules.md) · [use-cases.md](use-cases.md) · [personas-and-roles.md](personas-and-roles.md)

---

## 1. Criação de Pedido Estruturado (`POST /api/orders`)

```mermaid
flowchart TD
    Req(["Solicitante autenticado (JWT)"]) -->|"POST /api/orders + Idempotency-Key"| Auth["SecurityConfig (valida JWT)"]
    Auth -->|"401"| Fail401["ProblemDetail 401"]
    Auth -->|"OK"| Idemp{"Idempotency-Key ja existe?"}
    Idemp -->|"Hash igual"| Replay["200 OK (replay da PO existente)"]
    Idemp -->|"Hash divergente"| Fail409["409 Conflict"]
    Idemp -->|"Nova chave"| Dept{"RN-01: Depto == TI?"}
    Dept -->|"Nao"| RejDept["REJECTED (DEPARTMENT_NOT_ALLOWED)"]
    Dept -->|"Sim"| Cat{"RN-02: Item no catalogo?"}
    Cat -->|"Nao"| Fail404["404 Not Found (API direta)"]
    Cat -->|"sanctioned = false"| RejShadow["REJECTED (SHADOW_IT_UNSANCTIONED_TOOL)"]
    Cat -->|"Homologado"| Inv{"RN-03: Estoque/Pool >= qty?"}
    Inv -->|"Sim"| RejInv["REJECTED (INTERNAL_STOCK_OR_LICENSE_AVAILABLE)"]
    Inv -->|"Nao"| Quotes{"RN-04..RN-07: Fornecedor ACTIVE, >=3 cotacoes, InfoSec, SLA, melhor par?"}
    Quotes -->|"Falha"| RejQuote["REJECTED (regra de cotacao/InfoSec/SLA)"]
    Quotes -->|"Elegivel"| Calc["RN-08/RN-09: TCV deterministico e CAPEX/OPEX"]
    Calc --> Locks["Locks: advisory(requester) -> Budget FOR UPDATE"]
    Locks --> DoA{"RN-10..RN-12: Teto, anti-split 24h, saldo e alcada"}
    DoA -->|"Excede teto, anti-split 24h max ou saldo"| RejBudget["REJECTED (EXCEEDS_MAX_LIMIT / ANTI_SPLIT_24H_MAX_LIMIT_EXCEEDED / INSUFFICIENT_BUDGET)"]
    DoA -->|"<= R$500 e qty=1 e 24h<=R$500"| AutoApp["APPROVED (available -> spent, DEBITED)"]
    DoA -->|"Faixa MANAGER"| PendMgr["PENDING_APPROVAL IT_MANAGER (RESERVED + TTL)"]
    DoA -->|"Faixa DIRECTOR"| PendDir["PENDING_APPROVAL IT_DIRECTOR (RESERVED + TTL)"]
```

---

## 2. Agente de Compras — Vigente (*One-Shot*) vs V1 Conversacional (*Planejado*)

### 2.1 Fluxo Vigente (*As-Built*, `POST /api/agent/orders`)

```mermaid
flowchart TD
    UserNow(["Solicitante no Assistente IA"]) -->|"POST /api/agent/orders + JWT + Idempotency-Key"| IdempNow["Idempotencia (hash AGENT|)"]
    IdempNow -->|"Replay"| ReplayNow["200 OK (0 tokens)"]
    IdempNow -->|"Nova chave"| LLMNow["LLM (prompt + tools + ToolContext)"]
    LLMNow -->|"Chamou submitPurchaseOrder"| PONow["OrderService (RN-01..RN-12; item ausente lanca 404)"]
    LLMNow -->|"Nao chamou tool"| FallbackNow["Fallback deterministico (Shadow IT / estoque com verbo+qty)"]
    FallbackNow -->|"Disparou"| PONow
    FallbackNow -->|"Nao disparou"| NoPONow["NEEDS_CLARIFICATION ou AGENT_REJECTED (0 POs)"]
    PONow --> RespNow["200 OK + audit AGENT_TELEMETRY"]
    NoPONow --> RespNow
```

### 2.2 Fluxo Alvo V1 (*Planejado*, `ADR-0003..0006`)

```mermaid
flowchart TD
    User(["Solicitante no Chat (Assistente IA)"]) -->|"POST /api/agent/orders + JWT + Idempotency-Key"| Idemp["Idempotencia (hash com/sem conversationId)"]
    Idemp -->|"Replay"| Replay200["200 OK (0 tokens, preserva conversationId e cards)"]
    Idemp -->|"Nova chave"| Conv{"conversationId informado?"}
    Conv -->|"Outro usuario / inexistente"| Err404["404 Not Found (Anti-IDOR)"]
    Conv -->|"Expirada / em andamento"| Err409["409 Conflict"]
    Conv -->|"Valida ou nova"| Mode{"AgentIntentClassifier"}
    Mode -->|"QUERY (perguntas/hipoteses)"| ReadOnly["LLM somente read-only (sem submitPurchaseOrder)"]
    ReadOnly --> RespQ["200 OK (responseMode=QUERY, status=null, 0 POs)"]
    Mode -->|"TRANSACTION"| Guard{"DepartmentScopeGuard"}
    Guard -->|"JWT != TI ou setor externo explicito"| RejScope["REJECTED DEPARTMENT_NOT_ALLOWED (0 debito TI)"]
    Guard -->|"TI ou subtime de TI (beneficiaryTeam)"| LLM["LLM com tools read-only + submitPurchaseOrder"]
    LLM -->|"Faltam dados ou item ausente"| Clarify["NEEDS_CLARIFICATION + quickReplies fixos (0 POs)"]
    LLM -->|"Submete pedido"| Engine["OrderService (CATALOG_ITEM_NOT_FOUND sem 404)"]
    Engine --> Persist["Tx curta: grava conversa, mensagens e response_payload"]
    Clarify --> Persist
    RejScope --> Persist
    RespQ --> Persist
```

---

## 3. Aprovação Humana (HITL), SoD e Hierarquia de Cargo

```mermaid
stateDiagram-v2
    [*] --> PENDING_APPROVAL: Pedido reservado (RESERVED + hold_expires_at)
    PENDING_APPROVAL --> DENIED_SOD: Aprovador == requester (422 SOD_VIOLATION)
    DENIED_SOD --> PENDING_APPROVAL: Mantem reserva (noRollbackFor, auditado)
    PENDING_APPROVAL --> DENIED_ROLE: IT_MANAGER tenta pedido IT_DIRECTOR (422)
    DENIED_ROLE --> PENDING_APPROVAL: Mantem reserva (noRollbackFor, auditado)
    PENDING_APPROVAL --> APPROVED: Decisao aprovada (reserved -> spent, DEBITED)
    PENDING_APPROVAL --> REJECTED: Decisao rejeitada (reserved -> available, RELEASED)
    PENDING_APPROVAL --> REJECTED: TTL expirado pelo job (BUDGET_HOLD_EXPIRED, RELEASED)
    APPROVED --> [*]
    REJECTED --> [*]
```

- **Guarda de TTL em `decideApproval`:** se `hold_expires_at <= now` (mesmo antes da varredura do job) ou se a PO já estiver com `BUDGET_HOLD_EXPIRED`, a API retorna **`409 Conflict`** sem alterar o estado.
- **Ordem canônica de locks:** `purchase_orders` (`FOR NO KEY UPDATE`) → `budgets` (`FOR UPDATE`).
- **Auditoria obrigatória:** decisões aprovadas, rejeitadas ou negadas (`SOD_VIOLATION`, `INSUFFICIENT_APPROVER_ROLE`) gravam registro em `audit_logs`.

---

## 4. Expiração Automática de *Budget Hold* (TTL)

```mermaid
flowchart TD
    Cron(["@Scheduled sweep-interval (default PT5M)"]) --> Enabled{"budget-hold.enabled?"}
    Enabled -->|"Nao"| Skip["Retorna 0"]
    Enabled -->|"Sim"| Pick["SELECT ... FOR UPDATE SKIP LOCKED (batch-size 50)"]
    Pick -->|"Nenhum vencido"| Done["Fim do ciclo"]
    Pick -->|"Lote encontrado"| Loop["Para cada PO vencida"]
    Loop --> LockB["Lock Budget (FOR UPDATE)"]
    LockB --> Release["Libera reserva (reserved -> available, RELEASED)"]
    Release --> Mark["Marca REJECTED + BUDGET_HOLD_EXPIRED"]
    Mark --> Audit["audit_logs (EXPIRED, system:budget-hold-expiration) + metrica"]
    Audit --> Done
```

---

## 5. Gestão de Cadastros Mestres (RBAC)

```mermaid
flowchart TD
    Actor(["Usuario autenticado"]) --> Op{"Tipo de operacao"}
    Op -->|"GET /api/catalog, /suppliers, /quotes"| Read["200 OK (leitura liberada; annualTcv e infosecEligible calculados no backend)"]
    Op -->|"POST / PATCH"| Role{"ROLE_IT_DIRECTOR ou ROLE_ADMIN?"}
    Role -->|"Nao"| Err403["403 Forbidden (ProblemDetail)"]
    Role -->|"Sim"| Valid{"Validacao DTO e dominio"}
    Valid -->|"Campo invalido"| Err400["400 Bad Request"]
    Valid -->|"Regra violada"| Err422["422 Unprocessable Entity (ruleTriggered)"]
    Valid -->|"Duplicidade"| Err409["409 Conflict"]
    Valid -->|"Recurso inexistente"| Err404["404 Not Found"]
    Valid -->|"Valido"| Save["Persiste sem DELETE fisico -> 200/201 OK"]
```
