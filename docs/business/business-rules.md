# Regras de Negócio — IT Procurement Agent (V2)

> **Fonte de verdade operacional:** implementadas de forma 100% determinística em `PolicyService` e `OrderService`.  
> **Referência completa:** [docs/it-procurement-spec.md](../it-procurement-spec.md)

---

## Ordem Determinística de Precedência

### Fase 1 — Pré-Cotação (sem lock de orçamento)
1. **RN-01 (Departamento):** apenas `TI` (case-insensitive) é permitido. Outros departamentos → `REJECTED` (`DEPARTMENT_NOT_ALLOWED`, sem lookup no catálogo).
2. **RN-02 (Catálogo & *Shadow IT*):** item é buscado em `catalog_items` por `LOWER(TRIM(item_name))`. Se `sanctioned = false` → `REJECTED` (`SHADOW_IT_UNSANCTIONED_TOOL`) listando alternativas homologadas da mesma `capability_key`.
3. **RN-03 (Estoque Interno / Pool SaaS):** soma `SUM(available_quantity)` em `internal_inventory` (`HARDWARE_STOCK` para hardware/periféricos; `SAAS_LICENSE_POOL` para SaaS). Se `SUM >= quantity` → `REJECTED` (`INTERNAL_STOCK_OR_LICENSE_AVAILABLE`) listando os `source_reference`.

### Fase 2 — Fornecedor, Cotação, Preço e Locks Financeiros
4. **RN-04 (Fornecedor):** apenas `status = ACTIVE`. Se `supplierId` informado for `BLOCKED` → `REJECTED` (`SUPPLIER_BLOCKED`). Sem cotação para o item → `REJECTED` (`QUOTE_NOT_FOUND_FOR_SUPPLIER`).
5. **RN-06 (Mínimo de 3 Cotações):** exige no mínimo **3 cotações de fornecedores `ACTIVE`**, independente do valor (`MINIMUM_THREE_QUOTES_REQUIRED`).
6. **RN-05 (InfoSec / SOC 2 / LGPD em UTC):** para `SAAS`, `CLOUD` e `SERVICE`:
   - `PUBLIC` / `INTERNAL`: sem exigência extra.
   - `CONFIDENTIAL`: `infosec_certified = true` e `infosec_expires_at >= todayUtc`.
   - `RESTRICTED_PII`: idem + `dpa_signed = true`.
   - Falha → `REJECTED` (`INFOSEC_COMPLIANCE_FAILED`).
7. **RN-07 (SLA & Melhor Cotação):** respeita `maxDeliveryDays` (`SLA_DELIVERY_EXCEEDED`) e exige o par mínimo ótimo `(unit_price ASC, delivery_days ASC)` entre as cotações elegíveis (`SUBOPTIMAL_QUOTE_SELECTED`).
8. **RN-08 (TCV Determinístico):** `ONE_TIME` / `ANNUAL` = `unit_price * quantity`; `MONTHLY` = `unit_price * 12 * quantity`.
9. **RN-09 (Classificação Contábil):** `HARDWARE` com `unit_price >= R$ 1.200,00` → `CAPEX`; demais casos → `OPEX`.

### Locks, Orçamento, Alçada e *Anti-Split PO* (Janela 24h)
10. **Locks Ordenados:** `pg_advisory_xact_lock(hashtext(LOWER(TRIM(requester))))` → `Budget(TI, expense_type) FOR UPDATE`.
11. **RN-10 (Orçamentos & *Budget Hold*):** buckets independentes `(TI, CAPEX)` e `(TI, OPEX)` com invariante `total_budget = available_budget + reserved_budget + spent_budget`.
    - `APPROVED` automático: `available -> spent` (`budget_state = DEBITED`).
    - `PENDING_APPROVAL`: `available -> reserved` (`budget_state = RESERVED`).
    - Decisão humana (`FOR NO KEY UPDATE` na PO antes do `FOR UPDATE` no budget): aprovar move `reserved -> spent` (`DEBITED`); rejeitar move `reserved -> available` (`RELEASED`).
    - Sem saldo disponível → `REJECTED` (`INSUFFICIENT_BUDGET`).
12. **RN-11 & RN-12 (Alçada Multinível + *Anti-Split PO* Monotônico 24h):**
    - `totalAmount > R$ 25.000,00` → `REJECTED` (`EXCEEDS_MAX_LIMIT`)
    - `cumulative24h > R$ 25.000,00` → `REJECTED` (`ANTI_SPLIT_24H_MAX_LIMIT_EXCEEDED`)
    - `totalAmount > R$ 5.000,00` → `PENDING_APPROVAL` / `IT_DIRECTOR` (`DIRECTOR_APPROVAL_UP_TO_25000`)
    - `cumulative24h > R$ 5.000,00` → `PENDING_APPROVAL` / `IT_DIRECTOR` (`ANTI_SPLIT_24H_DIRECTOR_THRESHOLD_EXCEEDED`)
    - `totalAmount > R$ 500,00` → `PENDING_APPROVAL` / `IT_MANAGER` (`MANAGER_APPROVAL_UP_TO_5000`)
    - `quantity > 1` → `PENDING_APPROVAL` / `IT_MANAGER` (`MULTIPLE_UNITS_REQUIRE_APPROVAL`)
    - `cumulative24h > R$ 500,00` → `PENDING_APPROVAL` / `IT_MANAGER` (`ANTI_SPLIT_24H_THRESHOLD_EXCEEDED`)
    - Caso contrário → `APPROVED` (`AUTO_APPROVAL_UP_TO_500`).

---

## Governança Transversal

- **RN-13 (*SoD*):** solicitante nunca pode aprovar/rejeitar o próprio pedido (`APPROVAL_DENIED` / `SOD_VIOLATION`, HTTP `422`, `noRollbackFor`).
- **RN-14 (Hierarquia de Cargo):** `IT_DIRECTOR > IT_MANAGER`. `IT_MANAGER` tentando decidir pedido de `IT_DIRECTOR` → `APPROVAL_DENIED` / `INSUFFICIENT_APPROVER_ROLE`, HTTP `422`.
- **RN-15 (Idempotência):** `Idempotency-Key` + `SHA-256` canônico (`AGENT|` e `ORDER|`). Mesmo hash → `200 OK`; payload divergente → `409 Conflict`.
- **RN-16 (Auditoria):** toda decisão grava em `audit_logs` com tokens e custo estimado em USD.
