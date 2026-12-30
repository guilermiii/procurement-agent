# Modelo de Dados & Dicionário de Esquema (`V1..V16`)

Representação *as-built* do banco PostgreSQL 17 (`pgvector/pgvector:pg17`) gerenciado via Flyway (`src/main/resources/db/migration/V1..V16`, `ddl-auto: validate`). **Migrations existentes são imutáveis.**

---

## 1. Diagrama Entidade-Relacionamento (`erDiagram`)

```mermaid
erDiagram
    suppliers ||--o{ quotes : "offers"
    suppliers ||--o{ audit_logs : "audited_supplier"
    catalog_items ||--o{ quotes : "quoted_in"
    catalog_items ||--o{ internal_inventory : "stocked_as"
    catalog_items ||--o{ purchase_orders : "ordered_as"
    suppliers ||--o{ purchase_orders : "fulfills"
    purchase_orders ||--o{ idempotency_keys : "deduplicated_by"
    purchase_orders ||--o{ audit_logs : "audited_in"
    purchase_orders ||--o{ agent_messages : "linked_order"
    agent_conversations ||--o{ agent_messages : "contains"
    agent_conversations ||--o{ catalog_inclusion_requests : "originates"
    catalog_items ||--o{ catalog_inclusion_requests : "homologated_to"

    suppliers {
        bigint id PK
        varchar name
        varchar status
        boolean infosec_certified
        date infosec_expires_at
        boolean dpa_signed
        timestamptz created_at
    }
    catalog_items {
        bigint id PK
        varchar item_name
        varchar category
        varchar capability_key
        varchar billing_cycle
        varchar data_classification
        boolean sanctioned
        vector_1536 embedding
        varchar embedding_model
        timestamptz embedding_updated_at
        timestamptz created_at
    }
    quotes {
        bigint id PK
        bigint supplier_id FK
        bigint catalog_item_id FK
        varchar item_name
        numeric_14_2 unit_price
        integer delivery_days
        timestamptz created_at
    }
    internal_inventory {
        bigint id PK
        bigint catalog_item_id FK
        varchar capability_key
        varchar inventory_type
        integer available_quantity
        varchar source_reference
        timestamptz updated_at
    }
    budgets {
        bigint id PK
        varchar department
        varchar expense_type
        numeric_14_2 total_budget
        numeric_14_2 reserved_budget
        numeric_14_2 spent_budget
        numeric_14_2 available_budget
        timestamptz updated_at
    }
    purchase_orders {
        bigint id PK
        varchar idempotency_key
        varchar requester
        varchar department
        varchar beneficiary_team
        bigint catalog_item_id FK
        varchar item_name
        integer quantity
        integer max_delivery_days
        bigint supplier_id FK
        numeric_14_2 unit_price
        numeric_14_2 total_amount
        varchar expense_type
        varchar budget_state
        varchar status
        varchar required_approver_role
        varchar approved_by
        varchar approved_role
        varchar rule_triggered
        text rejection_reason
        timestamptz hold_expires_at
        timestamptz created_at
        timestamptz updated_at
    }
    idempotency_keys {
        varchar idempotency_key PK
        varchar request_hash
        bigint purchase_order_id FK
        integer response_status
        text response_payload
        timestamptz created_at
    }
    audit_logs {
        bigint id PK
        bigint purchase_order_id FK
        varchar requester
        bigint supplier_id FK
        varchar decision
        varchar rule_triggered
        text agent_justification
        integer prompt_tokens
        integer completion_tokens
        numeric_10_6 estimated_cost_usd
        timestamptz created_at
    }
    agent_conversations {
        uuid id PK
        varchar owner_sub
        varchar department
        varchar status
        timestamptz expires_at
        timestamptz created_at
        timestamptz updated_at
    }
    agent_messages {
        bigint id PK
        uuid conversation_id FK
        varchar idempotency_key
        varchar role
        text content
        varchar response_mode
        bigint purchase_order_id FK
        jsonb structured_payload
        integer prompt_tokens
        integer completion_tokens
        numeric_10_6 estimated_cost_usd
        timestamptz created_at
    }
    catalog_inclusion_requests {
        bigint id PK
        varchar item_name
        varchar edition_or_version
        integer estimated_quantity
        text justification
        varchar beneficiary_team
        varchar requester_sub
        varchar department
        uuid conversation_id FK
        varchar status
        text triage_notes
        varchar decided_by
        timestamptz decided_at
        bigint created_catalog_item_id FK
        timestamptz created_at
        timestamptz updated_at
    }
    federated_users {
        bigint id PK
        varchar provider
        varchar provider_subject
        varchar email
        varchar display_name
        varchar app_subject
        varchar department_id
        varchar roles_csv
        boolean active
        timestamptz created_at
        timestamptz last_login_at
        timestamptz updated_at
    }
```

---

## 2. Constraints, Tipos SQL Exatos e Índices Principais

| Tabela | Origem | Constraints e Índices Relevantes |
| :--- | :--- | :--- |
| `suppliers` | `V1`, `V9` | `name UNIQUE`, `status IN ('ACTIVE','BLOCKED')`, `infosec_certified`, `infosec_expires_at DATE`, `dpa_signed` |
| `catalog_items` | `V4`, `V13` | `uk_catalog_items_lower_name` (`LOWER(TRIM(item_name))`), `embedding vector(1536) NULL`, índice parcial HNSW `idx_catalog_items_embedding_hnsw` (`WHERE embedding IS NOT NULL`, `vector_cosine_ops`) |
| `quotes` | `V1`, `V4`, `V15` | `unit_price NUMERIC(14,2) >= 0`, `delivery_days >= 0`, `uk_quotes_supplier_catalog_item (supplier_id, catalog_item_id)`, `idx_quotes_catalog_item_supplier` |
| `internal_inventory` | `V8`, `V15` | `inventory_type` (`HARDWARE_STOCK` / `SAAS_LICENSE_POOL`), `idx_internal_inventory_saas_avail` parcial (`WHERE available_quantity > 0`) |
| `budgets` | `V1`, `V5` | `(department, expense_type) UNIQUE`, `NUMERIC(14,2)`, invariante `total_budget = available_budget + reserved_budget + spent_budget` |
| `purchase_orders` | `V1`, `V4..V7`, `V10`, `V11`, `V15` | `idempotency_key UNIQUE`, `status IN ('APPROVED','PENDING_APPROVAL','REJECTED','NEEDS_CLARIFICATION')`, `beneficiary_team VARCHAR(100) NULL`, `rejection_reason TEXT` (`V4`), `hold_expires_at TIMESTAMPTZ`, `idx_po_requester_status_created` (anti-split 24h, `V7`), `idx_purchase_orders_hold_expiry` parcial (`V10`), `idx_po_created_desc`, `idx_po_requester_created_desc`, `idx_po_status_created_desc` |
| `idempotency_keys` | `V1`, `V4`, `V15` | `idempotency_key PK`, `request_hash VARCHAR(64)`, `response_payload TEXT` (limpo na exclusão/expurgo LGPD), `idx_idempotency_keys_orphan_created` (`WHERE purchase_order_id IS NULL`) |
| `audit_logs` | `V1`, `V15` | `agent_justification TEXT`, `estimated_cost_usd NUMERIC(10,6)`, `idx_audit_logs_po_created` (`WHERE purchase_order_id IS NOT NULL`), `idx_audit_logs_requester_created`, `idx_audit_logs_created_desc` |
| `agent_conversations` | `V11`, `V14`, `V15` | `id UUID PK`, `status IN ('ACTIVE','COMPLETED','EXPIRED')`, `idx_agent_conversations_owner_updated_id` (`V14`; índice legado `V11` removido em `V15`), `idx_agent_conversations_expired_updated` (`V14`), `idx_agent_conversations_expiry` parcial (`WHERE status <> 'EXPIRED'`) |
| `agent_messages` | `V11` | `conversation_id FK ON DELETE CASCADE`, `purchase_order_id FK ON DELETE SET NULL`, `structured_payload JSONB NULL`, `uk_agent_messages_idempotency_role (idempotency_key, role)`, `idx_agent_messages_conv_created` |
| `catalog_inclusion_requests` | `V12`, `V14` | `conversation_id FK ON DELETE SET NULL`, `created_catalog_item_id FK ON DELETE SET NULL`, `status IN ('PENDING_TRIAGE','APPROVED','REJECTED')`, `uk_catalog_inclusion_pending_item` parcial (`PENDING_TRIAGE`, `V14`), `idx_catalog_inclusion_requests_status_created`, `idx_catalog_inclusion_requests_requester` |
| `federated_users` | `V16` | `provider VARCHAR(32) CHECK (provider IN ('GITHUB','GOOGLE'))`, `provider_subject VARCHAR(160)`, `uk_federated_users_provider_subject (provider, provider_subject)`, `uk_federated_users_app_subject (app_subject)`, `department_id DEFAULT 'TI'`, `roles_csv DEFAULT 'ROLE_EMPLOYEE'`, `active DEFAULT TRUE`, índice parcial `idx_federated_users_email` (`ON LOWER(email) WHERE email IS NOT NULL`) |

---

## 3. Ordem Canônica de Locks (Anti-Deadlock)

- **Criação de Pedido (`OrderService.createOrderInternal`):**
  1. `pg_advisory_xact_lock(hashtext(LOWER(TRIM(requester))))`
  2. `SELECT ... FROM budgets WHERE department = ? AND expense_type = ? FOR UPDATE`
- **Decisão Humana (`OrderService.decideApproval`):**
  1. `SELECT ... FROM purchase_orders WHERE id = ? FOR NO KEY UPDATE`
  2. `SELECT ... FROM budgets WHERE department = ? AND expense_type = ? FOR UPDATE`
- **Expiração de *Budget Hold* (`BudgetHoldExpirationJob.expireDueHolds`):**
  1. `SELECT ... FROM purchase_orders WHERE ... FOR UPDATE SKIP LOCKED LIMIT ?`
  2. Agrupamento e lock de `budgets` em ordem crescente determinística `(UPPER(department), expense_type)` (`TreeMap`).
- **Triagem de Inclusão (`CatalogInclusionRequestService.triageRequest`):**
  1. `SELECT ... FROM catalog_inclusion_requests WHERE id = ? FOR UPDATE`.
- **Provisionamento Federado (`FederatedUserService.provisionOrUpdate`):**
  1. Transação isolada (`PROPAGATION_REQUIRES_NEW`) com até `3` tentativas em caso de `DataIntegrityViolationException` (login inicial concorrente), garantindo unicidade de `(provider, provider_subject)` e `app_subject` (`gh.` / `gg.`).
