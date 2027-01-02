# Fluxos de Negócio — Procurement Agent

Visão ponta a ponta dos principais fluxos operacionais **vigentes** (*as-built*, schema `V1..V17`) cobrindo API direta, agente conversacional V1–V3, streaming SSE, preview/confirmação, inclusão no catálogo, aprovação humana HITL, expiração TTL/LGPD e cadastros mestres (ver [conversational-agent.md](../prd/conversational-agent.md) e [ADR-0003](../adr/0003-conversational-multi-turn-and-query-mode.md)..[ADR-0007](../adr/0007-authenticated-step-event-streaming.md)).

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
    DoA -->|"Faixa COORDINATOR"| PendCoord["PENDING_APPROVAL IT_COORDINATOR (RESERVED + TTL)"]
    DoA -->|"Faixa MANAGER"| PendMgr["PENDING_APPROVAL IT_MANAGER (RESERVED + TTL)"]
    DoA -->|"Faixa DIRECTOR"| PendDir["PENDING_APPROVAL IT_DIRECTOR (RESERVED + TTL)"]
```

---

## 2. Agente Conversacional *As-Built* (`POST /api/agent/orders`, `/stream` e `/confirm`)

```mermaid
flowchart TD
    User(["Solicitante no Chat (Assistente IA)"]) -->|"POST /api/agent/orders(/stream) + JWT + Idempotency-Key"| Sem{"SSE? Semaphore disponivel?"}
    Sem -->|"Nao"| Err503["event: error 503 STREAM_CAPACITY_EXCEEDED"]
    Sem -->|"Sim / Sincrono"| Idemp["Idempotencia (AGENT| / AGENT_V2|P=0/1|, insert-only)"]
    Idemp -->|"Replay"| Replay200["200 OK (0 tokens, preserva conversationId e cards; neutro se removido por LGPD)"]
    Idemp -->|"Nova chave"| Own{"conversationId informado?"}
    Own -->|"Outro usuario / inexistente"| Err404["404 Not Found (Anti-IDOR antes do lock)"]
    Own -->|"Mesmo owner"| Lock{"activeTurnLocks livre?"}
    Lock -->|"Em andamento (inclusive mesma chave)"| Err409["409 CONVERSATION_TURN_IN_PROGRESS"]
    Lock -->|"OK"| Exp{"Conversa expirada?"}
    Exp -->|"Sim"| ErrExp["409 CONVERSATION_EXPIRED"]
    Exp -->|"Nao / Nova"| Mode{"AgentIntentClassifier"}
    Mode -->|"QUERY (perguntas/hipoteses)"| ReadOnly["LLM read-only + mensagens tipadas (sem submit nem reportPolicyRejection)"]
    ReadOnly --> RespQ["200 OK (responseMode=QUERY, status=null, 0 POs)"]
    Mode -->|"TRANSACTION"| Guard{"DepartmentScopeGuard"}
    Guard -->|"JWT != TI ou setor externo explicito"| RejScope["REJECTED DEPARTMENT_NOT_ALLOWED (0 debito TI)"]
    Guard -->|"TI ou subtime de TI (beneficiaryTeam)"| LLM["LLM com tools read-only + submitPurchaseOrder + reportPolicyRejection"]
    LLM -->|"Preview obrigatorio"| Prev["CLARIFICATION CONFIRMATION_REQUIRED (card preview)"]
    Prev -->|"Confirmar envio"| Confirm["POST /api/agent/orders/confirm (revalida binding 6 regras PREVIEW_*_CHANGED)"]
    Confirm --> Engine["OrderService (CATALOG_ITEM_NOT_FOUND sem 404)"]
    LLM -->|"Faltam dados / item ausente"| Clarify["NEEDS_CLARIFICATION + quickReplies / card inclusao (0 POs)"]
    LLM -->|"reportPolicyRejection (allowlist)"| RejPol["REJECTED deterministico (0 POs)"]
    LLM -->|"Submete pedido direto"| Engine
    Engine --> Persist["Tx curta: conversa, mensagens, structured_payload (status+ruleTriggered) e payload idempotente"]
    Clarify --> Persist
    RejPol --> Persist
    RejScope --> Persist
    RespQ --> Persist
    Prev --> Persist
```

- **Nota de resiliência SSE:** `event: error` propaga `ruleTriggered`, timeout emite `504 GATEWAY_TIMEOUT` com sink sincronizado atômico e a virtual thread trabalhadora é interrompida cooperativamente em desconexão/timeout.

---

## 3. Aprovação Humana (HITL), SoD e Hierarquia de Cargo

```mermaid
stateDiagram-v2
    [*] --> PENDING_APPROVAL: Pedido reservado (RESERVED + hold_expires_at)
    PENDING_APPROVAL --> DENIED_SOD: Aprovador == requester (422 SOD_VIOLATION)
    DENIED_SOD --> PENDING_APPROVAL: Mantem reserva (noRollbackFor, auditado)
    PENDING_APPROVAL --> DENIED_ROLE: Papel inferior ou nulo (IT_DIRECTOR > IT_MANAGER > IT_COORDINATOR, 422)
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

## 4. Expiração Automática de *Budget Hold* (TTL) e Retenção LGPD

### 4.1 `BudgetHoldExpirationJob`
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

### 4.2 `ConversationExpirationJob` (3 estágios LGPD)
1. Marca conversas `ACTIVE` vencidas (`expires_at <= now`) como `EXPIRED` (até `10` lotes por ciclo).
2. Para conversas **já** `EXPIRED` com `updated_at <= now - P7D`, limpa `idempotency_keys.response_payload` preservando chaves fiscais com PO e `audit_logs`, e remove a conversa + `agent_messages` em cascata.
3. Remove apenas `idempotency_keys` sem PO (`purchase_order_id IS NULL`) mais antigas que `procurement.idempotency.ttl` (`P37D`).

---

## 5. Inclusão no Catálogo (`V12` / `V14`) e Gestão de Cadastros Mestres (RBAC)

```mermaid
flowchart TD
    Actor(["Usuario autenticado"]) --> Op{"Tipo de operacao"}
    Op -->|"GET /api/catalog, /suppliers, /quotes"| Read["200 OK (leitura liberada; annualTcv, infosecEligible e minPrice InfoSec no backend)"]
    Op -->|"POST /api/catalog/inclusion-requests"| Incl["201 Created PENDING_TRIAGE (409 se ja pendente via V14)"]
    Op -->|"POST /api/catalog/inclusion-requests/{id}/triage"| TriageRole{"ROLE_IT_DIRECTOR ou ROLE_ADMIN?"}
    TriageRole -->|"Nao"| Err403["403 Forbidden (ProblemDetail)"]
    TriageRole -->|"Sim"| LockIncl["FOR UPDATE -> cria item homologado (sanctioned=true, 0 cotacoes) ou rejeita"]
    Op -->|"POST / PATCH /api/suppliers ou /api/catalog"| Role{"ROLE_IT_DIRECTOR ou ROLE_ADMIN?"}
    Role -->|"Nao"| Err403
    Role -->|"Sim"| Valid{"Validacao DTO e dominio"}
    Valid -->|"Campo invalido"| Err400["400 Bad Request"]
    Valid -->|"Regra violada"| Err422["422 Unprocessable Entity (ruleTriggered)"]
    Valid -->|"Duplicidade"| Err409["409 Conflict"]
    Valid -->|"Recurso inexistente"| Err404["404 Not Found"]
    Valid -->|"Valido"| Save["Persiste sem DELETE fisico (+ embedding assincrono se enabled=true) -> 200/201 OK"]
```
