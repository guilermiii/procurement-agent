# ADR-0007: Streaming Autenticado de Eventos por Etapa via `fetch` SSE (`POST`)

- **Status:** Accepted *(Estende o ADR-0006 para o feedback progressivo V2 — `RF-09`)*
- **Data:** 2026-12-28
- **Escopo:** `POST /api/agent/orders/stream`, eventos estruturados `step`/`result`/`error`, correlação `traceId`/`spanId`, preservação de idempotência e compatibilidade com `POST /api/agent/orders`
- **Referências:** [ADR-0001](0001-minimalist-frontend-stack.md), [ADR-0002](0002-backend-stack-and-architecture.md), [ADR-0006](0006-guided-chat-ui-and-progressive-feedback.md), [prd/conversational-agent.md](../prd/conversational-agent.md)

---

## 1. Contexto

No V1 conversacional ([ADR-0006](0006-guided-chat-ui-and-progressive-feedback.md)), a aba *Assistente IA* consome `POST /api/agent/orders` de forma síncrona exibindo apenas um indicador genérico de carregamento (`aria-live="polite"`). Durante turnos que envolvem classificação de intenção, busca no catálogo, verificação de estoque/cotações e chamada ao LLM, o usuário não tem visibilidade do andamento real da execução.

O requisito **RF-09** do [PRD conversacional](../prd/conversational-agent.md) prevê feedback progressivo por etapa durante o processamento do agente, preservando:
1. Autenticação obrigatória via JWT (`Authorization: Bearer <token>`).
2. Idempotência por turno (`Idempotency-Key` no header) e corpo JSON (`AgentOrderRequest`).
3. Correlação distribuída (`traceId`/`spanId` já configurados via Micrometer + OpenTelemetry em `application.yml`).
4. Zero vazamento de prompts internos, segredos, tokens ou conteúdo sensível nos eventos de progresso.
5. Compatibilidade total com `POST /api/agent/orders` síncrono (clientes REST, UI atual até o V2 `RF-09B` e evals).

---

## 2. Fatores de Decisão (Decision Drivers)

1. **Segurança de autenticação e headers customizados:** o endpoint precisa aceitar `Authorization: Bearer <jwt>` e `Idempotency-Key` no header, nunca via query string (evitando vazamento em logs de proxy, histórico do navegador e métricas).
2. **Simplicidade operacional e compatibilidade com Spring Boot 3.4.5:** aproveitar `SseEmitter` do `spring-boot-starter-web` existente, sem introduzir WebFlux reativo nem WebSockets bidirecionais.
3. **Semântica unidirecional e compatibilidade com `fetch()` streaming:** o fluxo é estritamente `request (POST JSON) -> stream unidirecional de eventos (text/event-stream)`.
4. **Resiliência (timeout, abort e idempotência):** garantir liberação de recursos em desconexão/timeout do cliente e reutilizar integralmente o mesmo `ProcurementAgent` e `IdempotencyService`.
5. **Privacidade e observabilidade:** emitir apenas identificadores e rótulos estáticos/determinísticos por etapa, correlacionados com `traceId`/`spanId`.

---

## 3. Opções Consideradas

| Critério | **Opção A (Adotada): SSE via `POST` (`SseEmitter`) + `fetch()` streaming** | Opção B: `EventSource` nativo (`GET`) | Opção C: WebSocket / STOMP bidirecional |
| :--- | :--- | :--- | :--- |
| **`Authorization: Bearer` header** | Sim (nativo via `fetch()`) | Não (`EventSource` não permite headers customizados) | Complexo (requer auth no handshake/frames) |
| **`Idempotency-Key` header + body JSON** | Sim | Não (exigiria query params, inseguro) | Customizado |
| **Vazamento de token em URL/logs** | Não | Alto risco se usar `?token=` | Médio |
| **Dependências extras no backend** | Zero (`spring-boot-starter-web` já possui `SseEmitter`) | Zero | Alto (`spring-boot-starter-websocket` + broker/sessão) |
| **Complexidade de proxy/infra** | Baixa (`text/event-stream`, `X-Accel-Buffering: no`) | Baixa | Média/Alta (upgrade WS stateful) |
| **Compatibilidade com endpoint síncrono** | Total (`POST /api/agent/orders` intacto) | Total | Total |

---

## 4. Decisão

1. **Adotar `POST /api/agent/orders/stream` retornando `text/event-stream` via `SseEmitter`**, projetado para consumo por `fetch()` com `ReadableStream` (a ser implementado no cliente na `PROCU-41` / `RF-09B`).
2. **Preservar `POST /api/agent/orders` síncrono intacto** para compatibilidade com clientes existentes, evals e fallback progressivo.
3. **Autenticação e headers obrigatórios:**
   - Protegido pela regra `/api/** -> authenticated()` no `SecurityConfig` (`401 Unauthorized` sem JWT válido, em `application/problem+json`).
   - Exige header `Idempotency-Key` (`@NotBlank`) e corpo JSON `AgentOrderRequest` (`@Valid`).
   - Rejeita o uso de tokens ou `Idempotency-Key` via query string.
4. **Protocolo de eventos estruturados (JSON por evento):**
   - `event: step` (`AgentStepEvent`): `{ step, label, status, timestamp, traceId, spanId }` — rótulos estáticos/determinísticos (ex.: `VALIDATING_IDEMPOTENCY`, `REPLAYING_RESPONSE`, `LOADING_HISTORY`, `CLASSIFYING_INTENT`, `CHECKING_SCOPE`, `EXECUTING_AGENT`, `SEARCHING_CATALOG`, `CHECKING_INVENTORY`, `CHECKING_BUDGET`, `CHECKING_ORDERS`, `SUBMITTING_ORDER`, `PREPARING_PREVIEW`, `COMPLETED`). **Nunca** inclui prompts, mensagens do usuário, valores monetários, tokens JWT ou segredos.
   - `event: result` (`AgentOrderResponse`): payload final idêntico ao de `POST /api/agent/orders`, emitido uma única vez antes de `complete()`.
   - `event: error` (`AgentStreamErrorEvent`): `{ status, error, message, ruleTriggered, timestamp, traceId, spanId }` — mapeado para códigos seguros (`400`/`403`/`404`/`409`/`422`/`500`/`503`/`504`) sem stack traces nem detalhes internos.
5. **Execução assíncrona com propagação de tracing, limite de concorrência e cleanup seguro:**
   - Capturar `traceId` e `spanId` do MDC na thread da requisição HTTP e propagá-los para a thread virtual que executa o turno (com restauração/limpeza em `finally`).
   - Limitar concorrência via `Semaphore` (`procurement.agent.stream-max-concurrent`, padrão `32`), respondendo `503 STREAM_CAPACITY_EXCEEDED` sem abrir novas threads quando esgotado.
   - Configurar timeout explícito via `procurement.agent.stream-timeout` (padrão `PT60S`), emitir `504 GATEWAY_TIMEOUT` em `onTimeout`, interromper a virtual thread trabalhadora em cancelamento/timeout e liberar a permissão exatamente uma vez no `finally`.
   - `SecurityConfig` libera explicitamente `DispatcherType.ASYNC` e `DispatcherType.ERROR` (preservando autenticação na requisição inicial) e `writeProblemDetail` protege com `response.isCommitted()`.
6. **Preservação integral de idempotência:**
   - O stream delega ao mesmo fluxo `ProcurementAgent.handleRequest(...)`, garantindo hash idempotente, replay sem custo de LLM e lock de conversa (`409 Conflict` em concorrência).

---

## 5. Consequências

### Positivas
- Elimina qualquer necessidade de passar JWT em query string.
- Reaproveita integralmente `ProcurementAgent`, `TurnContextCollector`, `IdempotencyService` e `SecurityConfig`.
- Zero novas dependências Maven ou mudanças de schema Flyway.
- Correlação ponta a ponta com logs e traces via `traceId`/`spanId`.

### Negativas / Trade-offs aceitos
- No front-end (`PROCU-41`), será necessário um pequeno parser de frames SSE sobre `fetch()` + `ReadableStream` (em vez de `EventSource` nativo).
- Proxies reversos (Nginx/Ingress) em produção devem respeitar `X-Accel-Buffering: no` e timeout compatível com `procurement.agent.stream-timeout`.
- Como `SseEmitter` retorna `200 OK` ao iniciar o stream, erros de negócio/conflito ocorridos após o início da resposta chegam como `event: error` no corpo do stream (enquanto `401` e erros de validação de entrada/headers continuam como HTTP `401`/`400` antes do stream iniciar).

### Mitigações
- Testes de integração cobrindo stream completo (`step` + `result`), `401` sem token, erro de negócio/conflito (`event: error`), desconexão/abort seguro e preservação de idempotência (replay sem duplicar `PurchaseOrder`).
- Rótulos de `AgentStepEvent` definidos como constantes estáticas no backend.

---

## 6. Gatilhos para Revisão (Revisit Triggers)

Reavaliar esta decisão caso:
1. O produto passe a exigir comunicação bidirecional em tempo real (ex.: cancelamento interativo mid-token ou colaboração multiusuário na mesma conversa), justificando WebSockets.
2. O backend migre para stack reativa (WebFlux) ou streaming token-a-token direto do provedor LLM com controle de *backpressure*.
