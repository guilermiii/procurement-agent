# ADR-0004: Busca Lexical Determinística no Catálogo (V1) vs Busca Semântica (`pgvector`)

- **Status:** Accepted *(Decisão arquitetural consolidada para o V1; evolução semântica adiada para V3)*
- **Data:** 2026-12-28
- **Escopo:** `CatalogLookupService`, `ProcurementTools` (`searchCatalog`, `checkInternalInventoryAndCatalog`, `listQuotesForItem`) e tratamento de item ausente em `OrderService`
- **Referências:** [prd/conversational-agent.md](../prd/conversational-agent.md), [ADR-0002](0002-backend-stack-and-architecture.md), [product/business-rules.md](../product/business-rules.md) *(spec local: `docs/specs/conversational-agent-spec.md`)*

---

## 1. Contexto

Hoje o lookup de catálogo usado pelo agente (`CatalogItemRepository.findByNormalizedItemName`) faz igualdade exata (`LOWER(TRIM(item_name))`). Na prática:
- Variações triviais de linguagem natural (`"monitores"`, `"licencas de windows-server"`, acentos ou hífens) não encontram itens homologados como `"monitor 27 polegadas"`.
- Quando o item realmente não existe (`"windows-server"`), `OrderService` lança `ResourceNotFoundException` (`404 Not Found`) mesmo quando acionado pelo agente — divergindo do previsto em [business-rules.md](../product/business-rules.md).
- Por outro lado, o endpoint REST `GET /api/catalog` (`CatalogLookupService.listCatalog(null)`) precisa continuar retornando **todos** os itens ordenados alfabeticamente para popular o autocomplete de *Pedido Estruturado* e manter testes existentes verdes.

O PRD (`RF-02`, `RF-10` e Seção 8) consolidou que o **V1** deve focar em busca flexível determinística, deixando busca semântica por embeddings para evolução futura (**V3**).

---

## 2. Fatores de Decisão (Decision Drivers)

1. **Determinismo e testabilidade:** resultados 100% reproduzíveis em testes unitários sem chamar API de embeddings nem pagar custo adicional por query.
2. **Simplicidade operacional:** não exigir imagem PostgreSQL customizada (`pgvector`), pipeline de indexação de embeddings nem nova migration no V1.
3. **Custo e latência:** evitar round-trip externo de vetorização em toda busca de catálogo (especialmente em catálogo corporativo enxuto).
4. **Segurança e integridade de contratos:** preservar busca exata no gate financeiro (`OrderService`) e o contrato completo/alfabético de `GET /api/catalog`.
5. **Fim do `404` artificial no agente:** tratar itens inexistentes com resposta útil ao usuário (`CLARIFICATION` ou `REJECTED`/`CATALOG_ITEM_NOT_FOUND`).

---

## 3. Opções Consideradas

| Critério | **Opção A (Adotada V1): Normalização lexical + aliases + ranking em Java** | Opção B: PostgreSQL `pg_trgm` / `tsvector` | Opção C: Embeddings (`pgvector`) |
| :--- | :--- | :--- | :--- |
| **Resolve plural, hífen, acento, prefixo** | Sim (determinístico e explícito) | Parcial (não remove prefixos de pedido nem aliases) | Sim (incluindo sinônimos conceituais livres) |
| **Custo de API / latência extra** | Zero | Zero | Chamada de embedding por item e por busca |
| **Impacto em infra / Docker / CI** | Nenhum (`postgres:17-alpine` padrão) | Exige extensão + índices em nova migration | Exige imagem `pgvector` + sync de vetores |
| **Manutenção com catálogo pequeno (< 500 itens)** | Baixa e transparente | Média | Alta (over-engineering para V1) |
| **Cobertura conceitual aberta** (*"tela grande p/ edição"*) | Limitada aos aliases cadastrados | Baixa | Alta |

---

## 4. Decisão

1. **Adotar busca lexical determinística (`CatalogLookupService.searchCatalogFlexible`) para o V1:**
   - Pipeline ordenado de normalização: `trim`/lowercase/NFD (sem acentos) → substituição de `-`, `_`, `/` por espaço → remoção de prefixos comuns (`"licenca de "`, `"assinatura de "`, `"conta de "`, etc.) → singularização simples PT-BR/EN por token → mapa curto e imutável de aliases em código.
   - Ranqueamento determinístico: igualdade em `item_name` (`100`) > igualdade em `capability_key` (`85`) > todos os tokens no `item_name` (`70`) > substring/prefixo em `capability_key` (`60`) > substring/prefixo em `item_name` (`50`), com desempate por `sanctioned DESC, item_name ASC, id ASC`.
   - Limite estrito na tool `searchCatalog`: padrão `5`, teto `10` (evita inchaço de contexto no LLM).
2. **Separar contratos para não quebrar `GET /api/catalog` nem o gate financeiro:**
   - `listCatalog(null)` permanece retornando **todos** os itens ordenados alfabeticamente por `item_name` (preserva o `<datalist>` da UI e os testes existentes).
   - `OrderService` mantém lookup exato (`findByNormalizedItemName`) para criar pedidos válidos — a busca flexível serve **apenas** para descoberta/esclarecimento; `checkInternalInventoryAndCatalog` e `listQuotesForItem` só usam fallback flexível se houver **candidato único com `score >= 70`**.
3. **Alinhar tratamento de item ausente sem `404` no agente:**
   - `POST /api/orders` (API REST direta) continua retornando **`404 Not Found`**.
   - Chamadas via tool `submitPurchaseOrder` (`OrderService.createOrderForAgent(...)`) persistem/retornam **`REJECTED`** com `ruleTriggered = "CATALOG_ITEM_NOT_FOUND"` (zero `404`), alinhando código e `business-rules.md`.
   - Menções ambíguas a itens não cadastrados (ex.: *"preciso de licenças de windows-server"*) permanecem em **`CLARIFICATION`** (`purchaseOrderId = null`) sugerindo itens próximos da categoria, sem poluir `purchase_orders`.

---

## 5. Consequências

### Positivas
- Elimina falhas por plural, hífen, acento e prefixos sem custo de API, sem nova infra e mantendo `postgres:17-alpine` no CI.
- Alinha finalmente `OrderService` ao comportamento documentado em `business-rules.md` para `CATALOG_ITEM_NOT_FOUND`.
- Preserva 100% da precisão determinística de preço/fornecedor (nenhum *fuzzy match* ambíguo dispara compra).

### Negativas / Trade-offs aceitos
- Expressões conceituais distantes do nome/alias cadastrado (ex.: *"tela grande para edição"*) não serão resolvidas sem atualização do mapa de aliases.
- A busca lê o catálogo em memória na camada de serviço (aceitável enquanto o catálogo tiver centenas de itens; exige revisão ao escalar para milhares).

### Mitigações
- Expor `similarSoftwareItems` / top-5 sugestões quando não houver match exato, guiando esclarecimento no chat *multi-turn*.
- Suite unitária cobrindo acentos, plurais, hífens, prefixos, `capability_key` parcial e teto `limit`.

---

## 6. Gatilhos para Revisão (Revisit Triggers)

Reavaliar e evoluir para **Opção B (`pg_trgm`)** ou **Opção C (`pgvector`, `RF-10` / V3)** quando:
1. O catálogo ultrapassar ~`1.000` itens ou a varredura em memória impactar o p95 de latência.
2. Métricas de uso mostrarem > `20%` de buscas sem match mesmo após manutenção básica de aliases (demanda real por busca semântica conceitual).
3. O fluxo V2 de solicitação de inclusão no catálogo (`RF-07`) gerar demanda recorrente por deduplicação semântica de novos itens propostos.

---

## 7. Atualização V3 (`PROCU-37` / `RF-10A`) — Infraestrutura `pgvector` e Indexação Feature-Flagged

Como preparação incremental e de **custo zero no CI** para a evolução semântica (`RF-10`), o `PROCU-37` habilita a fundação `pgvector` sem alterar ainda o ranking lexical determinístico (que permanece padrão até `PROCU-42` / `RF-10B`):

1. **Imagem PostgreSQL 17 com `pgvector`:** `docker-compose.yml` e `SharedPostgresContainer` passam a utilizar `pgvector/pgvector:pg17` (mantendo compatibilidade total com PostgreSQL 17 e Flyway `V1..V12`).
2. **Schema preparado (`V13__catalog_item_embeddings.sql`):** ativa `CREATE EXTENSION IF NOT EXISTS vector`, adiciona as colunas *nullable* `embedding vector(1536)`, `embedding_model` e `embedding_updated_at` em `catalog_items` e cria um índice parcial HNSW (`WHERE embedding IS NOT NULL`) com `vector_cosine_ops`.
3. **Fronteira JPA enxuta:** o tipo `vector(1536)` não é mapeado como atributo Hibernate em `CatalogItem` (evitando acoplamento a extensões externas); leitura/escrita do vetor ocorre via `JdbcTemplate` em `CatalogEmbeddingIndexService`.
4. **Indexação controlada por feature flag (`procurement.embeddings.enabled`):**
   - Padrão `false` (`CATALOG_EMBEDDINGS_ENABLED=false`) em produção e no CI: `NoOpCatalogEmbeddingProvider` é registrado, zero chamadas externas e zero custo.
   - Quando `true`, `OpenAiCompatibleEmbeddingProvider` (ou stub/mock em testes de integração) vetoriza o texto canônico do item via `afterCommit` em `MasterDataAdminService.createCatalogItem(...)` e em lote idempotente via `CatalogEmbeddingIndexService.reindexMissingEmbeddings()`.
   - Falhas de vetorização são tratadas de forma resiliente (log `WARN` sem interromper o cadastro do item), mantendo `embedding = NULL` para reprocessamento futuro.
5. **Fora desta etapa:** busca híbrida lexical+vetorial e suite de evals semânticos permanecem no escopo de `PROCU-42` (`RF-10B`).

---

## 8. Atualização V3 (`PROCU-42` / `RF-10B`) — Ranking Híbrido Lexical+Vetorial e Eval Semântico

Concluindo a trilha `RF-10`, o `PROCU-42` integra a busca vetorial `pgvector` ao `CatalogLookupService.searchCatalogScored(...)` com degradação graciosa e sem comprometer invariantes determinísticas:

1. **`CatalogVectorSearchService`:** consulta similaridade de cosseno (`1 - (embedding <=> ?::vector)`) apenas quando `procurement.embeddings.enabled=true`, aplicando limiar mínimo `DEFAULT_MIN_SIMILARITY = 0.35`. Qualquer falha de provider, vetor inválido ou erro de banco faz fallback automático para lista vazia (busca lexical V1).
2. **Fórmula determinística de combinação (`combineHybridScore`):**
   - Matches exatos lexicais (`>= 85`, `SCORE_EXACT_CAPABILITY_KEY` / `SCORE_EXACT_ITEM_NAME`): preservados intactos (nunca rebaixados por vetor).
   - Matches lexicais parciais (`1..69`): recebem bônus de reranking `round(similarity * 15)`, limitado a `69` (`SCORE_ALL_TOKENS_ITEM_NAME - 1`), garantindo que um match parcial nunca cruze o limiar de auto-seleção (`70`).
   - Matches lexicais fortes não-exatos (`70..84`): recebem bônus de reranking limitado a `84` (`SCORE_EXACT_CAPABILITY_KEY - 1`).
   - Entradas não finitas (`NaN`/`Infinity`) ou `<= 0.0` retornam `lexicalScore` sem alteração.
   - Matches puramente vetoriais (`lexicalScore == 0`): recebem score entre `1` e `49` (`MAX_VECTOR_ONLY_SCORE`), **estritamente abaixo** de `SCORE_ALL_TOKENS_ITEM_NAME = 70`. Assim, `ProcurementTools.checkInternalInventoryAndCatalog` e `listQuotesForItem` nunca auto-selecionam cotação/compra a partir de match conceitual sem confirmação explícita do usuário.
3. **Fronteira financeira intacta:** `OrderService` permanece utilizando lookup exato (`findByNormalizedItemName`), e `GET /api/catalog` sem query continua retornando todos os itens em ordem alfabética.
4. **Eval semântico de custo zero no CI:** `src/test/resources/evals/semantic-catalog-dataset.json` + `SemanticCatalogEvalTest` comparam `Recall@3` do baseline lexical V1 vs ranking híbrido V3 usando vetores determinísticos locais (zero custo de API externa), comprovando ganho semântico (`0% → 100%` no subconjunto semântico sintético) sem regressão lexical (`100% → 100%`).
   - *Nota de transparência:* `SemanticCatalogEvalTest` valida a matemática de `combineHybridScore` e o harness de `Recall@3` com vetores ortogonais 6D sintéticos — não substitui avaliação com embeddings reais em produção. Além disso, o `golden-dataset.json` (suite LLM `@Tag("eval")`) conta atualmente com **26** casos e não é reexecutado no CI padrão de custo zero.
5. **Hardening pós-auditoria V3:**
   - `CatalogEmbeddingIndexService` valida no startup (`InitializingBean`) que `procurement.embeddings.dimensions == 1536` quando `enabled=true`, agenda backfill via `@Scheduled` com cursor por `id` (evitando *starvation*) e expõe disparo manual administrativo em `POST /api/catalog/embeddings/reindex` (`ROLE_IT_DIRECTOR` / `ROLE_ADMIN`).
   - `OpenAiCompatibleEmbeddingProvider` permite omitir o campo `dimensions` no payload via `CATALOG_EMBEDDINGS_SEND_DIMENSIONS=false` para compatibilidade com provedores OpenAI-compatible locais (ex.: Ollama/vLLM).
   - `CatalogVectorSearchService` aplica o filtro `(embedding <=> ?::vector) <= (1 - minSimilarity)` diretamente no SQL e remove o tiebreaker `, id ASC` para favorecer uso do índice HNSW.
   - `CatalogEmbeddingIndexService.reindexMissingEmbeddings` protege execuções concorrentes (`@Scheduled` × disparo manual) com `AtomicBoolean`, e `MasterDataAdminService.scheduleEmbeddingIndex` executa a indexação pós-commit de forma assíncrona em thread virtual (`catalog-embed-`).
   - `CatalogLookupService` filtra `minPriceByItemId` por elegibilidade InfoSec/DPA em UTC, restringe `SAAS_LICENSE_POOL` a itens homologados (`sanctioned = true`, idem em `ProcurementTools.checkInternalInventoryAndCatalog`) e normaliza acentos em `matchesSupplierQuery`.
