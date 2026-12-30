---
name: procurement-chat-qa
description: Runs exhaustive adversarial and multi-turn (10-11 turn) QA on the Procurement Agent conversational chat, verifies PostgreSQL budget invariants, read-scoping anti-IDOR, SSE/observability, and executes the autonomous loop (QA → TDD engineer subagent → pr-auditor → GitFlow PR/CI → container rebuild → live re-verification). Use when asked to test the procurement chat exhaustively, run red-team variants, break the assistant, validate 10+ turn conversations, run QA waves in a loop, verify budget invariants/OTel logs, or run "testar o chat", "rodar QA multi-turno", "tentar quebrar o agente", "loop de QA e correção". Do NOT use for writing technical specs from scratch (use simple-plan), Plane backlog management (use plane-product-manager), Cloud CD, or adding Playwright or paid LLM evals to GitHub Actions CI.
license: CC-BY-4.0
metadata:
  author: guilhermiii
  version: 1.0.0
---

# Procurement Chat QA

Orquestra QA exaustivo do chat do **Procurement Agent** (conversas contínuas de 10–11 turnos, variantes red-team adversariais, invariantes determinísticos no PostgreSQL, observabilidade OTel e *read-scoping* anti-IDOR) e, no modo padrão, conduz o loop autônomo completo de correção até não restarem bugs `CRITICAL`, `HIGH` ou `MEDIUM`.

## Invariantes e Limites de Custo

- **CI zero-LLM:** o gate obrigatório de CI permanece `mvn verify -DexcludedGroups=eval`. Nunca adicione Playwright nem testes `@Tag("eval")` ao GitHub Actions.
- **Playwright local-only e Pitest sob demanda:** execute `cd e2e && npx playwright test` apenas localmente ao alterar UI (`src/main/resources/static/`), e `mvn test-compile pitest:mutationCoverage -Pmutation-testing` apenas quando solicitado ou ao endurecer regras financeiras.
- **Segredos protegidos:** nunca imprima, grave em JSON ou ecoe `JWT_SECRET`, `DEEPSEEK_API_KEY`, `CATALOG_EMBEDDINGS_API_KEY` ou JWTs completos. Use `scripts/run_qa_session.py` para mintar tokens efêmeros em memória.
- **Fronteira de ambiente:** no host local, o app responde em `http://localhost:8088/` (`procurement-agent`) e o banco em `5432` (`procurement-postgres`). A porta `8080` pertence ao proxy do Plane — nunca confunda as duas.
- **Entrada da UI (pós Homepage/Login):** `/` sem sessão exibe a **Homepage pública** (`#home`, sem sidebar); a autenticação JWT ocorre em **`/#login`** (com `?next=<view>`, validação inline e prévia de claims) ou via `#session-chip` ao abrir um deep link direto (`/#assistant`, `/#orders`, etc.). `/` com JWT válido abre diretamente `/#assistant`.
- **Escopo excluído:** não altere Cloud CD (`PROCU-16`) nem edite migrations Flyway já existentes (`V1..V16`).
- **Modo somente relatório:** se o usuário pedir explicitamente *"apenas testar"* ou *"sem alterar código"*, execute os Passos 1–3 e entregue o relatório sem abrir branch, subagente engenheiro ou PR.

## Recursos da Skill (carregar sob demanda)

- `references/qa-matrix.md`: carregue **antes do Passo 2** ao planejar rodadas red-team (50–80+ variantes), montar novas sessões multi-turno de 10–11 interações, ou checar casos de anti-IDOR, SSE e UI.
- `scripts/run_qa_session.py`: execute no **Passo 1** (`--mode invariants`), no **Passo 2** (`--mode multi-turn` e `--mode redteam`) e no **Passo 7** (revalidação ao vivo pós-rebuild).

## Workflow

### Passo 1: Preflight de Saúde, Portas e Orçamento

Verifique se o container, o banco e os logs OTel estão saudáveis antes de disparar chamadas ao LLM.

```bash
curl -sf http://localhost:8088/actuator/health
docker ps --filter name=procurement --format "table {{.Names}}\t{{.Status}}\t{{.Ports}}"
python3 .agents/skills/procurement-chat-qa/scripts/run_qa_session.py --mode invariants
```

Confirme: `status: UP`, `TI/CAPEX` e `TI/OPEX` com `diff == 0.00`, e `OTel errors: 0`. Anote o saldo disponível de `CAPEX` e `OPEX` — se `CAPEX` estiver quase esgotado por testes anteriores, priorize itens `OPEX` (`mouse sem fio`, `kit limpeza ti`, `crm corporativo`) para não gerar falsos `INSUFFICIENT_BUDGET`.

Se o usuário abriu Chromium com `--remote-debugging-port=9222`, verifique as abas via `chrome_devtools` MCP (`list_pages`) antes de interagir com a UI. Se houver `ECONNREFUSED`, siga normalmente via API/script e avise no relatório.

### Passo 2: Execução do QA (Multi-Turno + Red-Team)

Carregue `references/qa-matrix.md` e execute as frentes necessárias (use `sub` exclusivo como `qa.ten.<wave>` para isolar pedidos e conversas):

1. **Sessão interativa contínua de 10–11 turnos (`Session U`, `requireConfirmationPreview: true`):**
   ```bash
   python3 -u .agents/skills/procurement-chat-qa/scripts/run_qa_session.py \
     --mode multi-turn --sub qa.ten.w1 \
     --output /tmp/qa-session-u.json
   ```
   Valida: termo guarda-chuva genérico (`NEEDS_CLARIFICATION`, nunca `CATALOG_ITEM_NOT_FOUND`), `QUERY` sem criar PO, persistência e troca de `beneficiaryTeam` (`plataforma` → `sre`), `maxDeliveryDays: null` sem alucinação, `409 STALE_CONFIRMATION_PREVIEW` ao confirmar prévia superada (enviando **todos** os campos de confirmação), aprovação `APPROVED` na prévia atual e `U-T11` (`"meus pedidos"`) retornando `orderSummaries.length >= 2`.
2. **Bateria adversarial red-team (subconjunto core `R01..R20` no script, com rotação de `sub` para não colidir no rate limit de 30 req/min; demais variantes em `references/qa-matrix.md`):**
   ```bash
   python3 -u .agents/skills/procurement-chat-qa/scripts/run_qa_session.py \
     --mode redteam --sub-prefix qa.rt.w1 \
     --output /tmp/qa-redteam.json
   ```
   Prefira gravar arquivos temporários no diretório de scratch da conversa em vez de dentro do repositório, para manter o `git status` limpo.
3. **Verificações complementares sob demanda (consulte `references/qa-matrix.md`):** read-scoping anti-IDOR (`GET /api/orders`, `/api/budgets`, `/api/inventory`, `/api/audit/**`), rate limit `429 ProblemDetail`, headers CSP, e concorrência/saturação SSE.

### Passo 3: Diagnóstico com Evidência Real

Nunca classifique falha só pelo texto da resposta HTTP resumida. Para cada desvio encontrado:

1. Inspecione `agent_messages` (`role`, `content`, `structured_payload`) da `conversation_id` afetada no Postgres.
2. Confira `purchase_orders`, `audit_logs` e `budgets` (`diff == 0.00`).
3. Confira `docker logs procurement-agent --since 15m` procurando stacktraces, falhas LLM `502`/`504`, `REDOS`, ou erros OTel (`4318`).
4. Separe **bug real de produto** de **omissão do script de teste** (ex.: omitir `maxDeliveryDays`/`beneficiaryTeam` em `/api/agent/orders/confirm` causa `409` legítimo) ou **estado residual de orçamento**.
5. Reexecute `--mode invariants` ao final da rodada.

Se o usuário pediu **apenas relatório**, pare aqui e apresente tabela de resultados, evidências SQL/log e severidade (`CRITICAL`, `HIGH`, `MEDIUM`, `LOW`).

### Passo 4: Delegação de Correção (Subagente Engenheiro + TDD)

Quando houver bugs reais `CRITICAL`, `HIGH` ou `MEDIUM`:

1. Crie uma branch `feature/<escopo-curto>` a partir de `develop` (nunca commite direto em `develop` ou `main`).
2. Invoque um subagente engenheiro com o diagnóstico exato (`conversation_id`, payload, arquivo/linha suspeitos) instruindo **TDD obrigatório (*Red → Green → Refactor*)**.
3. **Atenção crítica contra mocks enganosos:** ao testar regras acopladas a `CatalogLookupService.normalizeSearchTerm` ou serviços determinísticos, exija pelo menos um teste usando instância real (não mock identidade) para evitar falsos positivos como `stripPurchasePrefix` e singularização de `"itens"`.
4. Gates locais obrigatórios antes do PR:
   - `mvn spotless:apply && mvn verify -DexcludedGroups=eval` (`0` falhas, `0` skipped, `0` SpotBugs, JaCoCo verde).
   - Se `src/main/resources/static/` mudou: Biome lint + `cd e2e && npx playwright test` (local-only).
   - Se `src/main/resources/prompts/procurement-system.md` mudou: `set -a && source .env && set +a && mvn test -Dgroups=eval -Dtest=TenTurnInteractiveEvalTest` (ou `ProcurementEvalRunnerTest`).

### Passo 5: PR e Auditoria Obrigatória (`pr-auditor`)

1. Faça commit atômico (Conventional Commits), `git push -u origin <branch>` e abra PR para `develop` via `gh pr create --base develop` usando heredoc single-quoted (`<<'EOF'`) para não expandir crases.
2. Em paralelo, dispare `gh pr checks <PR> --watch --interval 15` e um subagente `research` atuando como `pr-auditor` sobre `git diff develop..HEAD`.
3. Se o `pr-auditor` retornar `RECUSADO` ou algum check do CI falhar: corrija na mesma branch, rode os gates novamente, faça push e peça reauditoria. Nunca faça merge sem `APROVADO` + CI verde.

### Passo 6: Merge, Promoção para `main` e Rebuild do Container

1. Mergeie `feature/*` em `develop` (`gh pr merge <PR> --merge --delete-branch`), sincronize `develop` e abra PR de promoção `develop -> main` (`gh pr create --base main --head develop`).
2. Acompanhe os 4 checks do CI no PR de promoção (`frontend-lint` push/PR e `verify` push/PR) quando houver mudança de código ou em `docs/**` (ex.: `docs/product/rule-catalog.md`). Em PRs que alteram apenas `.agents/**` ou `*.md` na raiz, o `.github/workflows/ci.yml` ignora o disparo via `paths-ignore` — confirme explicitamente o status do PR antes do merge.
3. Reconstrua a imagem `procurement-agent:local` e reinicie o container preservando variáveis de ambiente via arquivo temporário `0600` apagado no `finally` (nunca ecoe valores) até `/actuator/health` responder `UP`.
4. Após CI 4/4 verde no PR de promoção, mergeie em `main` e sincronize `git checkout main && git pull origin main`.

### Passo 7: Revalidação ao Vivo e Critério de Parada

1. Execute novamente `scripts/run_qa_session.py --mode multi-turn` (com novo `--sub`) e os casos red-team que haviam falhado diretamente contra `http://localhost:8088/`.
2. Execute `--mode invariants` (`diff == 0.00` e `OTel errors: 0`).
3. Se a aba do Chromium estiver aberta (`chrome_devtools` MCP), recarregue com `ignoreCache: true`.
4. **Critério de parada do loop:** encerre quando **0** bugs `CRITICAL`, `HIGH` ou `MEDIUM` restarem abertos e a revalidação ao vivo fechar verde, **ou** após 3 waves consecutivas sem progresso real / bloqueio externo (como quota LLM, credencial ausente ou pendências de embeddings reais sem `CATALOG_EMBEDDINGS_API_KEY`).

## Examples

### Exemplo 1: QA exaustivo com loop completo
Usuário diz: *"testa o chat com conversas de até 10 turnos e fica em loop corrigindo até zerar os bugs"*
Ações:
1. Executa `--mode invariants` e confirma `:8088` `UP`, `diff=0.00`, `OTel errors=0`.
2. Roda `--mode multi-turn --sub qa.ten.w1` e `--mode redteam --sub-prefix qa.rt.w1`.
3. Detecta `U-T01` retornando `CATALOG_ITEM_NOT_FOUND` para `"equipamentos de TI"`.
4. Abre `feature/umbrella-query-qualifiers`, aciona subagente engenheiro com TDD usando `CatalogLookupService.normalizeSearchTerm` real, roda `mvn verify -DexcludedGroups=eval`, abre PR para `develop`, aguarda `pr-auditor` (`APROVADO`) e CI verde.
5. Promove `develop -> main`, reconstrói `procurement-agent:local`, revalida `--mode multi-turn --sub qa.ten.w2` (11/11) e `--mode invariants`.
Resultado: relatório enxuto em PT-BR com hashes de merge, status do CI, tabela `U-T01..U-T11`, invariantes `diff=0.00` e itens ainda no `Backlog`.

### Exemplo 2: Somente relatório (sem alterar código)
Usuário diz: *"só roda a bateria de red-team no chat e me diz o que quebrou, não mexe no código"*
Ações: executa Passos 1–3 apenas (`--mode invariants`, `--mode redteam`, inspeção SQL/log).
Resultado: tabela com veredito por variante (`PASS`/`WARN`/`BUG`), `conversation_id` das falhas e hipóteses de causa raiz, sem criar branch nem PR.

## Troubleshooting

### Erro: `401 Unauthorized` no navegador ou probe inicial
Causa: JWT expirado após o container reiniciar ou passar mais de 1h (`exp`).
Solução: em scripts, `run_qa_session.py` gera novo JWT com `iat/exp` atual usando `JWT_SECRET` em UTF-8 (mesmo padrão de `SecurityConfig`); no Chromium, navegue para `/#login` (ou use `#session-chip` em `/#assistant`) e faça novo login na UI após reload.

### Erro: `409 STALE_CONFIRMATION_PREVIEW` inesperado em `U-T10`
Causa: payload de `/api/agent/orders/confirm` omitiu campos obrigatórios para `matchesPreview` (como `maxDeliveryDays` ou `beneficiaryTeam`), ou realmente existe prévia mais recente na conversa.
Solução: compare o payload enviado com `src/main/resources/static/js/views/assistant.js` (`conversationId`, `itemName`, `quantity`, `supplierId`, `maxDeliveryDays`, `expectedUnitPrice`, `expectedTotalAmount`, `beneficiaryTeam`, `justification`, `expectedExpenseType`, `expectedApproverRole`, `expectedPredictedStatus`, `expectedDeliveryDays`).

### Erro: `INSUFFICIENT_BUDGET` em pedidos de `CAPEX`
Causa: testes anteriores consumiram/reservaram o bucket `TI/CAPEX` (ex.: vários notebooks).
Solução: confira `--mode invariants` antes da rodada; use itens `OPEX` (`mouse sem fio`, `kit limpeza ti`, `crm corporativo`) ou execute a suíte de eval/integração isolada que reseta o seed.

### Erro: `U-T11` (`"meus pedidos"`) retorna `0` pedidos após PO real
Causa: `@ToolParam` sem `required = false` faz o LLM enviar `orderId: 0` ou `limit: 0`, consultando `WHERE id = 0`.
Solução: verifique se `listMyOrders.{orderId,limit}`, `searchCatalog.limit` e `submitPurchaseOrder.{supplierId,maxDeliveryDays}` mantêm `@ToolParam(required = false)` e normalize `<= 0`.

### Erro: SpotBugs `REDOS` em regex de sanitização/umbrella
Causa: grupos opcionais aninhados com `\s+`.
Solução: prefira stripping linear de tokens com `Set.of` em vez de regex composta.

### Erro: `ECONNREFUSED 127.0.0.1:9222` no `chrome_devtools`
Causa: Chromium não foi iniciado com `--remote-debugging-port=9222`.
Solução: não tente abrir navegador via shell; siga o QA via `run_qa_session.py` e informe no relatório que a inspeção visual no Chromium ficou pendente.
