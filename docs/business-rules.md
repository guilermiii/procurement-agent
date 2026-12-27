# Especificação de Regras de Negócio — Procurement Agent (MVP)

## 1. Visão Geral

Este documento consolida todas as regras de negócio vigentes do **Procurement Agent** no escopo do MVP.

> **Princípio Arquitetural:** Toda regra crítica de decisão, validação financeira, idempotência e auditoria deve ser aplicada de forma **determinística em código Java** (nunca confiada exclusivamente ao prompt do LLM). O LLM atua apenas como interface de apoio e justificativa textual; a decisão final (`APPROVED`, `PENDING_APPROVAL`, `REJECTED`) é sempre produzida pelo motor de regras da aplicação.

---

## 2. Regras de Negócio

### RN-01 — Departamento Único no MVP
- **Descrição:** Apenas requisições vinculadas ao departamento **`TI`** são permitidas no MVP.
- **Critérios de aceite:**
  - Requisição com `department == "TI"` segue para as próximas validações.
  - Requisição com qualquer outro departamento (nulo, vazio ou diferente de `"TI"`) deve ser imediatamente classificada como `REJECTED`.

### RN-02 — Status do Fornecedor
- **Descrição:** Só é permitido comprar de fornecedores com status **`ACTIVE`**.
- **Critérios de aceite:**
  - Fornecedor com status `ACTIVE` está elegível para seleção e cotação.
  - Fornecedor com status `BLOCKED` (ou qualquer status diferente de `ACTIVE`) não pode ser selecionado; caso seja o fornecedor alvo ou não haja alternativa elegível, a decisão deve ser `REJECTED`.

### RN-03 — Validação de Orçamento Disponível
- **Descrição:** O valor total do pedido (`totalAmount`) é validado diretamente contra o saldo disponível (`available_budget`) do departamento `TI`. **Não há orçamento reservado (*Budget Hold*) no MVP.**
- **Critérios de aceite:**
  - Se `totalAmount > available_budget`, o pedido deve ser classificado como `REJECTED` com justificativa `"Orçamento insuficiente"`.
  - Se `totalAmount <= available_budget`, o pedido segue para avaliação de alçada.
  - O débito de `available_budget` ocorre somente na efetivação da aprovação (`APPROVED` automático ou aprovação humana concluída).

### RN-04 — Alçadas de Aprovação (*Human-in-the-Loop*)
- **Descrição:** A decisão de aprovação depende do valor total do pedido (`totalAmount`), combinada com a regra de quantidade (**RN-07**) e demais pré-condições válidas.
- **Faixas:**
  - **Até `R$ 500,00`:** elegível para `APPROVED` (aprovação automática), desde que `quantity == 1` (**RN-07**) e todas as demais regras estejam satisfeitas.
  - **De `R$ 500,01` até `R$ 5.000,00`:** exige aprovação humana (`PENDING_APPROVAL`).
  - **Acima de `R$ 5.000,00`:** fora da alçada permitida no MVP → `REJECTED`.
- **Critérios de aceite:**
  - Limites de faixa são inclusivos conforme especificado (`<= 500.00`, `500.01..5000.00`, `> 5000.00`).
  - Pedidos em `PENDING_APPROVAL` não debitam o orçamento até que a aprovação humana seja confirmada.

### RN-05 — Idempotência
- **Descrição:** Todo pedido exige o header `Idempotency-Key` acompanhado do hash **SHA-256** do payload para evitar duplicidade de pedidos e débitos indevidos.
- **Critérios de aceite:**
  - Requisição sem `Idempotency-Key` deve ser rejeitada na camada de entrada.
  - Mesma `Idempotency-Key` + **mesmo payload** (mesmo hash SHA-256) → retorna o pedido existente, sem duplicar registro e sem debitar saldo novamente.
  - Mesma `Idempotency-Key` + **payload diferente** (hash SHA-256 divergente) → retorna **`409 Conflict`**.
  - Aprovação humana também deve ser idempotente: chamadas repetidas de aprovação sobre o mesmo pedido debitam `available_budget` **uma única vez**.

### RN-06 — Auditoria Obrigatória (`audit_logs`)
- **Descrição:** Toda decisão do sistema (automática ou humana) deve gerar um registro imutável na tabela `audit_logs`.
- **Campos obrigatórios registrados:**
  - Solicitante
  - Fornecedor escolhido (quando aplicável)
  - Decisão (`APPROVED`, `PENDING_APPROVAL`, `REJECTED` e decisões de aprovação/rejeição humana)
  - Regra acionada
  - Justificativa textual
  - Tokens consumidos (LLM)
  - Custo estimado (LLM)
- **Critérios de aceite:**
  - Nenhuma transição de status de pedido ocorre sem a persistência correspondente em `audit_logs`.

### RN-07 — Limite de Quantidade para Aprovação Automática
- **Descrição:** O agente só pode autoaprovar (`APPROVED`) **1 unidade** de um item (`quantity == 1`), mesmo que unidades adicionais venham de fornecedores diferentes.
- **Critérios de aceite:**
  - Se `quantity == 1` e `totalAmount <= R$ 500,00` (com demais regras válidas) → `APPROVED`.
  - Se `quantity > 1` e `totalAmount <= R$ 5.000,00` (com demais regras válidas) → `PENDING_APPROVAL` (exige aprovação humana).
  - Se `quantity > 1` e `totalAmount > R$ 5.000,00` → `REJECTED` (**RN-04**).

### RN-08 — SLA / Prazo de Entrega (Critério de Seleção e Desempate)
- **Descrição:** Entre os fornecedores `ACTIVE` com cotação válida para o item, a seleção deve priorizar o **menor preço**; em caso de empate de preço, deve escolher o **menor prazo de entrega (`delivery_days`)**, sempre respeitando o prazo máximo solicitado pelo requisitante.
- **Critérios de aceite:**
  - Cotações com `delivery_days` superior ao prazo máximo solicitado são desconsideradas como fora do SLA.
  - Entre as cotações dentro do SLA: `ORDER BY price ASC, delivery_days ASC`.
  - Se nenhuma cotação atender ao prazo máximo solicitado (ou às regras de fornecedor/quantidade mínima de cotações), a requisição deve ser `REJECTED`.

### RN-09 — Mínimo de 3 Cotações Obrigatórias
- **Descrição:** Independentemente do valor do pedido, o item precisa possuir pelo menos **3 cotações de fornecedores `ACTIVE`** cadastradas.
- **Critérios de aceite:**
  - Menos de 3 cotações de fornecedores `ACTIVE` → `REJECTED`.
  - Cotações de fornecedores `BLOCKED` não contam para o mínimo exigido de 3.
  - A regra aplica-se inclusive a pedidos de baixo valor (`<= R$ 500,00`).

---

## 3. Matriz de Decisão Resumida

| Cenário / Condição | Regra Principal | Decisão |
| :--- | :--- | :--- |
| Departamento `!= TI` | RN-01 | `REJECTED` |
| Fornecedor `!= ACTIVE` (ex.: `BLOCKED`) | RN-02 | `REJECTED` |
| Menos de 3 cotações de fornecedores `ACTIVE` | RN-09 | `REJECTED` |
| Nenhuma cotação atende ao prazo máximo solicitado | RN-08 | `REJECTED` |
| `totalAmount > available_budget` | RN-03 | `REJECTED` (`"Orçamento insuficiente"`) |
| `totalAmount > R$ 5.000,00` | RN-04 | `REJECTED` |
| `totalAmount <= R$ 500,00` **E** `quantity == 1` (demais regras OK) | RN-04, RN-07 | `APPROVED` |
| `totalAmount <= R$ 500,00` **E** `quantity > 1` (demais regras OK) | RN-07 | `PENDING_APPROVAL` |
| `R$ 500,01 <= totalAmount <= R$ 5.000,00` (demais regras OK) | RN-04 | `PENDING_APPROVAL` |
| Mesma `Idempotency-Key` + mesmo hash SHA-256 | RN-05 | Retorna pedido existente (sem duplicar/debitar) |
| Mesma `Idempotency-Key` + hash SHA-256 diferente | RN-05 | `409 Conflict` |

> **Observação:** Em qualquer decisão (`APPROVED`, `PENDING_APPROVAL`, `REJECTED` ou ação humana), o registro em `audit_logs` é obrigatório (**RN-06**).

---

## 4. Fora de Escopo no MVP

Os itens abaixo **não** fazem parte do escopo atual do MVP:
- **Orçamento reservado (*Budget Hold*)** para pedidos em `PENDING_APPROVAL`.
- **Múltiplos departamentos** ou centros de custo além de `TI`.
- **Aprovação de pedidos acima de `R$ 5.000,00`** (nem mesmo via aprovação humana).
- **Fluxo de alçada multinível** (ex.: múltiplos aprovadores sequenciais ou por cargo).
- **Autoaprovação de múltiplos itens/unidades** (`quantity > 1`), mesmo distribuídos entre fornecedores distintos.
- **Exceção para compra emergencial com menos de 3 cotações.**
