# Tabelas de Decisão — Procurement Agent

Matrizes determinísticas *as-built* extraídas diretamente de `PolicyService`, `OrderService`, `DepartmentScopeGuard` e `AgentIntentClassifier` (schema `V1..V17`). Complementam [business-rules.md](business-rules.md) e o catálogo gerado [rule-catalog.md](rule-catalog.md).

---

## 1. Alçada Multinível (`DoA`), Teto, Saldo e Anti-Split 24h (`RN-10`..`RN-12`)

Ordem exata de avaliação em `PolicyService.evaluateWithDoA` (primeira linha verdadeira vence):

| Ordem | Condição | Status Resultante | `requiredApproverRole` | `budget_state` / Efeito | `ruleTriggered` |
| :---: | :--- | :--- | :--- | :--- | :--- |
| 1 | `department != TI` (case-insensitive) | `REJECTED` | `null` | Sem efeito | `DEPARTMENT_NOT_ALLOWED` |
| 2 | `totalAmount == null` ou `<= 0` | `REJECTED` | `null` | Sem efeito | `INVALID_ORDER_AMOUNT` |
| 3 | `supplier.status != ACTIVE` | `REJECTED` | `null` | Sem efeito | `SUPPLIER_BLOCKED` |
| 4 | `activeQuotesCount < 3` | `REJECTED` | `null` | Sem efeito | `MINIMUM_THREE_QUOTES_REQUIRED` |
| 5 | `totalAmount > R$ 25.000,00` | `REJECTED` | `null` | Sem efeito | `EXCEEDS_MAX_LIMIT` |
| 6 | `cumulative24h > R$ 25.000,00` | `REJECTED` | `null` | Sem efeito | `ANTI_SPLIT_24H_MAX_LIMIT_EXCEEDED` |
| 7 | `totalAmount > availableBudget` | `REJECTED` | `null` | Sem efeito | `INSUFFICIENT_BUDGET` |
| 8 | `totalAmount > R$ 5.000,00` | `PENDING_APPROVAL` | `IT_DIRECTOR` | `RESERVED` (+ TTL `PT24H`) | `DIRECTOR_APPROVAL_UP_TO_25000` |
| 9 | `cumulative24h > R$ 5.000,00` | `PENDING_APPROVAL` | `IT_DIRECTOR` | `RESERVED` (+ TTL `PT24H`) | `ANTI_SPLIT_24H_DIRECTOR_THRESHOLD_EXCEEDED` |
| 10 | `totalAmount > R$ 2.000,00` | `PENDING_APPROVAL` | `IT_MANAGER` | `RESERVED` (+ TTL `PT24H`) | `MANAGER_APPROVAL_UP_TO_5000` |
| 11 | `cumulative24h > R$ 2.000,00` | `PENDING_APPROVAL` | `IT_MANAGER` | `RESERVED` (+ TTL `PT24H`) | `ANTI_SPLIT_24H_MANAGER_THRESHOLD_EXCEEDED` |
| 12 | `totalAmount > R$ 500,00` | `PENDING_APPROVAL` | `IT_COORDINATOR` | `RESERVED` (+ TTL `PT24H`) | `COORDINATOR_APPROVAL_UP_TO_2000` |
| 13 | `quantity > 1` | `PENDING_APPROVAL` | `IT_COORDINATOR` | `RESERVED` (+ TTL `PT24H`) | `MULTIPLE_UNITS_REQUIRE_APPROVAL` |
| 14 | `cumulative24h > R$ 500,00` | `PENDING_APPROVAL` | `IT_COORDINATOR` | `RESERVED` (+ TTL `PT24H`) | `ANTI_SPLIT_24H_THRESHOLD_EXCEEDED` |
| 15 | Caso contrário (`total <= 500`, `qty == 1`, `24h <= 500`) | `APPROVED` | `null` | `DEBITED` (`available -> spent`) | `AUTO_APPROVAL_UP_TO_500` |

> `cumulative24h = recentSpend24h + totalAmount`, onde `recentSpend24h` soma pedidos `APPROVED` e `PENDING_APPROVAL` do mesmo `requester` nas últimas 24h (`pg_advisory_xact_lock` garante serialização por solicitante).

---

## 2. Cálculo de TCV (`RN-08`) e Classificação Contábil (`RN-09`)

| `billing_cycle` | Fórmula de `totalAmount` (TCV) |
| :--- | :--- |
| `ONE_TIME` | `unitPrice * quantity` |
| `ANNUAL` | `unitPrice * quantity` |
| `MONTHLY` | `unitPrice * 12 * quantity` |

| `category` | `unitPrice` | `expense_type` |
| :--- | :--- | :--- |
| `HARDWARE` | `>= R$ 1.200,00` | `CAPEX` |
| `HARDWARE` | `< R$ 1.200,00` | `OPEX` |
| `PERIPHERAL`, `SAAS`, `CLOUD`, `SERVICE` | Qualquer | `OPEX` |

---

## 3. Gate de Conformidade InfoSec / SOC 2 / LGPD (`RN-05`, UTC)

| `category` | `data_classification` | Exige `infosec_certified = true` + `infosec_expires_at >= todayUtc`? | Exige `dpa_signed = true`? | Falha |
| :--- | :--- | :---: | :---: | :--- |
| `HARDWARE`, `PERIPHERAL` | Qualquer | Não | Não | — |
| `SAAS`, `CLOUD`, `SERVICE` | `PUBLIC`, `INTERNAL` | Não | Não | — |
| `SAAS`, `CLOUD`, `SERVICE` | `CONFIDENTIAL` | **Sim** | Não | `INFOSEC_COMPLIANCE_FAILED` |
| `SAAS`, `CLOUD`, `SERVICE` | `RESTRICTED_PII` | **Sim** | **Sim** | `INFOSEC_COMPLIANCE_FAILED` |

---

## 4. Priorização de Estoque Interno / Pool SaaS (`RN-03`)

| `category` | `inventory_type` | Chave de Agrupamento | Regra de Bloqueio |
| :--- | :--- | :--- | :--- |
| `HARDWARE`, `PERIPHERAL` | `HARDWARE_STOCK` | `catalog_item_id` | Se `SUM(available_quantity) >= quantity` → `REJECTED` (`INTERNAL_STOCK_OR_LICENSE_AVAILABLE`) |
| `SAAS` (homologado) | `SAAS_LICENSE_POOL` | `capability_key` | Se `SUM(available_quantity) >= quantity` → `REJECTED` (`INTERNAL_STOCK_OR_LICENSE_AVAILABLE`) |
| `CLOUD`, `SERVICE` | — | — | Não consulta estoque interno |

---

## 5. Classificação de Intenção (`AgentIntentClassifier`, `RN-21`)

| Condição (normalizada sem acentos / `NFKC` / sem `\p{Cf}`) | `AgentResponseMode` | Tools Liberadas |
| :--- | :--- | :--- |
| Mensagem nula ou em branco | `QUERY` | Apenas *read-only* |
| Contém `?` | `QUERY` | Apenas *read-only* |
| Marcador interrogativo/condicional (`se eu/nos`, `caso eu`, `posso/poderia`, `por que`, `quanto custa/sai`, `qual/quais`, `existe`, `tem estoque`, `vai ser bloqueado`, `como funciona/esta`, `o que e`, `simular compra`, `rola/da pra`, `e se ...`, `porque`) | `QUERY` | Apenas *read-only* |
| Locução operacional (`e se possivel`, `e se der`, `e se puder`, `e se necessario`, `e se for o caso`) sem outro gatilho | `TRANSACTION` | *Read-only* + `submitPurchaseOrder` + `reportPolicyRejection` |
| Lookup informativo (`meus pedidos`, `status do pedido`, `historico de pedidos`, `listar/consultar/ver/mostrar ...`, `meu/nosso orcamento`, `saldo do orcamento`, `verba/saldo opex/capex/ti`, `duvida`, `ajuda`, saudação pura) | `QUERY` | Apenas *read-only* |
| Demais mensagens operacionais | `TRANSACTION` | *Read-only* + `submitPurchaseOrder` + `reportPolicyRejection` |

---

## 6. Escopo Departamental e `beneficiaryTeam` (`DepartmentScopeGuard`, `RN-22`)

| Lista / Regra | Valores exatos no código (`DepartmentScopeGuard.java`) |
| :--- | :--- |
| **Setores externos bloqueados (`17`)** | `diretoria financeira`, `recursos humanos`, `financeiro`, `finance`, `contabilidade`, `juridico`, `legal`, `marketing`, `comercial`, `compras`, `vendas`, `operacoes`, `logistica`, `tesouraria`, `facilities`, `rh`, `hr` |
| **Exceção técnica preservada** | `(sistema\|modulo\|plataforma\|api) de compras` (removida antes da checagem de setores externos) |
| **Subtimes de TI (`beneficiaryTeam`, `11`)** | `infraestrutura`, `engenharia`, `plataforma`, `seguranca`, `suporte`, `produto`, `devops`, `dados`, `infra`, `sre`, `qa` |
| **Normalização anti-evasão** | Remoção de `\p{Cf}` → `NFKC` → *folding* de homógrafos cirílicos/gregos **antes** de `toLowerCase(Locale.ROOT)` → `NFD` sem acentos; varredura extra em segmentos revertidos por controles bidi (`\u202A`–`\u202E`, `\u2066`–`\u2069`). |

---

## 7. Aprovação Humana (HITL), SoD e Hierarquia (`RN-13`, `RN-14`, `RN-17`)

| Condição em `OrderService.decideApproval` | HTTP / Efeito | `ruleTriggered` |
| :--- | :--- | :--- |
| PO já `REJECTED` com `BUDGET_HOLD_EXPIRED` | `409 Conflict` *(sem propriedade `ruleTriggered`)* | — |
| Decisão repetida na mesma direção (`APPROVED` / `REJECTED`) | `200 OK` (idempotente) | *(mantém anterior)* |
| PO fora de `PENDING_APPROVAL` ou `hold_expires_at <= now` | `409 Conflict` | — |
| `approver == requester` (case-insensitive) | `422 Unprocessable Entity` (`noRollbackFor`, audit `APPROVAL_DENIED`) | `SOD_VIOLATION` |
| `requiredApproverRole == null \|\| approverRole == null \|\| !approverRole.canDecide(requiredApproverRole)` (`IT_DIRECTOR > IT_MANAGER > IT_COORDINATOR`) | `422 Unprocessable Entity` (`noRollbackFor`, audit `APPROVAL_DENIED`) | `INSUFFICIENT_APPROVER_ROLE` |
| Aprovado (`approved = true`) | `200 OK`, `reserved -> spent` (`DEBITED`), audit `APPROVED` | `HUMAN_APPROVED` |
| Rejeitado (`approved = false`) | `200 OK`, `reserved -> available` (`RELEASED`), audit `REJECTED` | `HUMAN_REJECTED` |
