package com.portfolio.procurement.controller;

import com.portfolio.procurement.dto.ApprovalDecisionRequest;
import com.portfolio.procurement.dto.OrderResponse;
import com.portfolio.procurement.model.ApproverRole;
import com.portfolio.procurement.model.PurchaseOrder;
import com.portfolio.procurement.security.JwtClaimExtractor;
import com.portfolio.procurement.service.OrderService;
import jakarta.validation.Valid;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/approvals")
public class ApprovalController {

    private final OrderService orderService;
    private final JwtClaimExtractor jwtClaimExtractor;

    public ApprovalController(OrderService orderService, JwtClaimExtractor jwtClaimExtractor) {
        this.orderService = orderService;
        this.jwtClaimExtractor = jwtClaimExtractor;
    }

    @PostMapping("/{orderId}/decision")
    public OrderResponse decide(
            @PathVariable Long orderId,
            @Valid @RequestBody ApprovalDecisionRequest request,
            JwtAuthenticationToken authentication) {
        String approver = jwtClaimExtractor.extractSubject(authentication.getToken());
        ApproverRole approverRole = jwtClaimExtractor.extractApproverRole(authentication);
        ApprovalDecisionRequest boundRequest = new ApprovalDecisionRequest(
                approver,
                approverRole,
                request.approved(),
                request.reason());
        PurchaseOrder updated = orderService.decideApproval(orderId, boundRequest);
        return OrderResponse.from(updated);
    }
}
