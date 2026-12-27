# AGENTS.md — Procurement Agent

Agente de compras corporativas com IA, regras de negócio determinísticas, aprovação humana (*human-in-the-loop*), idempotência e *evals*.

## Stack & Restrições
- **Java 25**, **Spring Boot 3.4.5**, **Maven**, **Spring AI 1.0.0** (DeepSeek via API OpenAI-compatível).
- **PostgreSQL 17** (Docker Compose) + **Flyway** (`ddl-auto: validate`).
- **Sem Lombok** (usar `record` ou getters/setters explícitos).
- **Configuração em YAML** (`application.yml`), nunca `.properties`.
- **Segredos sempre via variável de ambiente** (`DEEPSEEK_API_KEY`, `DEEPSEEK_BASE_URL`, `DEEPSEEK_MODEL`).

## Arquitetura (Camadas Tradicionais)
- `controller/` — Endpoints REST
- `dto/` — Requests e Responses (`record`)
- `service/` — Regras determinísticas, idempotência e auditoria
- `agent/` e `agent/tools/` — Orquestração LLM e ferramentas (nunca decidem regra crítica sozinhas)
- `model/` — Entidades JPA
- `repository/` — Spring Data JPA
- `src/main/resources/prompts/` — System prompts do agente (nunca hardcoded no Java)

## Invariantes Rápidas (Não Quebrar)
- Regras de dinheiro, alçada e fornecedor vivem em `service/` (determinístico), nunca apenas no prompt.
- Fronteira do LLM (*untrusted*): nunca expor identidade, `Idempotency-Key` ou valores financeiros calculados como `@ToolParam` do modelo, nem derivar status transacional de texto livre do LLM.
- Nunca expor entidade JPA no `controller/`; usar `record` + `BigDecimal`.
- Toda decisão ou aprovação grava em `audit_logs` com tokens e custo estimado.
- Nunca editar migrations Flyway já existentes (volume local persistente valida checksum); evoluir sempre via nova migration `Vn+1`.
- Sem Lombok e sem `System.out.println` (usar SLF4J).

## Rules e Referências Obrigatórias
- **Fluxo obrigatório de entrega (autônomo):** `spec em docs/` → implementar slices verticais → **TDD rigoroso** (escrever primeiro testes unitários + E2E do slice, *Red → Green → Refactor*) → ficar em loop até passar em **todos** os testes (`mvn test -DexcludedGroups=eval`, incluindo E2E com PostgreSQL real/Testcontainers) → commitar, dar push e abrir PR para `develop` **sem pedir confirmação**.
- Regras de negócio vigentes: `.agents/rules/business-rules.md`
- Precedência em evolução: specs aprovadas em `docs/` guiam novos slices verticais (implementar e validar **1 slice por vez** com testes verdes) e prevalecem durante a mudança; sincronize `.agents/rules/business-rules.md` no mesmo slice que alterar uma regra.
- Padrões de código e projeto: `.agents/rules/code-standards.md`
- Estratégia de testes e critérios de evals: `.agents/rules/testing-strategy.md`
- Golden dataset: `src/test/resources/evals/golden-dataset.json`

## Comandos Úteis
- Subir banco: `docker compose up -d --wait`
- Build: `mvn package -DskipTests`
- Testes sem LLM (custo zero): `mvn test -DexcludedGroups=eval`
- Evals com LLM (Maven não lê `.env` sozinho; não rodar em loop no TDD — executar apenas ao fechar mudanças de prompt/agente/regras): `set -a && source .env && set +a && mvn test -Dgroups=eval`
