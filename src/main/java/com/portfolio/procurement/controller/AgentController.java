package com.portfolio.procurement.controller;

import com.portfolio.procurement.agent.AgentStepStreamService;
import com.portfolio.procurement.agent.ProcurementAgent;
import com.portfolio.procurement.dto.AgentOrderConfirmRequest;
import com.portfolio.procurement.dto.AgentOrderRequest;
import com.portfolio.procurement.dto.AgentOrderResponse;
import com.portfolio.procurement.security.JwtClaimExtractor;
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
    public AgentOrderResponse handleOrder(
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 100) String idempotencyKey,
            @Valid @RequestBody AgentOrderRequest request,
            JwtAuthenticationToken authentication) {
        String requester = jwtClaimExtractor.extractSubject(authentication.getToken());
        String department = jwtClaimExtractor.extractDepartment(authentication.getToken());
        return procurementAgent.handleRequest(
                idempotencyKey,
                requester,
                department,
                request.message(),
                request.conversationId(),
                request.requireConfirmationPreview());
    }

    @PostMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamOrder(
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 100) String idempotencyKey,
            @Valid @RequestBody AgentOrderRequest request,
            JwtAuthenticationToken authentication,
            HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-cache");
        response.setHeader("X-Accel-Buffering", "no");
        String requester = jwtClaimExtractor.extractSubject(authentication.getToken());
        String department = jwtClaimExtractor.extractDepartment(authentication.getToken());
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
                request.requireConfirmationPreview());
    }

    @PostMapping("/confirm")
    public AgentOrderResponse confirmOrder(
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 100) String idempotencyKey,
            @Valid @RequestBody AgentOrderConfirmRequest request,
            JwtAuthenticationToken authentication) {
        String requester = jwtClaimExtractor.extractSubject(authentication.getToken());
        String department = jwtClaimExtractor.extractDepartment(authentication.getToken());
        return procurementAgent.confirmOrder(idempotencyKey, requester, department, request);
    }
}
