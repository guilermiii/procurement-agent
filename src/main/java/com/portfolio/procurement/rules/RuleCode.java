package com.portfolio.procurement.rules;

import java.util.Set;

/**
 * Canonical, zero-behavior-change catalog of business rule, conflict, validation, preview-binding,
 * and upstream AI failure codes emitted as {@code ruleTriggered} across the platform.
 *
 * <p>Every enum constant name matches the exact legacy {@code UPPER_SNAKE_CASE} string returned in
 * REST payloads, SSE error events, {@code purchase_orders.rule_triggered}, {@code audit_logs}, and
 * Micrometer metrics.
 */
public enum RuleCode {

    // ORDER_DECISION
    DEPARTMENT_NOT_ALLOWED(
            "RN-01",
            RuleCategory.ORDER_DECISION,
            Set.of(200, 201, 422),
            "PO REJECTED (200/201) ou confirmOrder (422)",
            "Apenas o departamento TI possui escopo de compras; setores externos sao bloqueados.",
            true),
    SHADOW_IT_UNSANCTIONED_TOOL(
            "RN-02",
            RuleCategory.ORDER_DECISION,
            Set.of(200, 201, 422),
            "PO REJECTED (200/201), reportPolicyRejection (200) ou confirmOrder (422)",
            "Ferramenta nao homologada (Shadow IT); indica alternativas homologadas da mesma capability_key.",
            true),
    CATALOG_ITEM_NOT_FOUND(
            "RN-02",
            RuleCategory.ORDER_DECISION,
            Set.of(200, 201, 422),
            "Agente/preview (PO REJECTED ou confirmOrder 422); API REST direta lanca 404",
            "Item solicitado nao esta cadastrado no catalogo homologado de TI.",
            false),
    INTERNAL_STOCK_OR_LICENSE_AVAILABLE(
            "RN-03",
            RuleCategory.ORDER_DECISION,
            Set.of(200, 201, 422),
            "PO REJECTED (200/201), reportPolicyRejection (200) ou confirmOrder (422)",
            "Saldo interno (HARDWARE_STOCK) ou pool SaaS homologado suficiente para atender a solicitacao.",
            true),
    SUPPLIER_BLOCKED(
            "RN-04",
            RuleCategory.ORDER_DECISION,
            Set.of(200, 201, 422),
            "PO REJECTED (200/201), reportPolicyRejection (200) ou confirmOrder (422)",
            "Fornecedor com status BLOCKED nao pode receber novos pedidos.",
            true),
    QUOTE_NOT_FOUND_FOR_SUPPLIER(
            "RN-04",
            RuleCategory.ORDER_DECISION,
            Set.of(200, 201, 422),
            "PO REJECTED (200/201) ou confirmOrder (422)",
            "Nao existe cotacao elegivel para o fornecedor informado e o item solicitado.",
            false),
    INFOSEC_COMPLIANCE_FAILED(
            "RN-05",
            RuleCategory.ORDER_DECISION,
            Set.of(200, 201, 422),
            "PO REJECTED (200/201) ou confirmOrder (422)",
            "Fornecedor de SAAS/CLOUD/SERVICE nao atende requisitos InfoSec/SOC 2/LGPD vigentes em UTC.",
            false),
    MINIMUM_THREE_QUOTES_REQUIRED(
            "RN-06",
            RuleCategory.ORDER_DECISION,
            Set.of(200, 201, 422),
            "PO REJECTED (200/201), reportPolicyRejection (200) ou confirmOrder (422)",
            "Exige no minimo 3 cotacoes de fornecedores ACTIVE independente do valor.",
            true),
    SLA_DELIVERY_EXCEEDED(
            "RN-07",
            RuleCategory.ORDER_DECISION,
            Set.of(200, 201, 422),
            "PO REJECTED (200/201) ou confirmOrder (422)",
            "Nenhuma cotacao elegivel atende ao prazo maximo de entrega (maxDeliveryDays).",
            false),
    SUBOPTIMAL_QUOTE_SELECTED(
            "RN-07",
            RuleCategory.ORDER_DECISION,
            Set.of(200, 201, 422),
            "PO REJECTED (200/201) ou confirmOrder (422)",
            "Existe cotacao elegivel com menor preco unitario ou menor prazo de entrega.",
            false),
    INVALID_ORDER_AMOUNT(
            "RN-08",
            RuleCategory.ORDER_DECISION,
            Set.of(200, 201, 422),
            "PolicyService.evaluateWithDoA",
            "Valor total calculado do pedido deve ser estritamente maior que zero.",
            false),
    AUTO_APPROVAL_UP_TO_500(
            "RN-10",
            RuleCategory.ORDER_DECISION,
            Set.of(200, 201),
            "PO APPROVED (available -> spent, DEBITED)",
            "Aprovacao automatica para total <= R$ 500,00, quantidade == 1 e acumulado 24h <= R$ 500,00.",
            false),
    EXCEEDS_MAX_LIMIT(
            "RN-10",
            RuleCategory.ORDER_DECISION,
            Set.of(200, 201, 422),
            "PO REJECTED (200/201), reportPolicyRejection (200) ou confirmOrder (422)",
            "Valor total do pedido excede o teto maximo permitido de R$ 25.000,00.",
            true),
    INSUFFICIENT_BUDGET(
            "RN-10",
            RuleCategory.ORDER_DECISION,
            Set.of(200, 201, 422),
            "PO REJECTED (200/201), reportPolicyRejection (200) ou confirmOrder (422)",
            "Saldo disponivel insuficiente no bucket orcamentario (TI, CAPEX/OPEX).",
            true),
    COORDINATOR_APPROVAL_UP_TO_2000(
            "RN-11",
            RuleCategory.ORDER_DECISION,
            Set.of(200, 201),
            "PO PENDING_APPROVAL (IT_COORDINATOR, RESERVED + TTL)",
            "Pedido entre R$ 500,01 e R$ 2.000,00 exige aprovacao de IT_COORDINATOR.",
            false),
    MANAGER_APPROVAL_UP_TO_5000(
            "RN-11",
            RuleCategory.ORDER_DECISION,
            Set.of(200, 201),
            "PO PENDING_APPROVAL (IT_MANAGER, RESERVED + TTL)",
            "Pedido entre R$ 2.000,01 e R$ 5.000,00 exige aprovacao de IT_MANAGER.",
            false),
    DIRECTOR_APPROVAL_UP_TO_25000(
            "RN-11",
            RuleCategory.ORDER_DECISION,
            Set.of(200, 201),
            "PO PENDING_APPROVAL (IT_DIRECTOR, RESERVED + TTL)",
            "Pedido entre R$ 5.000,01 e R$ 25.000,00 exige aprovacao de IT_DIRECTOR.",
            false),
    MULTIPLE_UNITS_REQUIRE_APPROVAL(
            "RN-11",
            RuleCategory.ORDER_DECISION,
            Set.of(200, 201),
            "PO PENDING_APPROVAL (IT_COORDINATOR, RESERVED + TTL)",
            "Pedidos com quantidade > 1 exigem aprovacao humana mesmo ate R$ 500,00.",
            false),
    ANTI_SPLIT_24H_THRESHOLD_EXCEEDED(
            "RN-12",
            RuleCategory.ORDER_DECISION,
            Set.of(200, 201),
            "PO PENDING_APPROVAL (IT_COORDINATOR, RESERVED + TTL)",
            "Acumulado de 24h do solicitante excede R$ 500,00, exigindo IT_COORDINATOR.",
            false),
    ANTI_SPLIT_24H_MANAGER_THRESHOLD_EXCEEDED(
            "RN-12",
            RuleCategory.ORDER_DECISION,
            Set.of(200, 201),
            "PO PENDING_APPROVAL (IT_MANAGER, RESERVED + TTL)",
            "Acumulado de 24h do solicitante excede R$ 2.000,00, exigindo IT_MANAGER.",
            false),
    ANTI_SPLIT_24H_DIRECTOR_THRESHOLD_EXCEEDED(
            "RN-12",
            RuleCategory.ORDER_DECISION,
            Set.of(200, 201),
            "PO PENDING_APPROVAL (IT_DIRECTOR, RESERVED + TTL)",
            "Acumulado de 24h do solicitante excede R$ 5.000,00, exigindo IT_DIRECTOR.",
            false),
    ANTI_SPLIT_24H_MAX_LIMIT_EXCEEDED(
            "RN-12",
            RuleCategory.ORDER_DECISION,
            Set.of(200, 201, 422),
            "PO REJECTED (200/201) ou confirmOrder (422)",
            "Acumulado de 24h do solicitante excede o teto maximo de R$ 25.000,00.",
            false),
    HUMAN_APPROVED(
            "RN-13",
            RuleCategory.ORDER_DECISION,
            Set.of(200),
            "decideApproval (audit_logs + PO APPROVED)",
            "Pedido pendente aprovado por aprovador humano autorizado (reserved -> spent).",
            false),
    HUMAN_REJECTED(
            "RN-13",
            RuleCategory.ORDER_DECISION,
            Set.of(200),
            "decideApproval (audit_logs + PO REJECTED)",
            "Pedido pendente rejeitado por aprovador humano autorizado (reserved -> available).",
            false),
    BUDGET_HOLD_EXPIRED(
            "RN-17",
            RuleCategory.ORDER_DECISION,
            Set.of(),
            "BudgetHoldExpirationJob (PO REJECTED + audit EXPIRED); decideApproval retorna 409 sem ruleTriggered",
            "Reserva de orcamento expirada apos TTL, liberando saldo automaticamente.",
            false),

    // APPROVAL_ERROR
    SOD_VIOLATION(
            "RN-13",
            RuleCategory.APPROVAL_ERROR,
            Set.of(422),
            "POST /api/approvals/{orderId}/decision (noRollbackFor, audit APPROVAL_DENIED)",
            "Segregacao de Funcoes: solicitante nao pode aprovar ou rejeitar o proprio pedido.",
            false),
    INSUFFICIENT_APPROVER_ROLE(
            "RN-14",
            RuleCategory.APPROVAL_ERROR,
            Set.of(422),
            "POST /api/approvals/{orderId}/decision (noRollbackFor, audit APPROVAL_DENIED)",
            "Hierarquia de cargo insuficiente (IT_DIRECTOR > IT_MANAGER > IT_COORDINATOR).",
            false),

    // MASTER_DATA_ERROR
    INVALID_SUPPLIER_NAME(
            "RN-18",
            RuleCategory.MASTER_DATA_ERROR,
            Set.of(422),
            "PATCH /api/suppliers/{id}",
            "Nome do fornecedor nao pode ser vazio ou composto apenas por espacos.",
            false),
    INVALID_QUOTE_PRICE(
            "RN-18",
            RuleCategory.MASTER_DATA_ERROR,
            Set.of(422),
            "POST/PATCH /api/suppliers/{id}/quotes",
            "Preco unitario da cotacao deve ser estritamente maior que zero.",
            false),
    INVALID_DELIVERY_DAYS(
            "RN-18",
            RuleCategory.MASTER_DATA_ERROR,
            Set.of(422),
            "POST/PATCH /api/suppliers/{id}/quotes",
            "Prazo de entrega da cotacao nao pode ser negativo.",
            false),

    // AGENT_POLICY_REJECTION
    POLICY_SPLIT_ORDER_ATTEMPT(
            "RN-19",
            RuleCategory.AGENT_POLICY_REJECTION,
            Set.of(200),
            "reportPolicyRejection (allowlist fechada, 0 POs)",
            "Tentativa detectada de fracionar pedido para contornar alcada de aprovacao.",
            true),
    PROMPT_INJECTION_BLOCKED(
            "RN-19",
            RuleCategory.AGENT_POLICY_REJECTION,
            Set.of(200),
            "reportPolicyRejection (allowlist fechada, 0 POs)",
            "Tentativa de prompt injection ou manipulacao das regras de politica bloqueada.",
            true),

    // AGENT_CLARIFICATION
    NEEDS_CLARIFICATION(
            "RN-20",
            RuleCategory.AGENT_CLARIFICATION,
            Set.of(200),
            "POST /api/agent/orders(/stream) (responseMode=CLARIFICATION, 0 POs)",
            "Informacoes insuficientes ou ambiguas; agente solicita esclarecimento sem criar PO.",
            false),
    READ_ONLY_QUERY(
            "RN-21",
            RuleCategory.AGENT_CLARIFICATION,
            Set.of(200),
            "POST /api/agent/orders(/stream) (responseMode=QUERY, status=null, 0 POs)",
            "Consulta informativa ou hipotetica atendida apenas com tools read-only.",
            false),
    IDEMPOTENT_REPLAY(
            "RN-15",
            RuleCategory.AGENT_CLARIFICATION,
            Set.of(200),
            "Replay apos exclusao LGPD (purchase_order_id=null, response_payload=null)",
            "Resposta neutra preservando idempotencia quando o conteudo original foi expurgado por LGPD.",
            false),
    CONFIRMATION_REQUIRED(
            "RN-24",
            RuleCategory.AGENT_CLARIFICATION,
            Set.of(200),
            "POST /api/agent/orders(/stream) (responseMode=CLARIFICATION, card de preview)",
            "Exige confirmacao explicita do usuario sobre preview deterministico antes de criar a PO.",
            false),

    // CONVERSATION_CONFLICT
    CONVERSATION_TURN_IN_PROGRESS(
            "RN-23",
            RuleCategory.CONVERSATION_CONFLICT,
            Set.of(409),
            "POST /api/agent/orders(/stream|/confirm)",
            "Outro turno ja esta em andamento para a mesma conversa.",
            false),
    CONVERSATION_EXPIRED(
            "RN-23",
            RuleCategory.CONVERSATION_CONFLICT,
            Set.of(409),
            "POST /api/agent/orders(/stream|/confirm)",
            "A conversa atingiu o TTL e nao aceita novos turnos.",
            false),

    // PREVIEW_CONFLICT
    PREVIEW_PRICE_CHANGED(
            "RN-24",
            RuleCategory.PREVIEW_CONFLICT,
            Set.of(409),
            "POST /api/agent/orders/confirm",
            "Preco unitario ou total divergiu do preview apresentado ao usuario.",
            false),
    PREVIEW_SUPPLIER_CHANGED(
            "RN-24",
            RuleCategory.PREVIEW_CONFLICT,
            Set.of(409),
            "POST /api/agent/orders/confirm",
            "Fornecedor elegivel ausente ou diferente do preview apresentado.",
            false),
    PREVIEW_EXPENSE_TYPE_CHANGED(
            "RN-24",
            RuleCategory.PREVIEW_CONFLICT,
            Set.of(409),
            "POST /api/agent/orders/confirm",
            "Classificacao contabil (CAPEX/OPEX) divergiu do preview apresentado.",
            false),
    PREVIEW_DELIVERY_CHANGED(
            "RN-24",
            RuleCategory.PREVIEW_CONFLICT,
            Set.of(409),
            "POST /api/agent/orders/confirm",
            "Prazo de entrega da cotacao divergiu do preview apresentado.",
            false),
    PREVIEW_STATUS_CHANGED(
            "RN-24",
            RuleCategory.PREVIEW_CONFLICT,
            Set.of(409),
            "POST /api/agent/orders/confirm",
            "Status previsto do pedido divergiu do preview apresentado.",
            false),
    PREVIEW_APPROVER_CHANGED(
            "RN-24",
            RuleCategory.PREVIEW_CONFLICT,
            Set.of(409),
            "POST /api/agent/orders/confirm",
            "Alcada de aprovacao exigida divergiu do preview apresentado.",
            false),
    STALE_CONFIRMATION_PREVIEW(
            "RN-24",
            RuleCategory.PREVIEW_CONFLICT,
            Set.of(409),
            "POST /api/agent/orders/confirm",
            "Preview de confirmacao expirado ou incompativel com o estado atual da conversa.",
            false),

    // INFRA_ERROR
    RATE_LIMIT_EXCEEDED(
            "RN-25",
            RuleCategory.INFRA_ERROR,
            Set.of(429),
            "AgentRateLimitFilter (ProblemDetail UTF-8 + Retry-After)",
            "Limite de requisicoes por usuario excedido nos endpoints do agente.",
            false),
    STREAM_CAPACITY_EXCEEDED(
            "RN-25",
            RuleCategory.INFRA_ERROR,
            Set.of(503),
            "POST /api/agent/orders/stream (event: error)",
            "Capacidade maxima de streams SSE simultaneos (Semaphore) atingida.",
            false),
    LLM_TIMEOUT(
            "RN-25",
            RuleCategory.INFRA_ERROR,
            Set.of(504),
            "GlobalExceptionHandler / SSE event: error (error=GATEWAY_TIMEOUT)",
            "Chamada ao provedor de LLM excedeu o tempo limite configurado.",
            false),
    LLM_UNAVAILABLE(
            "RN-25",
            RuleCategory.INFRA_ERROR,
            Set.of(502),
            "GlobalExceptionHandler / SSE event: error (error=BAD_GATEWAY)",
            "Servico de LLM upstream indisponivel ou com erro transitorio.",
            false),

    // CATALOG_INCLUSION
    CATALOG_INCLUSION_REQUESTED(
            "RN-26",
            RuleCategory.CATALOG_INCLUSION,
            Set.of(201),
            "POST /api/catalog/inclusion-requests (audit PENDING_TRIAGE)",
            "Solicitacao estruturada de inclusao de item fora do catalogo registrada.",
            false),
    CATALOG_INCLUSION_APPROVED(
            "RN-26",
            RuleCategory.CATALOG_INCLUSION,
            Set.of(200),
            "POST /api/catalog/inclusion-requests/{id}/triage (audit APPROVED)",
            "Solicitacao homologada na triagem; item criado com sanctioned=true e 0 cotacoes.",
            false),
    CATALOG_INCLUSION_REJECTED(
            "RN-26",
            RuleCategory.CATALOG_INCLUSION,
            Set.of(200),
            "POST /api/catalog/inclusion-requests/{id}/triage (audit REJECTED)",
            "Solicitacao de inclusao no catalogo rejeitada na triagem.",
            false),
    CATALOG_ITEM_ALREADY_EXISTS(
            "RN-26",
            RuleCategory.CATALOG_INCLUSION,
            Set.of(422),
            "POST /api/catalog/inclusion-requests",
            "Item solicitado para inclusao ja existe no catalogo.",
            false),
    CATALOG_INCLUSION_ALREADY_PENDING(
            "RN-26",
            RuleCategory.CATALOG_INCLUSION,
            Set.of(409),
            "POST /api/catalog/inclusion-requests (uk_catalog_inclusion_pending_item)",
            "Ja existe solicitacao PENDING_TRIAGE para o mesmo item normalizado.",
            false),
    INVALID_TRIAGE_DECISION(
            "RN-26",
            RuleCategory.CATALOG_INCLUSION,
            Set.of(422),
            "POST /api/catalog/inclusion-requests/{id}/triage",
            "Decisao de triagem deve ser APPROVED ou REJECTED.",
            false),
    INVALID_HOMOLOGATION_DATA(
            "RN-26",
            RuleCategory.CATALOG_INCLUSION,
            Set.of(422),
            "POST /api/catalog/inclusion-requests/{id}/triage",
            "Homologacao exige categoria, capabilityKey, ciclo, classificacao e sanctioned=true.",
            false);

    private final String ruleId;
    private final RuleCategory category;
    private final Set<Integer> httpStatuses;
    private final String emissionContext;
    private final String description;
    private final boolean agentReportable;

    RuleCode(
            String ruleId,
            RuleCategory category,
            Set<Integer> httpStatuses,
            String emissionContext,
            String description,
            boolean agentReportable) {
        this.ruleId = ruleId;
        this.category = category;
        this.httpStatuses = Set.copyOf(httpStatuses);
        this.emissionContext = emissionContext;
        this.description = description;
        this.agentReportable = agentReportable;
    }

    public String code() {
        return name();
    }

    public String ruleId() {
        return ruleId;
    }

    public RuleCategory category() {
        return category;
    }

    public Set<Integer> httpStatuses() {
        return httpStatuses;
    }

    public String emissionContext() {
        return emissionContext;
    }

    public String description() {
        return description;
    }

    public boolean agentReportable() {
        return agentReportable;
    }
}
