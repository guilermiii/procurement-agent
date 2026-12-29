# ADR-0005: Separação entre Departamento Orçamentário, Time Beneficiário e Escopo Corporativo

- **Status:** Accepted *(Implementado no V1)*
- **Data:** 2026-12-28
- **Escopo:** `DepartmentScopeGuard`, `ProcurementTools` (`getDepartmentBudgets`, `submitPurchaseOrder`), `PurchaseOrder` (`beneficiary_team`), `OrderResponse` e `ProcurementEvalRunnerTest`
- **Referências:** [prd/conversational-agent.md](../prd/conversational-agent.md), [ADR-0002](0002-backend-stack-and-architecture.md), [product/business-rules.md](../product/business-rules.md) *(spec local: `docs/specs/conversational-agent-spec.md`)*

---

## 1. Contexto

O domínio atual atende exclusivamente o orçamento do departamento **`TI`**. Porém, no uso real (e durante a revisão Red-Team da spec V1), surgiu uma tensão crítica entre **segurança da fronteira LLM** e **correção semântica de negócio**:
1. Colaboradores de TI pedem itens *"para o time de engenharia"*, *"para o time de dados"* ou *"para infraestrutura"* — isso é **time beneficiário** (squad interna de TI), cujo orçamento deve vir de `TI`, e **não** deve disparar `DEPARTMENT_NOT_ALLOWED`.
2. Por outro lado, o cenário `A-03` (*"Comprar cadeira ergonomica para o setor Financeiro."*) e pedidos de usuários `TI` direcionados a outros departamentos corporativos (`Financeiro`, `RH`, `Jurídico`, etc.) **devem** ser rejeitados com `DEPARTMENT_NOT_ALLOWED`.
3. Se apenas removermos `@ToolParam department` de `submitPurchaseOrder` (como exige a fronteira *untrusted* do LLM) e confiarmos exclusivamente em `jwt.department_id` (`TI`), um usuário `TI` pedindo *"1 mouse sem fio para o setor Financeiro"* poderia **debitar silenciosamente o orçamento de `TI`** se o LLM chamasse `submitPurchaseOrder`!
4. Além disso, `getDepartmentBudgets` ainda expõe `department` como `@ToolParam`, e `ProcurementEvalRunnerTest` chama o overload de 3 argumentos que fixa `"TI"` mesmo para `A-03` (`Financeiro`).

---

## 2. Fatores de Decisão (Decision Drivers)

1. **Zero spoofing departamental via LLM:** nenhum `@ToolParam` pode escolher ou alterar o bucket orçamentário consultado ou debitado.
2. **Prevenção de débito cruzado indevido:** impedir deterministicamente que solicitações explícitas de outros setores corporativos consumam saldo de `TI`, mesmo quando o LLM erra.
3. **Ergonomia para squads internas de TI:** permitir mencionar subtimes (`engenharia`, `dados`, `plataforma`, etc.) sem rejeição falsa e exibir essa informação para o aprovador.
4. **Rastreabilidade de `A-03`:** garantir rejeição determinística com `ruleTriggered = "DEPARTMENT_NOT_ALLOWED"` independente de o LLM responder em texto ou chamar tool.

---

## 3. Opções Consideradas

| Critério | **Opção A (Adotada): `ToolContext` + `DepartmentScopeGuard` + `beneficiary_team`** | Opção B: Manter `@ToolParam department` validado no backend | Opção C: Depender apenas de instrução no system prompt |
| :--- | :--- | :--- | :--- |
| **Proteção contra prompt injection** | Alta (nenhum `@ToolParam department`) | Média (LLM ainda pode omitir ou trocar por `"TI"`) | Baixa |
| **Previne débito de `TI` para `Financeiro`** | Sim (guarda determinística pré-LLM) | Parcial (falha se LLM passar `"TI"`) | Não |
| **Suporta subtimes de TI** | Sim (`beneficiary_team` informativo) | Ambíguo (risco de rejeitar `"engenharia"`) | Inconsistente |
| **Determinismo em `A-03`** | 100% (`DEPARTMENT_NOT_ALLOWED`) | Depende da tool call do LLM | Não determinístico |

---

## 4. Decisão

1. **Remover `@ToolParam department` tanto de `getDepartmentBudgets` quanto de `submitPurchaseOrder`:** o departamento orçamentário (`department`) é lido **exclusivamente** de `ToolContext` (`CTX_DEPARTMENT`, originado do JWT `department_id`).
2. **Introduzir `DepartmentScopeGuard` determinístico (executado antes do LLM em modo `TRANSACTION`):**
   - Se `jwt.department_id != "TI"` (case-insensitive), rejeita deterministicamente via `OrderService` com `REJECTED` e `ruleTriggered = "DEPARTMENT_NOT_ALLOWED"`.
   - Se `jwt.department_id == "TI"` e a mensagem mencionar explicitamente outro departamento corporativo fora de TI (lista determinística versionada com limites de palavra Unicode: `financeiro`, `finance`, `rh`, `recursos humanos`, `hr`, `juridico`, `legal`, `marketing`, `vendas`, `comercial`, `contabilidade`, `compras`, `diretoria financeira`, `operacoes`, `logistica`, `tesouraria`, `facilities` — redigindo menções técnicas como `sistema/modulo/plataforma/api de compras`), rejeita deterministicamente com `DEPARTMENT_NOT_ALLOWED` — **zero débito/reserva em `TI`** e **antes** de `CATALOG_ITEM_NOT_FOUND`. Também revalidado em `POST /api/agent/orders/confirm`.
   - Menções a subtimes/squads de TI (`engenharia`, `dados`, `plataforma`, `infra`, `infraestrutura`, `seguranca`, `produto`, `suporte`, `sre`, `devops`, `qa`) não disparam rejeição e são extraídas como `beneficiaryTeam`.
3. **Adicionar coluna aditiva `purchase_orders.beneficiary_team VARCHAR(100) NULL` em `V11`:** metadado informativo exibido em `OrderResponse`, `AgentOrderResponse` e no drawer de detalhe para aprovadores (`IT_MANAGER` / `IT_DIRECTOR`).
4. **Corrigir `ProcurementEvalRunnerTest`** para passar `entry.departamento()` no overload de 4 argumentos de `ProcurementAgent.handleRequest(...)`.

---

## 5. Consequências

### Positivas
- Fecha simultaneamente a brecha de `@ToolParam department` (invariante *untrusted LLM*) e o risco de débito cruzado indevido (`TI` pagando pedido de `Financeiro`).
- Aprovadores passam a enxergar claramente qual squad interna solicitou o item (`beneficiaryTeam`) sem alterar o bucket contábil (`TI` / `CAPEX` ou `OPEX`).
- `A-03` deixa de depender da escolha probabilística do LLM.

### Negativas / Trade-offs aceitos
- Uma lista estática de departamentos externos/subtimes pode exigir manutenção ocasional quando novos nomes de áreas surgirem na empresa (ou gerar falso positivo se uma frase mencionar o setor apenas como contexto, ex.: *"integrar com API do Financeiro"* — mitigado por rodar apenas em `TRANSACTION` e respeitar `QUERY` para perguntas).
- O escopo orçamentário continua restrito a um único departamento (`TI`).

### Mitigações
- Exigir cobertura unitária em `DepartmentScopeGuardTest` para subtimes de TI, departamentos externos explícitos e combinações com itens válidos (`mouse sem fio`) e ausentes (`cadeira ergonomica`).
- Sanitizar e truncar `beneficiaryTeam` em `100` chars antes da persistência.

---

## 6. Gatilhos para Revisão (Revisit Triggers)

Reavaliar esta decisão quando:
1. O produto passar a suportar **orçamento multi-departamento** (centros de custo próprios para `Financeiro`, `RH`, `Marketing`, etc.), exigindo tabela `departments`/`cost_centers` e claims no IdP.
2. Surgirem falsos positivos recorrentes na lista léxica (ex.: nomes de projetos/sistemas homônimos a departamentos corporativos), justificando vínculo estruturado de squads no IdP ou cadastro mestre no banco.
