package com.portfolio.procurement.controller;

import com.portfolio.procurement.dto.ApprovalDecisionRequest;
import com.portfolio.procurement.dto.OrderResponse;
import com.portfolio.procurement.model.PurchaseOrder;
import com.portfolio.procurement.service.OrderService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/approvals")
public class ApprovalController {

    private final OrderService orderService;

    public ApprovalController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping("/{orderId}/decision")
    public OrderResponse decide(
            @PathVariable Long orderId,
            @Valid @RequestBody ApprovalDecisionRequest request) {
        PurchaseOrder updated = orderService.decideApproval(orderId, request);
        return OrderResponse.from(updated);
    }
}
