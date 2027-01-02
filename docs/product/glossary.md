# Glossário de Domínio — Procurement Agent

Definições canônicas dos termos de negócio, governança e IA utilizados nos PRDs, ADRs, specs e código do **Procurement Agent**.

| Termo | Definição no Contexto do Projeto |
| :--- | :--- |
| **Anti-Split 24h** | Regra determinística (`RN-10`..`RN-12`) que soma pedidos `APPROVED` e `PENDING_APPROVAL` do mesmo solicitante nas últimas 24h para impedir fracionamento de compras visando burlar alçadas. |
| **`beneficiaryTeam`** | Time/squad interno de TI que usará o item (ex.: `engenharia`, `dados`, `infra`). É metadado informativo (`purchase_orders.beneficiary_team`, `V11`); o orçamento continua sendo debitado do departamento `TI` do JWT. |
| **Budget Hold** | Reserva temporária de orçamento (`available -> reserved`, `budget_state = RESERVED`) criada enquanto um pedido aguarda aprovação humana, com expiração automática após TTL (`hold_expires_at`, default `PT24H`). |
| **CAPEX** | *Capital Expenditure* — investimento patrimonial. Aqui, itens `HARDWARE` com `unit_price >= R$ 1.200,00`. Possui bucket orçamentário independente de `OPEX`. |
| **`capability_key`** | Chave funcional do catálogo (ex.: `project_management`) usada para agrupar itens equivalentes — permite indicar alternativas homologadas ao bloquear *Shadow IT* e compartilhar pool de licenças SaaS. |
| **DoA (Alçada / Delegation of Authority)** | Matriz multinível de aprovação: até `R$ 500,00`, `qty = 1` e acumulado 24h `<= R$ 500,00` → automático; `R$ 500,01..2.000,00` (ou `qty > 1` ou acumulado 24h `> R$ 500,00`) → `IT_COORDINATOR`; `R$ 2.000,01..5.000,00` (ou acumulado 24h `> R$ 2.000,00`) → `IT_MANAGER`; `R$ 5.000,01..25.000,00` (ou acumulado 24h `> R$ 5.000,00`) → `IT_DIRECTOR`; acima de `R$ 25.000,00` (isolado ou 24h) → `REJECTED`. |
| **DPA (*Data Processing Agreement*)** | Acordo de tratamento de dados (LGPD). Obrigatório (`dpa_signed = true`) para fornecedores de `SAAS`/`CLOUD`/`SERVICE` que manipulam dados `RESTRICTED_PII`. |
| **Eval (Avaliação de IA)** | Execução controlada do `golden-dataset.json` contra o LLM real (`mvn test -Dgroups=eval`) para medir acurácia, custo e regressões de prompt/tools. Isolada do CI padrão (custo zero). |
| **HITL (*Human-in-the-Loop*)** | Aprovação ou rejeição humana obrigatória para pedidos fora da faixa de aprovação automática (`IT_COORDINATOR` / `IT_MANAGER` / `IT_DIRECTOR`). |
| **Idempotência (`Idempotency-Key`)** | Garantia de que a criação inicial em `POST /api/orders` retorne `201 Created`, retries com mesmo hash canônico SHA-256 retornem replay `200 OK` sem duplicar pedidos/reservas/mensagens, e payloads divergentes retornem `409 Conflict`. Em `decideApproval`, repetir decisão na mesma direção também é idempotente. |
| **InfoSec Compliance** | Gate determinístico (`RN-05`) em UTC que exige certificação SOC 2 válida (`infosec_certified = true` e `infosec_expires_at >= todayUtc`) para serviços/SaaS/cloud `CONFIDENTIAL` ou `RESTRICTED_PII`. |
| **OPEX** | *Operational Expenditure* — despesa de custeio operacional (periféricos, SaaS, cloud, serviços e hardware `< R$ 1.200,00`). |
| **HNSW** | *Hierarchical Navigable Small World* — índice vetorial aproximado no `pgvector` (`V13`, `idx_catalog_items_embedding_hnsw` parcial para `WHERE embedding IS NOT NULL` com `vector_cosine_ops`). |
| **`pgvector`** | Extensão PostgreSQL 17 (`pgvector/pgvector:pg17`) usada para armazenar e consultar embeddings `vector(1536)` do catálogo (feature flag `CATALOG_EMBEDDINGS_ENABLED`). |
| **Pool de Licenças SaaS** | Quantidade de licenças já adquiridas e disponíveis para reuso interno (`internal_inventory`, `inventory_type = SAAS_LICENSE_POOL`), aplicada apenas a itens SaaS homologados (`sanctioned = true`). |
| **`quickReplies`** | Chips clicáveis de resposta rápida na UI de chat (V1), sempre gerados por templates determinísticos do backend (nunca texto livre do LLM), enviando novo turno com o mesmo `conversationId` e nova `Idempotency-Key`. |
| **`reportPolicyRejection`** | Tool estruturada de recusa determinística com *allowlist* fechada de códigos de política (exclui `APPROVED`/`PENDING_APPROVAL`, bloqueada em `QUERY`), substituindo qualquer regex em texto livre do LLM. |
| **`responseMode`** | Modo de resposta do agente: `QUERY` (consulta *read-only*, `status = null`, zero PO), `TRANSACTION` (pedido submetido/avaliado com PO persistida ou recusa determinística) ou `CLARIFICATION` (pedido incompleto, preview de confirmação ou item ausente sem `404`, zero PO). |
| **SSE (`fetch` Streaming)** | *Server-Sent Events* via `POST /api/agent/orders/stream` (`SseEmitter`), consumido com `fetch()` + `ReadableStream` para enviar `Authorization: Bearer` e `Idempotency-Key` em headers (nunca na query string). |
| **`STALE_PREVIEW_RULES`** | Conjunto dos 6 códigos `409 Conflict` emitidos quando o estado real diverge do preview (`PREVIEW_PRICE_CHANGED`, `PREVIEW_SUPPLIER_CHANGED`, `PREVIEW_EXPENSE_TYPE_CHANGED`, `PREVIEW_DELIVERY_CHANGED`, `PREVIEW_STATUS_CHANGED`, `PREVIEW_APPROVER_CHANGED`). |
| **Shadow IT** | Ferramenta ou software solicitado sem homologação de TI (`sanctioned = false`, ex.: `trello gratuito`). Bloqueada deterministicamente com indicação das alternativas homologadas. |
| **SoD (*Segregation of Duties*)** | Segregação de Funções (`RN-13`): o solicitante nunca pode aprovar ou rejeitar o próprio pedido (`422 SOD_VIOLATION`). |
| **TCV (*Total Contract Value*)** | Valor total determinístico do pedido (`RN-08`): `ONE_TIME`/`ANNUAL` = `unit_price * quantity`; `MONTHLY` = `unit_price * 12 * quantity`. |
| **Thin Agent / Fat Platform** | Princípio arquitetural do repositório: o LLM interpreta linguagem natural e propõe chamadas de ferramentas, mas todas as regras financeiras, de identidade, segurança e estado pertencem ao backend determinístico. |
