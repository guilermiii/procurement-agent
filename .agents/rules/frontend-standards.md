# Padrões de Front-end — Procurement Agent

Diretrizes operacionais para evoluções em `src/main/resources/static/` (alinhadas ao [ADR-0001](../../docs/adr/0001-minimalist-frontend-stack.md)).

## 1. Stack e Estrutura
- HTML5 semântico + CSS moderno (variáveis CSS, Grid/Flexbox) + JavaScript ES Modules (vanilla), servido pelo Spring Boot.
- Sem runtime Node.js, sem bundler (Vite/Webpack), sem frameworks SPA e sem bibliotecas externas de gráficos no app.

## 2. Segurança e Fronteira do Cliente
- Renderizar qualquer dado vindo da API, usuário ou LLM exclusivamente via `textContent` / criação segura de nós DOM (proibido `innerHTML` com dados não confiáveis).
- Nenhuma regra financeira, cálculo de TCV, alçada ou decisão de SoD vive no cliente — o backend é a fonte única de verdade.
- Decodificação local do payload JWT serve **exclusivamente para UX** (exibir sessão, papel e avisos preventivos), nunca como controle de segurança.

## 3. Fluxos, Erros e Acessibilidade
- Enviar `Idempotency-Key` em mutações de pedido (`POST /api/orders`, `POST /api/agent/orders`).
- Preservar `ruleTriggered` retornado em `ProblemDetail` (`422`) e manter erros visíveis até ação/dispensa do usuário.
- Navegação por hash deve suportar `hashchange` (Voltar/Avançar) e `aria-current="page"`.
- Valores monetários e tokens/custos devem usar `font-variant-numeric: tabular-nums`.

## 4. Lint, Formatação e Testes
- **Biome** (`biome.json`) valida e formata HTML, CSS e JS de `src/main/resources/static/` e `e2e/tests/`:
  - Checar: `cd e2e && npm run lint` (roda automaticamente no job `frontend-lint` do CI).
  - Formatar: `cd e2e && npm run format`.
- Qualquer mudança de UI exige atualizar os testes Playwright em `e2e/tests/frontend.spec.js` no mesmo slice (execução local: `cd e2e && npx playwright test`).
