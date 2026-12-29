# Casos de Uso — Procurement Agent

Catálogo estruturado de casos de uso cobrindo todo o escopo **as-built** (`UC-01`..`UC-16`, schema `V1..V15`) do [Procurement Agent](../prd/conversational-agent.md).

---

## Mapa Resumido

| ID | Caso de Uso | Ator Principal | Regras Relacionadas | Status |
| :--- | :--- | :--- | :--- | :--- |
| `UC-01` | Solicitar compra direta (estruturada) | Colaborador de TI | `RN-00`..`RN-12`, `RN-15`, `RN-16` | Implementado |
| `UC-02` | Bloquear *Shadow IT* e indicar alternativa homologada | Colaborador de TI / Agente | `RN-02`, `RN-19` | Implementado |
| `UC-03` | Alocar estoque interno / pool de licenças SaaS | Colaborador de TI / Agente | `RN-03`, `RN-19` | Implementado |
| `UC-04` | Validar fornecedor, 3 cotações, InfoSec/LGPD e SLA | Motor de Compras | `RN-04`..`RN-07` | Implementado |
| `UC-05` | Aprovar ou rejeitar pedido pendente (HITL) | `IT_MANAGER` / `IT_DIRECTOR` | `RN-13`, `RN-14`, `RN-16`, `RN-17` | Implementado |
| `UC-06` | Expirar reserva de orçamento (*Budget Hold* TTL) | Sistema (`@Scheduled`) | `RN-17`, `RN-16` | Implementado |
| `UC-07` | Gerir fornecedores, catálogo e cotações | `IT_DIRECTOR` / `ADMIN` | `RN-00`, `RN-18` | Implementado |
| `UC-08` | Submeter pedido em linguagem natural (*one-shot*) | Colaborador de TI | `RN-00`..`RN-12`, `RN-15`, `RN-16`, `RN-19` | Implementado |
| `UC-09` | Consultar orçamento, estoque, pedidos e auditoria (REST) | Qualquer autenticado | `RN-00`, `RN-16` | Implementado |
| `UC-10` | Esclarecer pedido ambíguo *multi-turn* (*"monitores"*) | Colaborador de TI | PRD `RF-02`, `RF-04`, `RF-05`, `RF-06` | Implementado (V1) |
| `UC-11` | Tratar item fora do catálogo sem `404` e abrir inclusão (`V12`/`V14`) | Colaborador de TI / Compras | PRD `RF-02`, `RF-07`, `RN-19` | Implementado (V1/V2) |
| `UC-12` | Responder consultas *read-only* sem efeito colateral | Colaborador de TI | PRD `RF-01`, `RF-03`, `RN-19` | Implementado (V1) |
| `UC-13` | Confirmar pedido *multi-turn* via preview determinístico revalidado | Colaborador de TI | PRD `RF-08`, `RN-15`, `RN-19` | Implementado (V2) |
| `UC-14` | Acompanhar progresso em tempo real via `fetch` SSE autenticado | Colaborador de TI | PRD `RF-09`, `ADR-0007` | Implementado (V2) |
| `UC-15` | Navegar histórico entre sessões e excluir conversa (LGPD) | Colaborador de TI / Sistema | PRD `RF-11`, `RN-19` | Implementado (V3) |
| `UC-16` | Buscar catálogo com ranking híbrido lexical + `pgvector` (feature flag) | Colaborador de TI / Admin | PRD `RF-10`, `ADR-0004` | Implementado (V3) |

---

## Casos de Uso Detalhados

### `UC-01` — Solicitar Compra Direta (`POST /api/orders`)
- **Ator:** Colaborador de TI autenticado via JWT.
- **Pré-condições:** JWT válido com `sub` e `department_id = TI`; `Idempotency-Key` única.
- **Fluxo principal:**
  1. Usuário submete item, quantidade, `supplierId` (opcional) e `maxDeliveryDays` (opcional).
  2. Backend deriva `requester` e `department` exclusivamente do JWT (`RN-00`).
  3. Motor valida departamento (`TI`), catálogo homologado, ausência de estoque suficiente, fornecedor/cotações/InfoSec/SLA e calcula TCV + `CAPEX`/`OPEX`.
  4. Com locks ordenados, avalia teto (`R$ 25.000,00`), janela anti-split 24h e saldo disponível.
  5. Cria PO `APPROVED` (`DEBITED`) ou `PENDING_APPROVAL` (`RESERVED` com TTL de 24h) e grava auditoria.
- **Fluxos alternativos / exceções:**
  - `Idempotency-Key` repetida com mesmo hash → `200 OK` (replay); hash diferente → `409 Conflict`.
  - Item inexistente na API direta → `404 Not Found`.
  - Violação de política de compra → PO persistida como `REJECTED` com `ruleTriggered`.

### `UC-02` — Bloquear *Shadow IT* e Sugerir Alternativa Homologada
- **Ator:** Colaborador de TI (via API direta ou Agente).
- **Fluxo principal:**
  1. Pedido referencia item com `sanctioned = false` (ex.: `trello gratuito`).
  2. Backend identifica alternativas com `sanctioned = true` e mesma `capability_key` (ex.: `jira software`).
  3. Pedido é persistido como `REJECTED` (`SHADOW_IT_UNSANCTIONED_TOOL`) listando as alternativas homologadas.
- **Exceção (V1):** se a mensagem for uma **pergunta informativa** (*"por que o trello gratuito é bloqueado?"*), aplica-se `UC-12` (nenhuma PO é criada).

### `UC-03` — Priorizar Estoque Interno / Pool de Licenças SaaS
- **Ator:** Colaborador de TI (via API direta ou Agente).
- **Fluxo principal:**
  1. Pedido referencia hardware/periférico (`HARDWARE_STOCK`) ou SaaS (`SAAS_LICENSE_POOL`).
  2. Backend soma `available_quantity` nos depósitos ou contratos compatíveis.
  3. Se `SUM >= quantity`, rejeita compra externa (`INTERNAL_STOCK_OR_LICENSE_AVAILABLE`) indicando os `source_reference` disponíveis.

### `UC-04` — Selecionar Fornecedor Elegível e Melhor Cotação
- **Ator:** Motor determinístico (`OrderService` / `PolicyService`).
- **Fluxo principal:**
  1. Exclui fornecedores `BLOCKED` e valida mínimo de **3 cotações `ACTIVE`**.
  2. Para `SAAS`/`CLOUD`/`SERVICE` com classificação `CONFIDENTIAL` ou `RESTRICTED_PII`, exige certificação InfoSec vigente em UTC (`+ dpa_signed` para PII).
  3. Aplica filtro de SLA (`maxDeliveryDays`) e exige o menor par `(unit_price ASC, delivery_days ASC)`.

### `UC-05` — Decidir Aprovação Humana (Inbox *Master-Detail*)
- **Ator:** `IT_MANAGER` ou `IT_DIRECTOR`.
- **Pré-condições:** Pedido `PENDING_APPROVAL` dentro do TTL (`hold_expires_at > now`).
- **Fluxo principal:**
  1. Aprovador revisa resumo, valor total, `CAPEX`/`OPEX`, regra acionada e validade da reserva.
  2. Aprova (move `reserved -> spent`, `DEBITED`) ou rejeita com motivo (move `reserved -> available`, `RELEASED`).
  3. Grava trilha em `audit_logs`.
- **Exceções:**
  - Autoaprovação (`approver == requester`) → `422` (`SOD_VIOLATION`, auditado sem rollback do log).
  - `IT_MANAGER` tentando decidir pedido `IT_DIRECTOR` → `422` (`INSUFFICIENT_APPROVER_ROLE`).
  - Reserva expirada → `409 Conflict`.
  - Role sem permissão → `403 Forbidden`.

### `UC-06` — Expirar Reserva de Orçamento por TTL
- **Ator:** `BudgetHoldExpirationJob` (`system:budget-hold-expiration`).
- **Fluxo principal:**
  1. Em intervalo configurado (`PT5M`), seleciona lote de POs `PENDING_APPROVAL` vencidas com `FOR UPDATE SKIP LOCKED`.
  2. Trava o `Budget` correspondente, libera reserva (`reserved -> available`), marca `REJECTED` (`BUDGET_HOLD_EXPIRED`), registra `audit_logs` (`EXPIRED`) e incrementa métrica Prometheus.

### `UC-07` — Gerir Cadastros Mestres (Fornecedores, Catálogo e Cotações)
- **Ator:** `IT_DIRECTOR` ou `ADMIN` (escrita); qualquer usuário autenticado (leitura).
- **Fluxo principal:** cria/atualiza fornecedores (status, InfoSec, DPA), itens de catálogo e cotações sem `DELETE` físico; backend calcula `annualTcv` e `infosecEligible` em UTC.
- **Exceções:** usuário comum em `POST`/`PATCH` → `403 Forbidden`; duplicidade → `409 Conflict`; payload inválido → `400`; regra de domínio inválida → `422`.

### `UC-08` — Submeter Pedido em Linguagem Natural (*One-Shot*, Vigente)
- **Ator:** Colaborador de TI autenticado via JWT (`POST /api/agent/orders`).
- **Fluxo principal:** agente interpreta texto livre, consulta catálogo/estoque/cotações/orçamento e invoca `submitPurchaseOrder` no máximo 1 vez; retorno deriva da `PurchaseOrder` persistida. Pedidos incompletos retornam `NEEDS_CLARIFICATION` sem PO.
- **Limitações atuais (endereçadas em `UC-10`..`UC-12`):** sem `conversationId`, busca exata por `item_name`, item inexistente ainda lança `404` na tool e fallback de *Shadow IT* pode disparar em perguntas puras.

### `UC-09` — Consultar Orçamento, Estoque, Pedidos e Auditoria (REST)
- **Ator:** qualquer usuário autenticado (`GET /api/budgets`, `/api/inventory`, `/api/orders`, `/api/audit/**`, `/api/catalog`, `/api/suppliers`).
- **Observação:** `GET /api/orders`, `GET /api/orders/{id}`, `GET /api/audit` e `GET /api/audit/orders/{orderId}` aplicam escopo por `jwt.sub` para usuários comuns (`404` anti-IDOR), com leitura global restrita a papéis privilegiados (`IT_MANAGER`, `IT_DIRECTOR`, `ADMIN`, `OPS`). `GET /api/budgets?department=` impõe escopo por `department_id` (`403` para outro departamento em usuários comuns). A tool `listMyOrders` do agente filtra estritamente pelo solicitante do JWT.

### `UC-10` — Esclarecer Pedido Ambíguo *Multi-Turn* *(Implementado — V1)*
- **Ator:** Colaborador de TI.
- **Fluxo principal:**
  1. Usuário envia *"preciso de monitores para o time de engenharia"*.
  2. Agente busca `"monitores"` de forma flexível (`monitor 27 polegadas`), separa departamento orçamentário (`TI` do JWT) de `beneficiaryTeam` (`engenharia`) e responde `NEEDS_CLARIFICATION` com `conversationId` e chips rápidos (`1 unidade`, `2 unidades`, `3 unidades`).
  3. Usuário responde *"2 unidades, sem pressa"* com o mesmo `conversationId` e nova `Idempotency-Key`.
  4. Backend injeta janela deslizante do histórico, cria PO `PENDING_APPROVAL` (`IT_MANAGER`) com `beneficiaryTeam = "engenharia"` e reserva `(TI, CAPEX)`.
- **Exceções:** outro usuário tentando usar o `conversationId` → `404`; menção explícita a setor externo (`Financeiro`) → `REJECTED` (`DEPARTMENT_NOT_ALLOWED`, zero débito em `TI`).

### `UC-11` — Tratar Item Fora do Catálogo e Solicitar Inclusão *(Implementado — V1/V2)*
- **Ator:** Colaborador de TI.
- **Fluxo principal:**
  1. Usuário envia *"preciso de licenças de windows-server"*.
  2. Normalização transforma em `"windows server"`; busca não encontra match exato.
  3. Agente **não retorna `404`**: informa que não está homologado, lista itens de software próximos e pede edição/quantidade/justificativa (`NEEDS_CLARIFICATION`, zero PO).
  4. Se o agente ainda assim chamar `submitPurchaseOrder`, o backend persiste `REJECTED` (`CATALOG_ITEM_NOT_FOUND`) em vez de lançar `404`.

### `UC-12` — Consultar Informações em Modo *Read-Only* *(Implementado — V1)*
- **Ator:** Colaborador de TI.
- **Fluxo principal:**
  1. Usuário pergunta *"qual meu orçamento?"*, *"existe cabo HDMI no estoque?"*, *"como está meu pedido #12?"*, *"por que o trello gratuito é bloqueado?"* ou hipotéticas (*"Oi, e se eu pedir..."*, *"simular compra de..."*).
  2. `AgentIntentClassifier` classifica como `QUERY` (sem rebaixar locuções operacionais como `"e se possível"`).
  3. Agente executa apenas tools *read-only* isoladas por `ToolContext` (`listMyOrders` filtrado por `jwt.sub`; `getDepartmentBudgets` filtrado por `jwt.department_id`), sem `submitPurchaseOrder` nem `reportPolicyRejection`.
  4. Retorna `responseMode = QUERY`, `status = null`, `purchaseOrderId = null`, cards estruturados e **zero** efeito colateral em `purchase_orders`.

### `UC-13` — Confirmar Pedido via Preview Determinístico (`POST /api/agent/orders/confirm`, *V2*)
- **Ator:** Colaborador de TI.
- **Fluxo principal:**
  1. Quando `requireConfirmationPreview = true` e o pedido exige aprovação humana (ou é *multi-turn*), o backend devolve `CLARIFICATION` (`CONFIRMATION_REQUIRED`) com `confirmationPreview`.
  2. Usuário clica em **"Confirmar envio"** (ou **"Ajustar"**) — UI envia `Idempotency-Key` nova e os campos de binding (`supplierId`, preço, total, `expenseType`, `deliveryDays`, `predictedStatus`, `expectedApproverRole`).
  3. Backend revalida `DepartmentScopeGuard`, expiração da conversa e binding completo (`409 PREVIEW_*_CHANGED` se desatualizado) antes de gravar a PO.

### `UC-14` — Streaming Autenticado de Etapas (`POST /api/agent/orders/stream`, *V2*)
- **Ator:** Colaborador de TI via `fetch()` SSE com `Authorization: Bearer` e `Idempotency-Key`.
- **Fluxo principal:** emite eventos `step` (sem dados sensíveis, com `traceId`/`spanId`) até `result` ou `error` (com `ruleTriggered`). Concorrência protegida por `Semaphore` (`503 STREAM_CAPACITY_EXCEEDED`), timeout `504 GATEWAY_TIMEOUT` e fallback automático apenas para `404`/`405`/`501` ou erro de rede pré-stream.

### `UC-15` — Histórico Entre Sessões e Retenção LGPD (`V3`)
- **Ator:** Colaborador de TI / `ConversationExpirationJob`.
- **Fluxo principal:** sidebar lista conversas paginadas do próprio usuário; reabertura restaura badges (`status`) e cards (`PROCU-34`/`PROCU-35`); titular pode excluir via `DELETE /api/agent/conversations/{id}` (`204`, scrub de `response_payload`). Job automático em 3 estágios expira (`P30D`), purga (`P7D`) preservando chaves fiscais com PO e `audit_logs`, e remove chaves sem PO após `P37D`.

### `UC-16` — Busca Semântica Híbrida no Catálogo (`pgvector`, *V3*)
- **Ator:** Colaborador de TI / `IT_DIRECTOR` ou `ADMIN`.
- **Fluxo principal:** com `CATALOG_EMBEDDINGS_ENABLED=true`, `MasterDataAdminService` indexa embeddings de forma assíncrona pós-commit e `POST /api/catalog/embeddings/reindex` dispara backfill idempotente protegido contra concorrência. `CatalogLookupService.searchCatalogScored` combina score lexical + similaridade de cosseno (índice HNSW), limitando matches puramente vetoriais a `49 < 70`.
