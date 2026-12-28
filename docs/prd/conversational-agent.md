# PRD — Experiência Conversacional do Agente de Compras de TI

- **Status:** Approved v1 (decisões de produto consolidadas)
- **Data:** 2026-12-28
- **Owner:** Product Management (Procurement Agent)
- **Público-alvo:** Colaboradores de TI (solicitantes), Aprovadores (`IT_MANAGER` / `IT_DIRECTOR`), Compras/Admin de TI
- **Contexto relacionado:** [business-rules.md](../product/business-rules.md) *(specs locais não versionadas: `docs/specs/conversational-agent-spec.md`, `docs/specs/frontend-ux-evolution-spec.md`)*
- **ADRs decorrentes:** [ADR-0003](../adr/0003-conversational-multi-turn-and-query-mode.md) · [ADR-0004](../adr/0004-deterministic-lexical-catalog-search.md) · [ADR-0005](../adr/0005-department-scope-guard-and-beneficiary-team.md) · [ADR-0006](../adr/0006-guided-chat-ui-and-progressive-feedback.md)

---

## 1. Problema e Oportunidade

Hoje o agente de compras em `POST /api/agent/orders` funciona como um **formulário de envio único (*one-shot*) disfarçado de chat**. Na prática, isso gera atrito real em três situações cotidianas:

1. **Pedidos naturais e incompletos falham sem ajudar:** quando alguém escreve *"preciso de monitores para o time de engenharia"*, o backend faz busca por igualdade exata (`LOWER(TRIM(item_name))`). `"monitores"` não encontra `"monitor 27 polegadas"`, não existe ferramenta para buscar no catálogo, e o agente não consegue sugerir opções reais nem conduzir o esclarecimento na mesma conversa.
2. **Itens fora do catálogo viram beco sem saída:** quando alguém pede *"preciso de licenças de windows-server"*, o item não existe no catálogo homologado. Hoje não há fluxo para distinguir *"não existe ainda"* de *"erro 404"*, nem para transformar essa demanda em uma solicitação rastreável de inclusão no catálogo.
3. **Perguntas puras correm risco de gerar efeitos colaterais:** não existe separação clara entre **consultar** (*"qual meu orçamento?"*, *"meus pedidos"*, *"por que trello gratuito é bloqueado?"*) e **transacionar** (*"comprar 1 mouse sem fio"*). Em especial, o fallback determinístico de Shadow IT pode registrar um pedido `REJECTED` mesmo quando o usuário só fez uma pergunta informativa.

**Oportunidade:** transformar o agente em um **copiloto conversacional de compras** que entende intenção natural, responde consultas com segurança, conduz esclarecimentos *multi-turn* com opções reais do catálogo e encaminha demandas fora do catálogo — **sem enfraquecer** as regras determinísticas de alçada, orçamento, InfoSec, SoD e auditoria.

---

## 2. Objetivos e Métricas de Sucesso

### Objetivos de Produto
- Permitir que solicitantes peçam e consultem compras em linguagem natural **sem precisar decorar nomes exatos do catálogo, IDs ou sintaxe interna**.
- Eliminar a perda de contexto quando o agente precisa de esclarecimento (`NEEDS_CLARIFICATION`).
- Garantir **zero efeitos colaterais transacionais** em consultas puras (orçamento, catálogo, estoque, status de pedidos, dúvidas de política).
- Dar um destino útil e rastreável para demandas de itens ainda não homologados (ex.: `windows-server`).

### Métricas de Sucesso (KPIs)
| Métrica | Baseline atual | Meta após V1/V2 |
| --- | --- | --- |
| Taxa de conclusão de pedido via chat sem reescrever o prompt do zero | Baixa (sem thread *multi-turn*; texto só é preservado em `REJECTED`/`NEEDS_CLARIFICATION`) | ≥ 75% dos pedidos ambíguos resolvidos em ≤ 3 turnos |
| Consultas informativas que criam PO indevida no banco | Risco ativo (fallback Shadow IT) | **0** POs criadas em modo consulta |
| Erros `404` exibidos ao usuário por plural/hífen/variação de nome | Frequente em texto livre | Redução ≥ 80% (via busca fuzzy/aliases + resposta guiada) |
| Demandas fora do catálogo transformadas em triagem estruturada | 0% (beco sem saída) | 100% com opção explícita de abrir solicitação |
| Acurácia no `golden-dataset.json` (todos os 19 casos atuais: `N-01..N-05`, `B-01..B-05`, `A-01..A-04`, `P-01..P-05`) | 100% dos critérios atuais *(com ressalva: `A-03` hoje usa overload fixando `TI` no eval runner)* | **Sem regressão** + novos cenários conversacionais e de consulta |

---

## 3. Personas e Casos de Uso Principais

1. **Solicitante de TI (ex.: dev, tech lead, analista)**
   - Quer pedir equipamentos/licenças escrevendo como fala no Slack (*"preciso de monitores para o time de engenharia"*).
   - Quer consultar rapidamente: *"tenho orçamento OPEX?"*, *"existe cabo HDMI no estoque?"*, *"como ficou meu pedido #12?"*.
   - Quer saber alternativas homologadas sem levar um bloqueio seco.
2. **Aprovador (`IT_MANAGER` / `IT_DIRECTOR`)**
   - Precisa continuar recebendo pedidos **estruturados**, com preço determinístico, 3 cotações, regra acionada, time beneficiário claro e alçada respeitada.
3. **Administrador de TI / Compras**
   - Precisa receber solicitações estruturadas de novos itens/licenças ausentes (ex.: `windows-server`) para homologação e cotação, sem aprovar compra ad-hoc fora do catálogo.

---

## 4. Requisitos Funcionais (Priorização MoSCoW)

### Must Have (Essencial — V1)
- **RF-01 — Separação explícita `Consulta` vs `Transação`:** perguntas sobre catálogo, estoque, orçamento, políticas ou pedidos **nunca** podem disparar criação de `PurchaseOrder` nem acionar o fallback determinístico de Shadow IT.
- **RF-02 — Busca flexível no catálogo:** encontrar itens por termo parcial, plural/singular, variação de hífen/espaço e aliases (ex.: `"monitores"` → `monitor 27 polegadas`; `"windows-server"` normalizado antes da busca).
- **RF-03 — Tools de consulta *read-only* seguras:**
  - Buscar/listar catálogo homologado (e indicar alternativas para Shadow IT).
  - Consultar estoque interno / pool de licenças SaaS.
  - Consultar pedidos e status **exclusivamente do usuário autenticado** (identidade derivada do JWT no backend, nunca aceita como parâmetro do modelo).
- **RF-04 — Conversa *multi-turn* com isolamento por usuário:** manter histórico de conversa por `conversationId` vinculado ao `sub` do JWT (bloqueando acesso de terceiros), permitindo responder perguntas de esclarecimento sem repetir o pedido inteiro. Cada turno mantém `Idempotency-Key` própria.
- **RF-05 — Distinção entre *departamento orçamentário* e *time beneficiário*:** pedidos como *"para o time de engenharia"* não devem ser rejeitados automaticamente se o orçamento vier do departamento `TI` do JWT; rejeição `DEPARTMENT_NOT_ALLOWED` permanece para solicitações claramente de outro setor (ex.: `Financeiro`, preservando `A-03`).
- **RF-06 — Experiência de chat clara e guiada:** histórico de mensagens, renderização segura contra XSS (`textContent`), cards estruturados para opções do catálogo/orçamento/pedidos e **chips clicáveis de resposta rápida** (ex.: quantidade, item sugerido, confirmar envio).

### Should Have (Alto valor — V2)
- **RF-07 — Fluxo estruturado para item fora do catálogo (*"windows-server"*):** quando a busca não encontra item homologado, o agente explica claramente a ausência, lista itens similares (se houver) e oferece um **card de solicitação de inclusão no catálogo** (item, edição/versão, quantidade, justificativa, time beneficiário) para triagem de TI/Compras — **sem** contornar a exigência de 3 cotações.
- **RF-08 — Confirmação explícita antes de submeter compra:** para pedidos montados em múltiplos turnos, apresentar um resumo final (item, quantidade, fornecedor elegível, valor total calculado pelo backend, alçada esperada) antes de efetivar `submitPurchaseOrder`.
- **RF-09 — Feedback progressivo durante processamento:** indicar etapas da execução (ex.: *"Consultando catálogo..."*, *"Verificando estoque e cotações..."*), via SSE ou indicador estruturado por etapa.

### Could Have (Futuro — V3)
- **RF-10 — Busca semântica por embeddings (`pgvector`):** encontrar itens por descrição conceitual sem depender apenas de aliases cadastrados (ex.: *"tela grande para edição"* → `monitor 27 polegadas`).
- **RF-11 — Histórico persistente entre sessões/dispositivos** com política explícita de retenção LGPD.

### Won't Have (Fora do escopo — Non-Goals)
- Comprar automaticamente item **sem** estar no catálogo homologado e **sem** 3 cotações de fornecedores `ACTIVE`.
- Permitir que o LLM decida identidade (`requester`), departamento orçamentário, preços, alçadas ou status transacional final.
- Alterar migrations Flyway já existentes (`V1..V10`) ou remover `POST /api/agent/orders` (preservado para compatibilidade e evals existentes).
- Executar evals com LLM no CI padrão (`mvn verify -DexcludedGroups=eval`).
- Substituir o fluxo humano de aprovação (`IT_MANAGER` / `IT_DIRECTOR`).

---

## 5. Jornadas de Referência

### Jornada A — *"preciso de monitores para o time de engenharia"*
1. Usuário envia a mensagem no chat.
2. Sistema identifica intenção de pedido com ambiguidade (plural + sem quantidade/prazo).
3. Agente busca `"monitor"` no catálogo e encontra `monitor 27 polegadas` (R$ 1.800,00, CAPEX, 3 cotações `ACTIVE`, 0 em estoque interno).
4. Agente distingue *time beneficiário* (`engenharia`) de *departamento orçamentário* (`TI` do JWT).
5. Responde com opções encontradas + chips rápidos (`1 unidade`, `2 unidades`, `3 unidades`, `Informar prazo`).
6. Usuário clica ou responde `"2 unidades, sem pressa"` na mesma conversa.
7. *(V1)* Backend calcula total, verifica saldo CAPEX e cria `PENDING_APPROVAL` (`IT_MANAGER`). *(V2 — `RF-08`: apresenta resumo determinístico para confirmação explícita antes de submeter.)*

### Jornada B — *"preciso de licencas de windows-server"*
1. Usuário envia a mensagem no chat.
2. Sistema normaliza (`windows-server` → `windows server`, removendo prefixo `"licenca de"`) e busca no catálogo.
3. Não há item correspondente. **Não exibe erro `404`.**
4. Agente informa que `windows-server` ainda não está homologado no catálogo, mostra itens de software/licença disponíveis (ex.: `jira software` com pool interno) e pergunta detalhes (edição Standard/Datacenter, nº de licenças/CALs, justificativa).
5. (V2) Usuário confirma abertura de **solicitação de novo item** para triagem de TI/Compras.

### Jornada C — *"por que o trello gratuito é bloqueado?"* ou *"como está meu pedido #12?"*
1. Usuário envia pergunta em linguagem natural.
2. Sistema classifica como **consulta** (*read-only*).
3. Agente responde com a política real, alternativa homologada (`jira software`) ou dados do pedido #12 (validando `requester == jwt.sub`).
4. **Nenhuma** `PurchaseOrder` é criada no banco e o fallback de Shadow IT **não** dispara.

---

## 6. Decisões de Arquitetura Consolidadas (ADRs)

A partir da aprovação deste PRD, as decisões arquiteturais do V1 foram formalizadas nos ADRs abaixo:

| Tema | Decisão adotada (V1) | ADR | Impacto de produto |
| --- | --- | --- | --- |
| **Conversa *multi-turn* e modo consulta** | Persistência em PostgreSQL (`V11`) + evolução de `POST /api/agent/orders` + separação `QUERY`/`TRANSACTION` | [ADR-0003](../adr/0003-conversational-multi-turn-and-query-mode.md) | Elimina efeito colateral em consultas e preserva o fluxo atual de pedidos diretos |
| **Busca no catálogo** | Busca lexical determinística + aliases + ranking (embeddings ficam para V3) | [ADR-0004](../adr/0004-deterministic-lexical-catalog-search.md) | Resolve plurais, hífens, acentos, prefixos e ausência sem erro `404` |
| **Demanda fora do catálogo e subtimes** | `DepartmentScopeGuard` + `beneficiary_team` em `V11` (ticket `RF-07` fica para V2) | [ADR-0005](../adr/0005-department-scope-guard-and-beneficiary-team.md) | Diferencia *"time de engenharia"* de *"setor Financeiro"* sem debitar `TI` |
| **Experiência de front-end e feedback progressivo** | Evolução incremental em Vanilla JS + chips determinísticos (SSE fica para V2) | [ADR-0006](../adr/0006-guided-chat-ui-and-progressive-feedback.md) | Entrega chat guiado seguro com baixo custo e sem reescrever para SPA |

---

## 7. Riscos, Premissas e Dependências

- **Risco — Regressão no `golden-dataset.json`:** tornar o agente mais "conversacional" pode fazer `A-01`/`A-02` submeterem indevidamente ou `A-03` deixar de rejeitar `Financeiro`. **Mitigação:** manter suite `mvn test -Dgroups=eval` obrigatória ao alterar prompts/tools e adicionar casos novos para os exemplos deste PRD.
- **Risco — Custo e latência de tokens:** histórico longo encarece cada turno. **Mitigação:** janela deslizante (ex.: últimas 8–10 mensagens) + limite top-5 em buscas de catálogo.
- **Risco — Vazamento de dados entre usuários:** `listMyOrders` e `conversationId` mal isolados exporiam pedidos/conversas de terceiros. **Mitigação:** filtragem estrita por `jwt.sub` no backend (`ToolContext` / service).
- **Risco — Divergência `CATALOG_ITEM_NOT_FOUND` (doc vs código):** `OrderService` atualmente lança `404` incondicionalmente (inclusive via tool). **Mitigação:** alinhado para o V1 conforme [ADR-0004](../adr/0004-deterministic-lexical-catalog-search.md) (spec local `docs/specs/conversational-agent-spec.md`, Slice 1).
- **Risco — `A-03` no eval runner:** `ProcurementEvalRunnerTest` hoje usa o overload que fixa `"TI"` mesmo para `A-03` (`Financeiro`). **Mitigação:** corrigido no V1 conforme [ADR-0005](../adr/0005-department-scope-guard-and-beneficiary-team.md) (`DepartmentScopeGuard` + overload de 4 argumentos).
- **Dependência:** `PROCU-24` (*intent-first order intake*) já está implementado na base de código (ver `docs/product/business-rules.md` e aba *Assistente IA* em `src/main/resources/static/`); a experiência conversacional V1 evolui diretamente sobre ela.

---

## 8. Decisões de Produto Consolidadas

1. **Front-end e interatividade:** evolução incremental da interface web atual, adicionando experiência de chat guiado e feedback progressivo por etapa (sem reestruturação completa para SPA nesta fase).
2. **Busca no catálogo (V1):** foco em busca flexível determinística (plural/singular, hífen, prefixos e sinônimos comuns); busca semântica por embeddings fica para evolução futura (V3).
3. **Confirmação explícita (`RF-08`, V2):** pedidos completos e claros em 1 único turno mantêm execução direta (compatível com o fluxo atual); em conversas *multi-turn* ou pedidos acima do limite de aprovação automática, exibir resumo determinístico para confirmação explícita antes de submeter.
4. **Fora do catálogo (`RF-07`, ex.: *windows-server*):** no **V1**, o agente explica claramente a ausência sem retornar erro `404`, sugere itens próximos e coleta detalhes; o fluxo rastreável de solicitação de inclusão no catálogo entra em entrega separada logo após o V1 (**V2**).
