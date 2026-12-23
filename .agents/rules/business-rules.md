# Regras de Negócio — Procurement Agent (MVP)

Toda regra crítica abaixo deve ser aplicada de forma **determinística em código Java** (nunca apenas no prompt do LLM).

## 1. Fornecedores e Cotações
- Só é permitido comprar de fornecedores com status `ACTIVE` (status `BLOCKED` resulta em `REJECTED`).
- Comparar até 3 cotações priorizando **menor preço**, respeitando o prazo máximo solicitado.

## 2. Departamento e Orçamento
- Departamento único no MVP: **`TI`**, com saldo disponível (`available_budget`).
- Se o valor total do pedido for maior que `available_budget` → `REJECTED` (`"Orçamento insuficiente"`).

## 3. Alçada de Aprovação (*Human-in-the-Loop*)
- **Até R$ 500,00:** aprovação automática (`APPROVED`).
- **De R$ 500,01 até R$ 5.000,00:** pausa e exige aprovação humana (`PENDING_APPROVAL`).
- **Acima de R$ 5.000,00:** fora da alçada permitida no MVP → `REJECTED`.

## 4. Idempotência e Falhas
- Todo pedido exige `Idempotency-Key`.
- Mesma chave + mesmo payload → retorna o pedido existente sem duplicar nem debitar saldo novamente.
- Mesma chave + payload diferente → retorna `409 Conflict`.

## 5. Auditoria Obrigatória
- Toda decisão (`APPROVED`, `PENDING_APPROVAL`, `REJECTED` e aprovação/rejeição humana) grava em `audit_logs`: solicitante, fornecedor escolhido, regra acionada, justificativa do agente, tokens e custo estimado.
