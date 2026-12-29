# ADR-0006: Evolução Incremental do Chat Guiado na UI Vanilla (sem SPA nem Streaming no V1)

- **Status:** Accepted *(Estende o ADR-0001 para o V1 conversacional; implementado — streaming SSE via ADR-0007 e evolução para rota dedicada `#assistant` split-view 3 colunas + modularização em `js/views/assistant.js` entregues no redesign Obsidian `#0F172A`, PR #103/#104)*
- **Data:** 2026-12-28
- **Escopo:** Aba *Assistente IA* em `src/main/resources/static/` (`views.js`, `api.js`, `domain.js`, `styles.css`), cards estruturados, `quickReplies` e testes Playwright
- **Referências:** [ADR-0001](0001-minimalist-frontend-stack.md), [prd/conversational-agent.md](../prd/conversational-agent.md), [frontend-standards.md](../../.agents/rules/frontend-standards.md) *(spec local: `docs/specs/conversational-agent-spec.md`)*

---

## 1. Contexto

O [ADR-0001](0001-minimalist-frontend-stack.md) adotou HTML5 + CSS3 + Vanilla JS ES Modules servido pelo próprio Spring Boot (sem Node/bundler em runtime) e listou *streaming em tempo real* e *crescimento de fluxos interativos* como gatilhos de revisão. Com o [PRD conversacional](../prd/conversational-agent.md), a aba *Assistente IA* (já entregue em `PROCU-24`) precisa evoluir de um card único *one-shot* para um **chat guiado *multi-turn*** com:
- histórico de mensagens (`conversationId`),
- cards estruturados (`catalogOptions`, `budgetSummaries`, `orderSummaries`),
- chips clicáveis de resposta rápida (`quickReplies`),
- distinção visual clara para consultas *read-only* (`QUERY`).

Além disso, o PRD (`RF-09`) prevê feedback progressivo por etapa (via SSE) como evolução **Should Have (V2)**, e a revisão Red-Team destacou o risco de XSS e de chips auto-enviáveis gerados por texto não confiável do LLM.

---

## 2. Fatores de Decisão (Decision Drivers)

1. **Custo de manutenção e entrega rápida no V1:** aproveitar diretamente os módulos existentes (`api.js`, `domain.js`, `views.js`, `styles.css`) e o pipeline atual sem reestruturação para SPA.
2. **Segurança anti-XSS e anti-ação induzida:** renderização estrita via `textContent`/`el()` e chips clicáveis que jamais executam texto arbitrário produzido pelo modelo.
3. **Alinhamento ao contrato V1:** não introduzir streaming SSE enquanto o endpoint permanece síncrono (`POST /api/agent/orders`).
4. **Acessibilidade e verificabilidade:** feedback de carregamento acessível (`aria-live="polite"`), valores em `tabular-nums`, lint via Biome e testes Playwright E2E no mesmo slice.

---

## 3. Opções Consideradas

| Critério | **Opção A (Adotada V1): Evolução Vanilla JS + Templates Determinísticos** | Opção B: Migrar para SPA (React/Vite + TypeScript) | Opção C: SSE / WebSocket já no V1 |
| :--- | :--- | :--- | :--- |
| **Build / Tooling extra** | Zero (mantém `ADR-0001` e Biome) | Alto (novo bundler, tipos, roteamento, proxy/build multi-stage) | Médio (novos endpoints reativos + reconnect/auth header em `EventSource`) |
| **Esforço para thread + cards + chips** | Baixo (~1 slice vertical) | Alto (reescrita de 5 views existentes) | Médio/Alto (paraleliza com refactor de agente) |
| **Risco de regressão E2E** | Baixo (reaproveita fixtures e seletores) | Alto | Médio |
| **Experiência de espera** | Indicador acessível `aria-live` | Igual (sem streaming) | Melhor (etapas em tempo real) |

---

## 4. Decisão

1. **Manter a stack do [ADR-0001](0001-minimalist-frontend-stack.md) no V1** (nenhuma migração para SPA nem runtime Node em produção), evoluindo incrementalmente a aba *Assistente IA* existente em `src/main/resources/static/`.
2. **Renderização e estado da thread:**
   - Estado mínimo em memória na sessão da view (`conversationId`, mensagens renderizadas) com botão **"Nova conversa"** e carregamento via `GET /api/agent/conversations/{conversationId}`.
   - Toda renderização de mensagens, cards, chips e `beneficiaryTeam` usa exclusivamente `textContent` e criação segura de nós DOM (`el()`), sendo proibido `innerHTML` com dados não confiáveis.
   - Respostas `responseMode = QUERY` exibem badge neutro **"Consulta"** (sem erro nem card de pedido).
3. **Blindagem de `quickReplies` auto-enviáveis:**
   - Chips são gerados **exclusivamente por templates determinísticos no backend** (nunca extraídos de texto/JSON livre do LLM), com teto máximo de **`4` chips**, `label <= 60` chars e `message <= 500` chars, sem comandos imperativos de alto valor/quantidade não solicitada.
   - Cada clique em chip envia o `message` na mesma conversa (`conversationId` ativo) com uma **nova `Idempotency-Key`**.
4. **Feedback progressivo síncrono no V1:** usar estado de envio acessível (`aria-live="polite"`, botão desabilitado durante o request); **SSE / streaming de etapas (`RF-09`) permanece adiado para o V2**.

---

## 5. Consequências

### Positivas
- Entrega o chat guiado *multi-turn* com cards e chips sem reescrever as 5 views existentes nem adicionar bundler/framework.
- Elimina risco de *prompt-injected click actions* via chips determinísticos do backend e preserva garantia anti-XSS.
- Mantém build rápido, container enxuto e verificação contínua via Biome + Playwright.

### Negativas / Trade-offs aceitos
- Durante chamadas mais longas ao LLM, o usuário vê apenas um indicador simples de espera (sem granularidade *"Consultando catálogo..."* → *"Verificando cotações..."* até o V2).
- `views.js` tende a crescer em linhas; recomenda-se modularizar helpers de chat (ex.: `js/chat.js`) se o tamanho prejudicar legibilidade, mantendo ES Modules nativos. *(Concluído no redesign Obsidian `#0F172A`: `views.js` removido e decomposto em `js/ui/*.js` + `js/views/{assistant,orders,approvals,resources,suppliers,audit}.js`.)*

### Mitigações
- Cobertura E2E Playwright cobrindo Jornadas A/B/C, *"Nova conversa"*, payload malicioso XSS em texto/`quickReplies`/`beneficiaryTeam` e erros `404`/`409`.
- Manter contratos de cards tipados e limitados no backend (`catalogOptions <= 5`, `budgetSummaries <= 4`, `orderSummaries <= 10`).

---

## 6. Gatilhos para Revisão (Revisit Triggers)

Reavaliar esta decisão e o [ADR-0001](0001-minimalist-frontend-stack.md) quando:
1. O **V2** priorizar streaming real de etapas (`RF-09` via SSE/fetch streaming com `Authorization: Bearer`, já que `EventSource` nativo não envia headers customizados), exigindo ADR específica de transporte em tempo real.
2. O fluxo **V2** de solicitação de item fora do catálogo (`RF-07`) e confirmação explícita *multi-turn* (`RF-08`) somado a novas telas elevar o estado compartilhado de cliente a ponto de justificar TypeScript/SPA.
3. O tamanho de `views.js` ou a complexidade de acessibilidade (foco, teclado, virtualização de histórico longo) exigir componentes reativos dedicados.
