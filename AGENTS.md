# AGENTS.md — Procurement Agent

Agente de compras corporativas com IA, regras de negócio determinísticas, aprovação humana (*human-in-the-loop*), idempotência e *evals*.

## Invariantes Inegociáveis
- **Regras determinísticas no backend:** dinheiro, alçada, fornecedor e SoD vivem em `service/` (com `BigDecimal`), nunca apenas no prompt ou no cliente.
- **Fronteira *untrusted* do LLM:** nunca expor identidade, `Idempotency-Key` ou valores financeiros calculados como `@ToolParam`, nem derivar status transacional de texto livre do modelo.
- **Migrations imutáveis:** nunca editar migrations Flyway já existentes; evoluir sempre via nova migration `Vn+1`.
- **Padrões de código:** sem Lombok (`record` para DTOs), sem `System.out.println` (usar SLF4J) e nunca expor entidades JPA no `controller/`.
- **Entrega & TDD:** spec em `docs/specs/` (*local-only*) → 1 slice vertical por vez → testes unitários + E2E primeiro (*Red → Green → Refactor*) → `mvn verify -DexcludedGroups=eval` verde → commit/push/PR para `develop`.

## Referências (ler sob demanda)
- Padrões de backend e API: `.agents/rules/code-standards.md`
- Estratégia de testes e evals: `.agents/rules/testing-strategy.md`
- Padrões de front-end (anti-XSS, sessão/UX, Playwright): `.agents/rules/frontend-standards.md`
- Fluxo de entrega `PROCU-*` e auditoria de PR: `.agents/rules/procu-workflow.md`
- Regras de negócio vigentes: `docs/product/business-rules.md` (índice geral em `docs/README.md`; PRDs em `docs/prd/`; specs em `docs/specs/` são *local-only* e ignoradas no Git)
- **ADRs (`docs/adr/`):** consulte **sob demanda** apenas ao tomar, comparar ou reavaliar decisões de arquitetura/stack.

## Comandos Úteis
- Subir banco: `docker compose up -d --wait`
- Testes + quality gates sem LLM (custo zero): `mvn verify -DexcludedGroups=eval`
- Formatar Java: `mvn spotless:apply`
- Evals com LLM (executar só ao fechar mudanças de prompt/agente/regras): `set -a && source .env && set +a && mvn test -Dgroups=eval`
