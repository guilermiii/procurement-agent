package com.portfolio.procurement.controller;

import com.portfolio.procurement.agent.ProcurementAgent;
import com.portfolio.procurement.dto.AgentOrderConfirmRequest;
import com.portfolio.procurement.dto.AgentOrderRequest;
import com.portfolio.procurement.dto.AgentOrderResponse;
import com.portfolio.procurement.security.JwtClaimExtractor;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/agent/orders")
@Validated
public class AgentController {

    private final ProcurementAgent procurementAgent;
    private final JwtClaimExtractor jwtClaimExtractor;

    public AgentController(ProcurementAgent procurementAgent, JwtClaimExtractor jwtClaimExtractor) {
        this.procurementAgent = procurementAgent;
        this.jwtClaimExtractor = jwtClaimExtractor;
    }

    @PostMapping
    public AgentOrderResponse handleOrder(
            @RequestHeader("Idempotency-Key") @NotBlank String idempotencyKey,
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

    @PostMapping("/confirm")
    public AgentOrderResponse confirmOrder(
            @RequestHeader("Idempotency-Key") @NotBlank String idempotencyKey,
            @Valid @RequestBody AgentOrderConfirmRequest request,
            JwtAuthenticationToken authentication) {
        String requester = jwtClaimExtractor.extractSubject(authentication.getToken());
        String department = jwtClaimExtractor.extractDepartment(authentication.getToken());
        return procurementAgent.confirmOrder(idempotencyKey, requester, department, request);
    }
}
