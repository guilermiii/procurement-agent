# Regras de Negócio — Procurement Agent (MVP)

Toda regra crítica abaixo deve ser aplicada de forma **determinística em código Java** (nunca apenas no prompt do LLM).

## 1. Fornecedores e Cotações
- Só é permitido comprar de fornecedores com status `ACTIVE` (status `BLOCKED` resulta em `REJECTED`).
- **Mínimo de 3 cotações obrigatórias** de fornecedores `ACTIVE` para o item, **independente do valor** (menos de 3 → `REJECTED`).
- Critério de escolha / SLA: priorizar **menor preço**; em caso de empate, **menor prazo de entrega (`delivery_days`)**, respeitando o prazo máximo solicitado.

## 2. Departamento e Orçamento
- Departamento único no MVP: **`TI`**, com saldo disponível (`available_budget`).
- **Sem orçamento reservado (*Budget Hold*)** no MVP.
- Se o valor total do pedido for maior que `available_budget` → `REJECTED` (`"Orçamento insuficiente"`).

## 3. Alçada de Aprovação (*Human-in-the-Loop*)
- **Até R$ 500,00 E `quantity == 1`:** aprovação automática (`APPROVED`).
- **Quantidade > 1** (mesmo de fornecedor diferente) ou valor de **R$ 500,01 até R$ 5.000,00:** pausa e exige aprovação humana (`PENDING_APPROVAL`).
- **Acima de R$ 5.000,00:** fora da alçada permitida no MVP → `REJECTED`.

## 4. Idempotência e Falhas
- Todo pedido exige `Idempotency-Key`.
- Mesma chave + mesmo payload → retorna o pedido existente sem duplicar nem debitar saldo novamente.
- Mesma chave + payload diferente → retorna `409 Conflict`.

## 5. Auditoria Obrigatória
- Toda decisão (`APPROVED`, `PENDING_APPROVAL`, `REJECTED` e aprovação/rejeição humana) grava em `audit_logs`: solicitante, fornecedor escolhido, regra acionada, justificativa do agente, tokens e custo estimado.
