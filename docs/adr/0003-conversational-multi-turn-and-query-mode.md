# ADR-0003: Conversa Multi-Turn Persistida, Separação Consulta vs Transação e Contrato Unificado

- **Status:** Accepted *(Implementado no V1)*
- **Data:** 2026-12-28
- **Escopo:** `ProcurementAgent`, `AgentController`, `AgentConversationController`, Persistência `V11` (`agent_conversations`, `agent_messages`) e `IdempotencyService`
- **Referências:** [prd/conversational-agent.md](../prd/conversational-agent.md), [ADR-0002](0002-backend-stack-and-architecture.md), [product/business-rules.md](../product/business-rules.md) *(spec local: `docs/specs/conversational-agent-spec.md`)*

---

## 1. Contexto

O agente atual em `POST /api/agent/orders` opera em modo *one-shot* sem histórico por conversa e sem separação formal entre **consultas informativas** (*read-only*) e **submissão de compras**. Isso gera dois riscos estruturais:
1. Perda de contexto em pedidos ambíguos (`NEEDS_CLARIFICATION`), forçando o usuário a reescrever o pedido inteiro.
2. Efeitos colaterais transacionais em perguntas puras — especialmente o fallback determinístico de *Shadow IT* em `ProcurementAgent`, que pode persistir uma `PurchaseOrder` `REJECTED` quando o usuário apenas perguntou por que uma ferramenta é bloqueada.

Para suportar a evolução conversacional **V1** preservando os invariantes do [ADR-0002](0002-backend-stack-and-architecture.md) e a compatibilidade com clientes/evals existentes, precisamos decidir formalmente: onde persistir o histórico *multi-turn*, como evoluir o contrato HTTP e como garantir concorrência, idempotência e isolamento entre usuários.

---

## 2. Fatores de Decisão (Decision Drivers)

1. **Zero efeito colateral em consultas:** perguntas puras e hipóteses nunca podem criar `PurchaseOrder`, adquirir locks financeiros nem acionar fallbacks.
2. **Durabilidade e governança LGPD:** sobreviver a restarts/múltiplas réplicas e aplicar TTL/retenção determinística sem adicionar infraestrutura nova.
3. **Isolamento multi-usuário (Anti-IDOR):** impedir leitura ou continuação de conversas e pedidos pertencentes a outro `jwt.sub`.
4. **Concorrência segura e replay completo:** eliminar transações abertas durante chamadas ao LLM, evitar `25P02`/conversas órfãs sob retry simultâneo e preservar `conversationId`/cards no replay idempotente.
5. **Compatibilidade retroativa:** preservar `POST /api/agent/orders` e o `CHECK` de `purchase_orders.status` (`V1..V10` imutáveis).

---

## 3. Opções Consideradas

### 3.1 Persistência do histórico *multi-turn*
| Critério | **Opção A (Adotada): PostgreSQL 17 (`V11`)** | Opção B: Memória JVM (`ConcurrentHashMap` / Caffeine) | Opção C: Redis / Store externo |
| :--- | :--- | :--- | :--- |
| **Sobrevive a restart / múltiplas réplicas** | Sim | Não | Sim |
| **Infraestrutura adicional** | Nenhuma (usa o PG 17 existente) | Nenhuma | Novo serviço operacional |
| **Auditoria / retenção LGPD** | Alta (TTL + `FOR UPDATE SKIP LOCKED`) | Perdida em restart | Exige política separada |
| **Consistência transacional com `idempotency_keys`** | Mesma base ACID | Fraca | Eventual |

### 3.2 Contrato HTTP para modo `QUERY` e *multi-turn*
| Critério | **Opção A (Adotada): Evoluir `POST /api/agent/orders`** | Opção B: Novo endpoint `POST /api/agent/chat` |
| :--- | :--- | :--- |
| **Compatibilidade com clientes e evals atuais** | Alta (`conversationId` opcional, hash legado preservado quando `null`) | Duplica entrypoint e lógica de orquestração |
| **Superfície de API e manutenção** | Menor (um único pipeline de idempotência/segurança) | Maior (risco de divergência entre rotas) |
| **Evolução da UI existente** | Incremental (mesma rota `/api/agent/orders`) | Exige migração de cliente e mocks E2E |

---

## 4. Decisão

1. **Persistir conversas no PostgreSQL 17 via nova migration `V11__agent_conversations.sql`** (sem editar `V1..V10`):
   - Tabelas `agent_conversations` (`id UUID`, `owner_sub`, `department`, `status` em `ACTIVE`/`COMPLETED`/`EXPIRED`, `expires_at`) e `agent_messages` (`conversation_id FK`, `idempotency_key`, `role`, `content`, `response_mode`, `purchase_order_id FK NULL ON DELETE SET NULL`, `structured_payload JSONB`, tokens e custo).
   - Mapeamento Hibernate 6 explícito com `@JdbcTypeCode(SqlTypes.JSON)` e `columnDefinition = "jsonb"` (obrigatório sob `ddl-auto: validate`).
   - Janela deslizante configurável (`max-history-messages`, padrão `10`) para controlar latência e custo de tokens.
   - `ConversationExpirationJob` (`@Scheduled`, `Clock` UTC, `FOR UPDATE SKIP LOCKED`) opera em 3 estágios: (1) transiciona `ACTIVE` vencidas (`expires_at <= now`) para `EXPIRED` com drenagem limitada (máx. `10` lotes por ciclo); (2) seleciona conversas já `EXPIRED` com `updated_at <= now - P7D`, limpa `idempotency_keys.response_payload` preservando chaves fiscais com `purchase_order_id IS NOT NULL` e `audit_logs`, e expurga fisicamente `agent_conversations` (`agent_messages` em cascata); (3) remove apenas `idempotency_keys` sem PO mais antigas que `procurement.idempotency.ttl` (`P37D`).
2. **Evoluir `POST /api/agent/orders` de forma retrocompatível** (sem criar `/api/agent/chat`), expondo apenas leituras auxiliares em `GET /api/agent/conversations` e `GET /api/agent/conversations/{id}`:
   - `conversationId` opcional na requisição; `requester` legado no body é sempre ignorado em favor de `jwt.sub`.
   - Campos aditivos na resposta: `conversationId`, `responseMode` (`QUERY` | `TRANSACTION` | `CLARIFICATION`), `beneficiaryTeam`, `quickReplies`, `catalogOptions`, `orderSummaries`, `budgetSummaries`.
   - O `CHECK` de `purchase_orders.status` permanece intacto; em `responseMode = QUERY`, `purchaseOrderId = null` e `status = null` (com `audit_logs.decision = "QUERY"` e `rule_triggered = "READ_ONLY_QUERY"`).
3. **Separar deterministicamente `QUERY` vs `TRANSACTION` antes do LLM (`AgentIntentClassifier`):**
   - Padrões interrogativos, hipotéticos e informativos têm **precedência** sobre verbos de compra (*fail-safe* `QUERY`).
   - Em `QUERY`, `submitPurchaseOrder` não é registrada na chamada ao `ChatClient` e nenhum fallback determinístico executa.
   - Em `TRANSACTION`, os fallbacks revalidam explicitamente `mode == TRANSACTION && !hasInterrogativeOrConditionalMarker(message)`.
4. **Fronteira de transação, concorrência e idempotência:**
   - **Proibido `@Transactional` envolvendo chamada ao LLM** (`open-in-view: false`).
   - Conversa nova (`conversationId == null`) só é inserida na transação curta final de persistência (zero conversas órfãs).
   - Em conversa existente, acesso por outro `sub` retorna **`404 Not Found`**; conversa expirada retorna **`409 CONVERSATION_EXPIRED`**; turno simultâneo distinto na mesma conversa retorna **`409 CONVERSATION_TURN_IN_PROGRESS`**.
   - Na persistência final, `FOR UPDATE` em `agent_conversations` revalida `status != EXPIRED && expires_at > now`, e `uk_agent_messages_idempotency_role` garante unicidade; colisões são tratadas **fora** da transação abortada (`TransactionTemplate` / `25P02`) devolvendo replay `200 OK`.
   - Hash canônico preserva `AGENT|...` quando `conversationId == null` e inclui `conversationId` (`AGENT_CONV|...`) quando presente.
   - `idempotency_keys.response_payload` passa a ser salvo também em turnos `TRANSACTION` para que o replay `200 OK` preserve `conversationId`, `responseMode`, `beneficiaryTeam` e cards (com `0` tokens).
5. **Coleta isolada de cards por requisição:** `TurnContextCollector` *thread-safe* trafega via `ToolContext` (`CTX_TURN_COLLECTOR`), proibindo estado mutável em `ProcurementTools` (singleton).

---

## 5. Consequências

### Positivas
- Zero efeitos colaterais transacionais em perguntas puras e hipóteses.
- Contexto *multi-turn* durável, auditável e isolado por `jwt.sub` sem infraestrutura adicional além do PostgreSQL 17.
- Replay idempotente fiel para clientes e UI mesmo em caso de retry após timeout.
- Total compatibilidade com clientes *one-shot*, `V1..V10` e `ArchitectureTest`.

### Negativas / Trade-offs aceitos
- Crescimento adicional de tabelas (`agent_conversations`, `agent_messages`) e de `idempotency_keys.response_payload` (mitigado por TTL + carência + `ConversationExpirationJob`).
- Rejeição conservadora (`409 CONVERSATION_TURN_IN_PROGRESS`) caso o mesmo usuário envie dois turnos distintos simultaneamente no mesmo thread.
- `activeTurnLocks` em `ConversationService` (`ConcurrentHashMap<UUID, String>`) é **local à JVM** (*trade-off single-node*): em deploy multi-réplica, dois turnos simultâneos roteados para instâncias diferentes não compartilham o lock em memória — embora integridade e unicidade continuem protegidas no PostgreSQL por `FOR UPDATE` em `agent_conversations` e `uk_agent_messages_idempotency_role`.
- Classificador léxico (`AgentIntentClassifier`) exige manutenção de padrões e cobertura de *evals* para expressões atípicas.

### Mitigações
- Testes concorrentes reais com Testcontainers PostgreSQL 17 cobrindo replay idempotente simultâneo, dois turnos distintos simultâneos, IDOR e corrida com `ConversationExpirationJob`.
- Logs em `INFO` nunca registram `agent_messages.content` integral (apenas IDs sanitizados, modo, tokens e custo).

---

## 6. Gatilhos para Revisão (Revisit Triggers)

Reavaliar esta decisão se:
1. O volume de conversas/mensagens exigir particionamento temporal ou cold storage fora do PostgreSQL primário.
2. Surgir necessidade de **múltiplos canais** (Slack, Teams, WhatsApp) com contratos de sessão incompatíveis com `POST /api/agent/orders`, justificando uma camada de adaptadores ou endpoint `/api/agent/chat` dedicado.
3. A heurística determinística de `AgentIntentClassifier` apresentar taxa relevante de falsos positivos/negativos nos *evals*, justificando um classificador leve dedicado (*router* sem tools mutáveis).
4. Requisitos regulatórios exigirem retenção ou anonimização granular em `audit_logs` além da expiração de `agent_conversations`.
