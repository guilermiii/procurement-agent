package com.portfolio.procurement.controller;

import com.portfolio.procurement.agent.ProcurementAgent;
import com.portfolio.procurement.dto.AgentOrderRequest;
import com.portfolio.procurement.dto.AgentOrderResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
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

    public AgentController(ProcurementAgent procurementAgent) {
        this.procurementAgent = procurementAgent;
    }

    @PostMapping
    public AgentOrderResponse handleOrder(
            @RequestHeader("Idempotency-Key") @NotBlank String idempotencyKey,
            @Valid @RequestBody AgentOrderRequest request) {
        return procurementAgent.handleRequest(idempotencyKey, request.requester(), request.message());
    }
}
