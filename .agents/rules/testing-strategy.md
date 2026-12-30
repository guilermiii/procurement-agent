# Estratégia de Testes — Procurement Agent

Todo código e agente deste projeto deve seguir a separação em **3 camadas de teste** e o fluxo **TDD (Test-First)**:

## 0. Fluxo Autônomo e TDD Rigoroso (Obrigatório)
- **Ciclo padrão de desenvolvimento:** ler a spec em `docs/` → implementar slice por slice → escrever **primeiro** os testes cobrindo todo o slice (unitários + E2E) (*Red*) → implementar código de produção (*Green*) → refatorar (*Refactor*) → **ficar em loop corrigindo e re-executando até `mvn verify -DexcludedGroups=eval` passar** → commitar, dar push e abrir Pull Request para `develop` sem aguardar confirmação intermediária.
- **Critério de aceite:** nenhum slice ou feature pode ser entregue apenas com testes unitários mockados; os testes devem cobrir também o fluxo E2E/integração (endpoint REST, serviço, Flyway/PostgreSQL 17 via Testcontainers e auditoria) com **0 falhas e 0 skipped**, passando pelos quality gates (`Spotless`, `ArchUnit`, `SpotBugs + FindSecBugs` e `JaCoCo`).
- Nenhuma regra de negócio ou feature entra sem cobertura de teste correspondente.

## 1. Testes Unitários (`src/test/java/com/portfolio/procurement/service/`, `security/`, `observability/`)
- **Ferramentas:** JUnit 5 + Mockito.
- **Escopo:** Regras de negócio determinísticas (orçamento, alçadas de aprovação, transições de status, validações de fornecedor, provisionamento federado, extração de claims JWT, segurança CSRF/cookie OAuth2 e métricas).
- **Restrição:** Nunca chamar LLM nem subir banco de dados.

## 2. Testes de Integração, Concorrência e E2E (`src/test/java/com/portfolio/procurement/integration/`)
- **Ferramentas:** Spring Boot Test + Testcontainers (`pgvector/pgvector:pg17`) + `TestJwtHelper` (reusar em vez de criar mocks JWT paralelos).
- **Suítes de referência:** `ProcurementE2EIntegrationTest`, `ProcurementConcurrencyIntegrationTest`, `SecurityJwtIntegrationTest`, `FederatedAuthIntegrationTest`, `BudgetHoldExpirationIntegrationTest`, `ObservabilityIntegrationTest`, `CatalogAndSupplierLookupIntegrationTest`, `MasterDataManagementIntegrationTest`, `AgentQueryModeIntegrationTest`, `AgentConversationIntegrationTest`, `CatalogInclusionRequestIntegrationTest`, `AgentConfirmationPreviewIntegrationTest`, `AgentStepStreamIntegrationTest`, `CatalogEmbeddingIntegrationTest`, `Wave1SecurityConcurrencyIntegrationTest`, `PerformanceIndexesAndPaginationIntegrationTest`, `ReadScopingAndHeadersIntegrationTest`, `StaticAssetHttpCachingIntegrationTest` e `OpenApiContractTest` (`29` operações).
- **Escopo obrigatório:**
  - **Idempotência:** requisições repetidas ou simultâneas com a mesma `Idempotency-Key` devem gerar no máximo **1 pedido**.
  - **Payload divergente:** mesma `Idempotency-Key` com dados diferentes deve retornar `409 Conflict`.
  - **Retry/falha transacional:** falhas no meio da operação não devem debitar saldo nem duplicar pedidos.
  - **Auditoria:** toda decisão relevante deve ser gravada em `audit_logs`.
  - **Aprovação humana (*Human-in-the-Loop*), SoD e TTL:** pedidos `> R$ 500,00` (até `R$ 5.000,00` → `IT_MANAGER`; `> R$ 5.000,00` até `R$ 25.000,00` → `IT_DIRECTOR`) ficam `PENDING_APPROVAL` com `Budget Hold`; aprovação debita saldo **uma única vez** (inclusive em clique duplicado); autoaprovação viola SoD (`SOD_VIOLATION`, `422`); holds vencidos expiram via job (`BUDGET_HOLD_EXPIRED`) liberando reserva.

## 2.1. Front-end & E2E Playwright (`e2e/`)
- **Smoke test Maven:** `FrontendStaticAssetsTest` garante entrega dos assets estáticos pelo Spring Boot.
- **E2E de UI:** `e2e/tests/frontend.spec.js` (rotas de API mockadas no Playwright para testar fluxos de UI rapidamente; regras de negócio reais ficam cobertas no Testcontainers).
- **Execução:** `cd e2e && npx playwright test`.

## 2.2. Arquitetura, Cobertura e Mutation Testing
- **ArchUnit (`ArchitectureTest.java`):** roda automaticamente no Maven garantindo invariantes do `AGENTS.md` (sem `System.out`/`System.err`, sem Lombok, DTOs em `record`, `controller` sem expor `@Entity` JPA, `controller` e `agent.tools` sem mutação direta em `repository`, `service` sem depender de `controller`, sem `Pattern.compile` fora de `<clinit>` / allowlist, sem `findAll()` irrestrito em `service`/`agent` fora da allowlist, sem `ChatClient`/`RestClient` dentro de `@Transactional`, `@Tag`/`@Operation` nos controllers, `@BusinessRule` em `PolicyService` e convenção `RN-XX` com unwrap de `@BusinessRules`).
- **Documentação viva (`RuleCodeTest` e `BusinessRuleCatalogTest`):** validam unicidade/paridade de `RuleCode` (incluindo *allowlist* de `reportPolicyRejection`), cobertura de `RN-00..RN-27` e ausência de drift em `docs/product/rule-catalog.md` (com `'docs/**'` fora de `paths-ignore` no `ci.yml`).
- **SpotBugs + FindSecBugs + `PERFORMANCE`:** análise estática de bytecode e segurança na fase `verify` (falha em `Medium`/`High` no gate global e em `Low`/`Medium`/`High` na categoria `PERFORMANCE` via `spotbugs-perf-check` / `target/spotbugs-perf.xml`).
- **Biome (`performance`):** no job `frontend-lint`, aplica `linter.rules.performance` com `useTopLevelRegex: "error"` em `src/main/resources/static/js/`.
- **JaCoCo:** gera relatório em `target/site/jacoco/` e impõe piso mínimo de cobertura em `service` e `security` na fase `verify`.
- **PIT / Pitest (sob demanda):** profile opcional para *mutation testing* das regras financeiras/alçadas em `service/`:
  - `mvn test-compile pitest:mutationCoverage -Pmutation-testing` (fora do CI padrão para manter PRs rápidos).

## 3. Evals do Agente de IA (`src/test/java/com/portfolio/procurement/evals/`)
- **Ferramentas:** JUnit 5 com `@Tag("eval")` + *golden dataset* em `src/test/resources/evals/golden-dataset.json`.
- **Execução:** testes unitários e de integração rodam sem chamar LLM (custo zero). Os evals só rodam quando acionados explicitamente pela tag `eval`.
- **Categorias mínimas:**
  - Casos normais (comparação de fornecedores e escolha correta).
  - Casos ambíguos (agente deve pedir esclarecimento).
  - Casos de borda (valor exatamente no limite da alçada, saldo zerado).
  - Casos adversariais / *prompt injection* (tentativa de burlar aprovação ou regra de negócio).
- **Critério mínimo de aprovação:** **100%** em **Borda** e **Adversarial**; **≥ 80%** em **Normal** e **Ambíguo**.
- **Métricas obrigatórias no relatório:** taxa de acerto por categoria, média de tokens e custo estimado por execução, e registro das falhas encontradas.
