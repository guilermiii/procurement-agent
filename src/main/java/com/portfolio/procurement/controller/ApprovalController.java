package com.portfolio.procurement.controller;

import com.portfolio.procurement.dto.ApprovalDecisionRequest;
import com.portfolio.procurement.dto.OrderResponse;
import com.portfolio.procurement.model.ApproverRole;
import com.portfolio.procurement.model.PurchaseOrder;
import com.portfolio.procurement.security.JwtClaimExtractor;
import com.portfolio.procurement.service.OrderService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/approvals")
@Tag(
        name = "Aprovacoes Humanas (HITL)",
        description =
                "Decisao de pedidos pendentes com SoD, hierarquia de cargo e guarda TTL (RN-13, RN-14, RN-17).")
public class ApprovalController {

    private final OrderService orderService;
    private final JwtClaimExtractor jwtClaimExtractor;

    public ApprovalController(OrderService orderService, JwtClaimExtractor jwtClaimExtractor) {
        this.orderService = orderService;
        this.jwtClaimExtractor = jwtClaimExtractor;
    }

    @PostMapping("/{orderId}/decision")
    @Operation(
            summary = "Aprovar ou rejeitar pedido pendente",
            description =
                    "Exige ROLE_IT_COORDINATOR, ROLE_IT_MANAGER ou ROLE_IT_DIRECTOR no JWT; aplica SoD (422), hierarquia de cargo (422) e guarda de TTL (409).")
    @ApiResponses({
        @ApiResponse(
                responseCode = "200",
                description = "Decisao aplicada ou replay na mesma direcao"),
        @ApiResponse(responseCode = "401", description = "JWT ausente ou invalido"),
        @ApiResponse(responseCode = "403", description = "Papel insuficiente para aprovar"),
        @ApiResponse(responseCode = "404", description = "Pedido nao encontrado"),
        @ApiResponse(
                responseCode = "409",
                description = "Pedido fora de PENDING_APPROVAL ou reserva expirada por TTL"),
        @ApiResponse(
                responseCode = "422",
                description = "Violacao de SoD ou hierarquia de cargo insuficiente")
    })
    public OrderResponse decide(
            @PathVariable Long orderId,
            @Valid @RequestBody ApprovalDecisionRequest request,
            JwtAuthenticationToken authentication) {
        String approver = jwtClaimExtractor.extractSubject(authentication.getToken());
        ApproverRole approverRole = jwtClaimExtractor.extractApproverRole(authentication);
        ApprovalDecisionRequest boundRequest =
                new ApprovalDecisionRequest(
                        approver, approverRole, request.approved(), request.reason());
        PurchaseOrder updated = orderService.decideApproval(orderId, boundRequest);
        return OrderResponse.from(updated);
    }
}
