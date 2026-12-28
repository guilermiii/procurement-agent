# Fluxo de Entrega `PROCU-*` e Auditoria de PR

Sempre que o usuário pedir para puxar ou implementar uma issue `PROCU-*` do Plane, siga este fluxo:

1. **Ler a fila e a issue no Plane:** consultar a próxima issue ordenada em `docs/product/execution-queue.md`, buscar `PROCU-XX` via MCP `plane` (`get_issue_using_readable_identifier`) e extrair escopo, fora de escopo e critérios de aceite.
2. **Branch:** criar `feature/procu-<id>-<escopo-curto>` a partir de `develop` atualizado (`git checkout develop && git pull origin develop && git checkout -b ...`). Nunca commitar direto em `develop` ou `main`.
3. **Implementação (TDD):** seguir *Red → Green → Refactor* e as regras aplicáveis (`.agents/rules/code-standards.md`, `.agents/rules/frontend-standards.md`, `.agents/rules/testing-strategy.md`).
4. **Validações locais:**
   - Front-end: `cd e2e && npm run format && npm run lint` (Biome).
   - Back-end: `mvn verify -DexcludedGroups=eval`.
   - **Playwright é apenas local** (`cd e2e && npx playwright test`) — **não** faz parte do CI.
5. **Commit, push e PR via `gh` CLI:** Conventional Commits agrupados por domínio lógico + `git push -u origin <branch>`. **Sempre** usar `gh pr create`, `gh pr checks` e `gh pr merge` (com `gh` autenticado) para abrir, monitorar e mergear PRs — **não** usar o MCP GitHub `create_pull_request` (pois renderiza formulário interativo em vez de criar o PR diretamente).
6. **Auditoria obrigatória (`pr-auditor`):** antes de aprovar/mergear o PR `feature/* -> develop`, subir um subagente verificador (`pr-auditor`) para auditar os arquivos alterados contra:
   - `AGENTS.md` e regras do repositório;
   - segurança (anti-XSS, `textContent`, JWT apenas para UX, regras determinísticas no backend);
   - critérios de aceite da issue `PROCU-XX`;
   - qualidade, acessibilidade e cobertura de testes.
   - Se o veredito for **`RECUSADO`**: corrigir os achados `CRITICAL`, `HIGH` e `MEDIUM`, commitar/pushar na mesma branch e reenviar ao `pr-auditor` até obter **`APROVADO`**.
7. **Merge `feature/* -> develop`:** somente com veredito **`APROVADO`** do `pr-auditor` e checks obrigatórios do CI (`frontend-lint` e `verify`) verdes.
8. **Promoção `develop -> main`:** somente após o merge em `develop` e com todos os checks obrigatórios do GitHub Actions verdes.
9. **Fechar a issue no Plane e atualizar a fila:** após o merge concluído em `develop`/`main`:
   - Atualizar o status da `PROCU-XX` no Plane para concluída (*Done*).
   - **Remover a linha da `PROCU-XX` concluída de `docs/product/execution-queue.md`**, mantendo **apenas** as próximas `PROCU-*` abertas em ordem (preservando a sequência de execução).
