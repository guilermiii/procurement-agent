# Padrões de Código e Projeto — Procurement Agent

## 1. Tratamento de Erros Global
- Usar `@RestControllerAdvice` com `ProblemDetail` (nativo do Spring Boot 3) ou `record ErrorResponse` padronizado.
- Mapeamento HTTP:
  - `400 Bad Request` — validação/entrada inválida (`@Valid`, header ausente, constraint violation).
  - `401 Unauthorized` — JWT ausente, inválido ou expirado (`SecurityConfig`).
  - `403 Forbidden` — role/autoridade insuficiente (`SecurityConfig`).
  - `404 Not Found` — recurso inexistente.
  - `409 Conflict` — conflito de `Idempotency-Key`, duplicidade de cadastro mestre ou transição de status/TTL inválida.
  - `422 Unprocessable Entity` — regra de negócio violada (ex.: orçamento insuficiente, fornecedor bloqueado, SoD), com propriedade `ruleTriggered`.

## 2. API, DTOs e Valores Monetários
- Nunca expor entidades JPA diretamente no `controller/`.
- Usar `record` para Request/Response DTOs com Bean Validation (`@NotBlank`, `@NotNull`, `@Positive`).
- Todo `@RestController` deve declarar `@Tag` e todo endpoint HTTP deve declarar `@Operation` (e `@ApiResponses` quando aplicável), usando apenas `springdoc-openapi-starter-webmvc-api` (**sem** Swagger UI, preservando CSP estrita e `/v3/api-docs` autenticado via JWT).
- Valores monetários sempre em `BigDecimal` (nunca `double`/`float`).

## 3. Logs e Auditoria
- Proibido usar `System.out.println`; usar SLF4J (`LoggerFactory.getLogger(...)`).
- Toda decisão do agente ou aprovação/rejeição humana grava em `audit_logs` com `purchaseOrderId` e `ruleTriggered`.

## 4. Agente de IA (`agent/`)
- *System prompt* em `src/main/resources/prompts/`, nunca em string longa hardcoded no Java.
- *Tools* nunca alteram o banco diretamente — sempre chamam um `service/` (onde vivem as regras determinísticas).
- Registrar `prompt_tokens`, `completion_tokens` e custo estimado em toda execução do agente.

## 5. Formatação, Qualidade Estática e Git
- Formatação Java automática via **Spotless** (`mvn spotless:apply` local; `spotless:check` no `mvn verify`).
- Novas regras de negócio e códigos `ruleTriggered` devem usar `@BusinessRule` / `@BusinessRules` (metadado puramente descritivo, zero execução via *reflection*) e `RuleCode`. Ao alterar regras ou códigos, regenerar `docs/product/rule-catalog.md` com `mvn test -Dtest=BusinessRuleCatalogTest -DupdateRuleCatalog=true` (travado no CI).
- Regras estruturais (ausência de `System.out`, Lombok, exposição de `@Entity`, DTOs como `record`, mutações diretas em `repository`, `@Tag`/`@Operation` nos controllers, `@BusinessRule` em `PolicyService` e convenção `RN-XX` com unwrap de `@BusinessRules`) são validadas automaticamente por **ArchUnit** (`ArchitectureTest`).
- Bugs em bytecode, segurança estática e performance são verificados por **SpotBugs + FindSecBugs** (`Medium`/`High`) e **SpotBugs `PERFORMANCE`** (`threshold=Low`, `config/spotbugs/spotbugs-perf-include.xml`) no `mvn verify`.
- Commits no padrão Conventional Commits (`feat:`, `fix:`, `docs:`, `test:`, `chore:`).
- Nunca commitar `target/`, `.env*`, segredos ou arquivos de IDE.
