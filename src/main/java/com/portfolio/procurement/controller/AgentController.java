package com.portfolio.procurement.controller;

import com.portfolio.procurement.agent.AgentStepStreamService;
import com.portfolio.procurement.agent.ProcurementAgent;
import com.portfolio.procurement.dto.AgentOrderConfirmRequest;
import com.portfolio.procurement.dto.AgentOrderRequest;
import com.portfolio.procurement.dto.AgentOrderResponse;
import com.portfolio.procurement.security.JwtClaimExtractor;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/agent/orders")
@Validated
@Tag(
        name = "Agente Conversacional",
        description =
                "Intake em linguagem natural, streaming SSE e confirmacao de preview (RN-19..RN-25).")
public class AgentController {

    private final ProcurementAgent procurementAgent;
    private final JwtClaimExtractor jwtClaimExtractor;
    private final AgentStepStreamService stepStreamService;

    public AgentController(ProcurementAgent procurementAgent, JwtClaimExtractor jwtClaimExtractor) {
        this(procurementAgent, jwtClaimExtractor, null);
    }

    @Autowired
    public AgentController(
            ProcurementAgent procurementAgent,
            JwtClaimExtractor jwtClaimExtractor,
            AgentStepStreamService stepStreamService) {
        this.procurementAgent = procurementAgent;
        this.jwtClaimExtractor = jwtClaimExtractor;
        this.stepStreamService = stepStreamService;
    }

    @PostMapping
    @Operation(
            summary = "Executar turno conversacional sincrono do agente",
            description =
                    "Interpreta mensagem em QUERY read-only ou TRANSACTION com idempotencia SHA-256, Anti-IDOR e regras deterministicas (RN-00, RN-15, RN-19..RN-25).")
    @ApiResponses({
        @ApiResponse(
                responseCode = "200",
                description = "Resposta estruturada ou replay idempotente"),
        @ApiResponse(
                responseCode = "400",
                description = "Header Idempotency-Key ou payload invalido"),
        @ApiResponse(responseCode = "401", description = "JWT ausente ou invalido"),
        @ApiResponse(
                responseCode = "404",
                description = "Conversa nao encontrada ou pertencente a outro usuario"),
        @ApiResponse(
                responseCode = "409",
                description = "Conflito de idempotencia, turno simultaneo ou conversa expirada"),
        @ApiResponse(responseCode = "429", description = "Rate limit por usuario excedido"),
        @ApiResponse(responseCode = "502", description = "Provedor de LLM indisponivel"),
        @ApiResponse(responseCode = "504", description = "Timeout do provedor de LLM")
    })
    public AgentOrderResponse handleOrder(
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 100) String idempotencyKey,
            @Valid @RequestBody AgentOrderRequest request,
            JwtAuthenticationToken authentication) {
        String requester = jwtClaimExtractor.extractSubject(authentication.getToken());
        String department = jwtClaimExtractor.extractDepartment(authentication.getToken());
        boolean privilegedRead = jwtClaimExtractor.hasPrivilegedReadAccess(authentication);
        return procurementAgent.handleRequest(
                idempotencyKey,
                requester,
                department,
                request.message(),
                request.conversationId(),
                request.requireConfirmationPreview(),
                privilegedRead);
    }

    @PostMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(
            summary = "Executar turno conversacional com streaming SSE autenticado",
            description =
                    "Emite eventos step, result ou error (com ruleTriggered quando aplicavel) protegido por Semaphore (RN-25).")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Stream Server-Sent Events iniciado"),
        @ApiResponse(
                responseCode = "400",
                description = "Header Idempotency-Key ou payload invalido"),
        @ApiResponse(responseCode = "401", description = "JWT ausente ou invalido"),
        @ApiResponse(responseCode = "429", description = "Rate limit por usuario excedido"),
        @ApiResponse(
                responseCode = "503",
                description = "Capacidade maxima de streams atingida (STREAM_CAPACITY_EXCEEDED)"),
        @ApiResponse(
                responseCode = "504",
                description = "Timeout do stream (error=GATEWAY_TIMEOUT)")
    })
    public SseEmitter streamOrder(
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 100) String idempotencyKey,
            @Valid @RequestBody AgentOrderRequest request,
            JwtAuthenticationToken authentication,
            HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-cache");
        response.setHeader("X-Accel-Buffering", "no");
        String requester = jwtClaimExtractor.extractSubject(authentication.getToken());
        String department = jwtClaimExtractor.extractDepartment(authentication.getToken());
        boolean privilegedRead = jwtClaimExtractor.hasPrivilegedReadAccess(authentication);
        AgentStepStreamService service =
                stepStreamService != null
                        ? stepStreamService
                        : new AgentStepStreamService(
                                procurementAgent, java.time.Duration.ofSeconds(60));
        return service.streamOrder(
                idempotencyKey,
                requester,
                department,
                request.message(),
                request.conversationId(),
                request.requireConfirmationPreview(),
                privilegedRead);
    }

    @PostMapping("/confirm")
    @Operation(
            summary = "Confirmar pedido a partir de preview deterministico",
            description =
                    "Revalida DepartmentScopeGuard, expiracao da conversa e binding completo contra o preview (6 codigos PREVIEW_*_CHANGED, RN-24).")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Pedido criado ou replay idempotente"),
        @ApiResponse(
                responseCode = "400",
                description = "Header Idempotency-Key ou payload invalido"),
        @ApiResponse(responseCode = "401", description = "JWT ausente ou invalido"),
        @ApiResponse(
                responseCode = "404",
                description = "Conversa nao encontrada ou pertencente a outro usuario"),
        @ApiResponse(
                responseCode = "409",
                description = "Preview divergente/expirado ou conflito de idempotencia/turno"),
        @ApiResponse(
                responseCode = "422",
                description = "Regra deterministica violada na confirmacao"),
        @ApiResponse(responseCode = "429", description = "Rate limit por usuario excedido")
    })
    public AgentOrderResponse confirmOrder(
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 100) String idempotencyKey,
            @Valid @RequestBody AgentOrderConfirmRequest request,
            JwtAuthenticationToken authentication) {
        String requester = jwtClaimExtractor.extractSubject(authentication.getToken());
        String department = jwtClaimExtractor.extractDepartment(authentication.getToken());
        boolean privilegedRead = jwtClaimExtractor.hasPrivilegedReadAccess(authentication);
        return procurementAgent.confirmOrder(
                idempotencyKey, requester, department, request, privilegedRead);
    }
}
