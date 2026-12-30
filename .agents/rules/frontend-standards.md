# Padrões de Front-end — Procurement Agent

Diretrizes operacionais para evoluções em `src/main/resources/static/` (alinhadas ao [ADR-0001](../../docs/adr/0001-minimalist-frontend-stack.md)).

## 1. Stack e Estrutura
- HTML5 semântico + CSS moderno modular (`styles/{tokens,layout,components,views,public}.css`, paleta Obsidian `#0F172A`, `"/styles/**"` em `SecurityConfig`) + JavaScript ES Modules vanilla (`js/app.js`, `js/api.js`, `js/domain.js`, `js/ui/*`, `js/views/{home,login,assistant,orders,approvals,resources,suppliers,audit}.js`, sem *barrel files*), servido pelo Spring Boot.
- Sem runtime Node.js, sem bundler (Vite/Webpack), sem frameworks SPA e sem bibliotecas externas de gráficos ou CDNs (compatível com CSP `default-src 'self'; style-src 'self'; script-src 'self'; img-src 'self' data:; font-src 'self'`). Proibido `style=""` ou `<script>` inline.

## 2. Segurança e Fronteira do Cliente
- Renderizar qualquer dado vindo da API, usuário ou LLM exclusivamente via `textContent` / criação segura de nós DOM (`el()`) — proibido `innerHTML` com dados não confiáveis. Filtrar nulos em `.append(...)` para evitar `"null"` literal no DOM.
- Nenhuma regra financeira, cálculo de TCV, alçada ou decisão de SoD vive no cliente — o backend é a fonte única de verdade.
- Autenticação de browser usa cookie `HttpOnly` `SameSite=Lax` (`pa_session`) emitido pelo login federado OAuth2 (GitHub/Google), com `credentials: "same-origin"` em `js/api.js` — sem armazenar nem decodificar JWT no cliente. Os metadados de `GET /api/auth/me` ficam apenas em memória e servem **exclusivamente para UX** (exibir sessão, papel e avisos preventivos), nunca como controle de segurança.

## 3. Fluxos, Erros e Acessibilidade
- Enviar `Idempotency-Key` em mutações de pedido (`POST /api/orders`, `POST /api/agent/orders`, `/stream`, `/confirm`): **uma chave por intenção lógica**, reutilizada em retries após erro recuperável (`rede`/`timeout`/`5xx`) e rotacionada em resposta terminal (`200`/`201`/`4xx`, exceto conflito de prévia `409` já invalidada) ou alteração de campos.
- Preservar `ruleTriggered` retornado em `ProblemDetail` (`422`) e manter erros visíveis até ação/dispensa do usuário. Em modais `<dialog>` (`showModal()`), exibir feedback inline `role="alert"` dentro do próprio diálogo (o banner global fica inerte atrás do backdrop).
- Navegação por hash deve suportar `hashchange` (Voltar/Avançar) e `aria-current="page"`. Atalhos de teclado (ex.: `J`/`K`/`A`/`R` em `#approvals`) devem ignorar campos editáveis e qualquer `<dialog[open]>`.
- Valores monetários e tokens/custos devem usar `font-variant-numeric: tabular-nums`; badges/pills devem usar `white-space: nowrap`.

## 4. Lint, Formatação e Testes
- **Biome** (`biome.json`) valida e formata HTML, CSS e JS de `src/main/resources/static/` e `e2e/tests/`:
  - Checar: `cd e2e && npm run lint` (roda automaticamente no job `frontend-lint` do CI).
  - Formatar: `cd e2e && npm run format`.
- Qualquer mudança de UI exige atualizar os testes Playwright em `e2e/tests/frontend.spec.js` no mesmo slice (execução local: `cd e2e && npx playwright test`).
