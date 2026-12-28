# Casos de Uso — Procurement Agent

Catálogo estruturado de casos de uso cobrindo o comportamento **vigente** (`UC-01`..`UC-09`) e o escopo **conversacional V1** planejado em [conversational-agent.md](../prd/conversational-agent.md) (`UC-10`..`UC-12`; spec local: `docs/specs/conversational-agent-spec.md`).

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
| `UC-10` | Esclarecer pedido ambíguo *multi-turn* (*"monitores"*) | Colaborador de TI | PRD `RF-02`, `RF-04`, `RF-05`, `RF-06` | Planejado (V1) |
| `UC-11` | Tratar item fora do catálogo sem `404` (*"windows-server"*) | Colaborador de TI / Compras | PRD `RF-02`, `RF-07` (V2 ticket) | Planejado (V1/V2) |
| `UC-12` | Responder consultas *read-only* sem efeito colateral | Colaborador de TI | PRD `RF-01`, `RF-03` | Planejado (V1) |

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
- **Observação:** `GET /api/orders` atualmente tem escopo global (não filtrado por `jwt.sub`); no V1, a tool `listMyOrders` do agente filtrará estritamente pelo solicitante do JWT.

### `UC-10` — Esclarecer Pedido Ambíguo *Multi-Turn* *(Planejado — V1)*
- **Ator:** Colaborador de TI.
- **Fluxo principal:**
  1. Usuário envia *"preciso de monitores para o time de engenharia"*.
  2. Agente busca `"monitores"` de forma flexível (`monitor 27 polegadas`), separa departamento orçamentário (`TI` do JWT) de `beneficiaryTeam` (`engenharia`) e responde `NEEDS_CLARIFICATION` com `conversationId` e chips rápidos (`1 unidade`, `2 unidades`, `3 unidades`).
  3. Usuário responde *"2 unidades, sem pressa"* com o mesmo `conversationId` e nova `Idempotency-Key`.
  4. Backend injeta janela deslizante do histórico, cria PO `PENDING_APPROVAL` (`IT_MANAGER`) com `beneficiaryTeam = "engenharia"` e reserva `(TI, CAPEX)`.
- **Exceções:** outro usuário tentando usar o `conversationId` → `404`; menção explícita a setor externo (`Financeiro`) → `REJECTED` (`DEPARTMENT_NOT_ALLOWED`, zero débito em `TI`).

### `UC-11` — Tratar Item Fora do Catálogo sem `404` *(Planejado — V1; ticket estruturado em V2)*
- **Ator:** Colaborador de TI.
- **Fluxo principal:**
  1. Usuário envia *"preciso de licenças de windows-server"*.
  2. Normalização transforma em `"windows server"`; busca não encontra match exato.
  3. Agente **não retorna `404`**: informa que não está homologado, lista itens de software próximos e pede edição/quantidade/justificativa (`NEEDS_CLARIFICATION`, zero PO).
  4. Se o agente ainda assim chamar `submitPurchaseOrder`, o backend persiste `REJECTED` (`CATALOG_ITEM_NOT_FOUND`) em vez de lançar `404`.

### `UC-12` — Consultar Informações em Modo *Read-Only* *(Planejado — V1)*
- **Ator:** Colaborador de TI.
- **Fluxo principal:**
  1. Usuário pergunta *"qual meu orçamento?"*, *"existe cabo HDMI no estoque?"*, *"como está meu pedido #12?"* ou *"por que o trello gratuito é bloqueado?"*.
  2. `AgentIntentClassifier` classifica como `QUERY` (precedência sobre verbos de compra em perguntas/hipóteses).
  3. Agente executa apenas tools *read-only* isoladas por `ToolContext` (`listMyOrders` filtrado por `jwt.sub`; `getDepartmentBudgets` filtrado por `jwt.department_id`).
  4. Retorna `responseMode = QUERY`, `status = null`, `purchaseOrderId = null`, cards estruturados e **zero** efeito colateral em `purchase_orders`.
