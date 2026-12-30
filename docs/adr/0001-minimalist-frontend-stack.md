# ADR-0001: Stack e Arquitetura do Front-end Minimalista

- **Status:** Accepted
- **Data:** 2026-12-27
- **Contexto Plane:** Módulo `Minimalist Frontend (MVP)` (`PROCU-17` a `PROCU-20`)

---

## 1. Contexto

O **Procurement Agent** já possui uma API REST completa em Spring Boot 3.4.5 (Java 25):
- `POST /api/orders` e `GET /api/orders`, `GET /api/orders/{id}`
- `POST /api/agent/orders`
- `POST /api/approvals/{orderId}/decision`
- `GET /api/budgets`, `GET /api/inventory`
- `GET /api/audit`, `GET /api/audit/orders/{orderId}`

O requisito de produto é explícito: **um front-end simples, leve, enxuto, minimalista e sem *over-engineering***. Além disso, pelas invariantes do `AGENTS.md`, todas as regras financeiras, de alçada e fornecedor permanecem determinísticas no backend (`service/`).

---

## 2. Fatores de Decisão (Decision Drivers)

1. **Simplicidade operacional:** evitar adicionar runtime Node.js, pipeline de build separado ou segundo container se não houver ganho real.
2. **Peso e manutenção:** bundle mínimo, zero dependências de estado (Redux/Zustand) ou bibliotecas de gráficos.
3. **Aderência à API existente:** consumir diretamente os endpoints JSON REST já prontos e testados, sem duplicar controllers.
4. **Segurança e invariantes:** nenhuma lógica crítica de negócio, cálculo financeiro ou decisão de alçada no cliente; envio de `Idempotency-Key` nas mutações.
5. **Facilidade de teste:** smoke test de assets estáticos no Maven (`FrontendStaticAssetsTest`) e E2E Playwright dedicado (`cd e2e && npx playwright test`).

---

## 3. Opções Consideradas

| Critério | Opção A: HTML + CSS + Vanilla JS (`static/`) | Opção B: Thymeleaf + HTMX | Opção C: SPA (Vite + Preact/React) |
|---|---|---|---|
| **Build / Tooling extra** | Nenhum (0 deps Node) | Nenhum (dep Maven `thymeleaf`) | Alto (`node`, `npm`, `vite`, bundling) |
| **Reuso da API REST atual** | Direto (`fetch` JSON) | Parcial (exige controllers `@Controller` retornando HTML) | Direto (`fetch` JSON) |
| **Complexidade de deploy** | Mesma imagem JAR/Spring Boot | Mesma imagem JAR/Spring Boot | Build multi-stage ou container separado + CORS/proxy |
| **Peso no cliente** | Mínimo (~10–25 KB sem libs) | Mínimo (+ ~14 KB HTMX) | Médio/Alto (framework + runtime) |
| **Ergonomia p/ 4 telas simples** | Alta (formulários, tabelas, modais nativos) | Alta | Alta, mas desproporcional ao escopo |
| **Risco de *over-engineering*** | Muito baixo | Baixo | Alto |

---

## 4. Decisão Proposta

Adotar a **Opção A: HTML5 semântico + CSS moderno (variáveis CSS, Grid/Flexbox) + JavaScript ES Modules (vanilla)** servido diretamente pelo Spring Boot em `src/main/resources/static/`.

### Estrutura mínima prevista (MVP)
```text
src/main/resources/static/
├── index.html
├── styles.css
└── js/
    ├── api.js       # Wrapper fetch (erros, JSON, Idempotency-Key)
    ├── app.js       # Navegação por abas/hash e estado local mínimo
    └── views.js     # Renderização de Pedidos, Aprovações, Orçamento/Estoque e Auditoria
```

> **Nota de evolução (*as-built*, pós-redesign Obsidian `#0F172A` e login federado OAuth2 — PR #103/#104 e PR #117–#120):** a stack permanece 100% vanilla e sem build Node, mas o monólito `views.js` (4.533 linhas) e `styles.css` (1.881 linhas) foram substituídos por CSS/ES Modules coesos (`"/styles/**"` liberado via `GET`/`HEAD` em `SecurityConfig`). A interface passou a oferecer homepage pública (`#home`) e login 100% SSO federado (`#login` GitHub/Google), sem textarea nem decodificação local de JWT (`decodeJwtSession` removido): a sessão é mantida via cookie `HttpOnly` `pa_session` e carregada em memória via `GET /api/auth/me` (`credentials: "same-origin"`):
> ```text
> src/main/resources/static/
> ├── index.html                    # App Shell (sidebar 236px + mobile drawer + views públicas)
> ├── styles/
> │   ├── tokens.css                # Neutros + paleta Obsidian (#0F172A)
> │   ├── layout.css                # Shell, sidebar, responsivo e utilitários
> │   ├── components.css            # Botões, pills, tabelas, KPIs, modais e drawers
> │   ├── views.css                 # Split-view Assistente, Inbox Aprovações, Suppliers e Audit
> │   └── public.css                # Homepage pública (#home) e Login SSO (#login)
> └── js/
>     ├── api.js                    # Wrapper fetch (credentials: same-origin), SSE, AbortSignal, /api/auth/me e Idempotency-Key
>     ├── domain.js                 # Dicionário PT-BR e segmentos orçamentários
>     ├── app.js                    # Router hash (#home, #login + 6 views), shell mobile e banner global
>     ├── ui/
>     │   ├── dom.js                # Helpers anti-XSS (el/textContent), formatadores e statusBadge
>     │   ├── feedback.js           # Banner persistente com ruleTriggered
>     │   └── manual-order-modal.js # Modal compartilhado (#manual-order-dialog) entre #assistant e #orders
>     └── views/
>         ├── home.js               # #home (homepage pública institucional + CTA para #login)
>         ├── login.js              # #login (SSO federado GitHub/Google via /api/auth/providers)
>         ├── assistant.js          # #assistant (split-view 3 colunas 100dvh, SSE, prévia, empty state)
>         ├── orders.js             # #orders (tabela 6 colunas, filtros e #order-drawer)
>         ├── approvals.js          # #approvals (inbox master-detail, sticky bar, atalhos J/K/A/R)
>         ├── resources.js          # #resources (KPIs, barras finas 6px, dialog de política e estoque)
>         ├── suppliers.js          # #suppliers (sub-abas, modais CRUD com erro inline, erro isolado)
>         └── audit.js              # #audit (KPIs, ledger e #audit-drawer anti-XSS)
> ```

### Por que esta opção vence para este MVP
- Aproveita 100% da API REST já existente sem criar camada extra de controllers HTML.
- Zero custo de infraestrutura, CI ou build adicional (continua apenas `mvn package`).
- Atende diretamente `PROCU-17` a `PROCU-20` com escopo enxuto e fácil leitura.

---

## 5. Consequências

### Positivas
- **Zero dependências externas** e build/testes rápidos no CI atual.
- **Mesma origem (same-origin):** sem configuração de CORS ou proxy em dev/prod.
- **Foco no domínio:** esforço concentrado em clareza de UX, idempotência e feedback de erro.

### Negativas / Trade-offs aceitos
- Sem *type-checking* nativo em TypeScript nem reatividade declarativa de framework.
- Renderização de HTML via DOM/templates JS exige cuidado explícito contra XSS (usar `textContent` / escaping em vez de `innerHTML` com dados não confiáveis).

### Mitigações
- Manter funções pequenas e coesas em `api.js`, `js/ui/*.js` e `js/views/*.js` (sem *barrel files*).
- Usar `textContent` para qualquer dado vindo da API ou do usuário (inclusive texto livre do agente e justificativas).
- Garantir cobertura mínima via teste de integração/E2E verificando carregamento de `/` e assets estáticos.

---

## 6. Gatilhos para Revisão (Revisit Triggers)

Reavaliar esta decisão (migrar para **Opção B** ou **Opção C**) apenas se:
- O número de telas e fluxos interativos crescer significativamente além do MVP atual;
- Passarmos a exigir estado compartilhado complexo, *streaming* em tempo real ou editor rico;
- Houver necessidade de um time dedicado de front-end trabalhando em paralelo com design system compartilhado.
