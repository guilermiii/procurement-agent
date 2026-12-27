# Estratégia de Testes — Procurement Agent

Todo código e agente deste projeto deve seguir a separação em **3 camadas de teste** e o fluxo **TDD (Test-First)**:

## 0. Fluxo Autônomo e TDD Rigoroso (Obrigatório)
- **Ciclo padrão de desenvolvimento:** ler a spec em `docs/` → implementar slice por slice → escrever **primeiro** os testes cobrindo todo o slice (unitários + E2E) (*Red*) → implementar código de produção (*Green*) → refatorar (*Refactor*) → **ficar em loop corrigindo e re-executando até todos os testes passarem** → commitar, dar push e abrir Pull Request para `develop` sem aguardar confirmação intermediária.
- **Critério de aceite:** nenhum slice ou feature pode ser entregue apenas com testes unitários mockados; os testes devem cobrir também o fluxo E2E/integração (endpoint REST, serviço, Flyway/PostgreSQL 17 via Testcontainers e auditoria) com **0 falhas e 0 skipped**.
- Nenhuma regra de negócio ou feature entra sem cobertura de teste correspondente.

## 1. Testes Unitários (`src/test/java/com/portfolio/procurement/service/`)
- **Ferramentas:** JUnit 5 + Mockito.
- **Escopo:** Regras de negócio determinísticas (orçamento, alçadas de aprovação, transições de status, validações de fornecedor).
- **Restrição:** Nunca chamar LLM nem subir banco de dados.

## 2. Testes de Integração e Falha (`src/test/java/com/portfolio/procurement/service/`)
- **Ferramentas:** Spring Boot Test + Testcontainers (PostgreSQL).
- **Escopo obrigatório:**
  - **Idempotência:** requisições repetidas ou simultâneas com a mesma `Idempotency-Key` devem gerar no máximo **1 pedido**.
  - **Payload divergente:** mesma `Idempotency-Key` com dados diferentes deve retornar erro (`400`/`409`).
  - **Retry/falha transacional:** falhas no meio da operação não devem debitar saldo nem duplicar pedidos.
  - **Auditoria:** toda decisão relevante deve ser gravada em `audit_logs`.
  - **Aprovação humana (*Human-in-the-Loop*):** pedido entre R$ 500,01 e R$ 5.000,00 fica `PENDING_APPROVAL`; ao aprovar, muda para `APPROVED` e debita o saldo **uma única vez** (inclusive em clique/aprovação duplicada).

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
