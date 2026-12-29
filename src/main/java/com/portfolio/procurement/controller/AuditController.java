package com.portfolio.procurement.controller;

import com.portfolio.procurement.dto.AuditLogResponse;
import com.portfolio.procurement.security.JwtClaimExtractor;
import com.portfolio.procurement.service.AuditService;
import com.portfolio.procurement.service.OrderService;
import com.portfolio.procurement.service.PaginationSupport;
import java.util.List;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/audit")
public class AuditController {

    private final AuditService auditService;
    private final OrderService orderService;
    private final JwtClaimExtractor jwtClaimExtractor;

    public AuditController(
            AuditService auditService,
            OrderService orderService,
            JwtClaimExtractor jwtClaimExtractor) {
        this.auditService = auditService;
        this.orderService = orderService;
        this.jwtClaimExtractor = jwtClaimExtractor;
    }

    @GetMapping
    public List<AuditLogResponse> listAll(
            @RequestParam(defaultValue = "" + PaginationSupport.DEFAULT_LIST_LIMIT) int limit,
            @RequestParam(defaultValue = "0") int page,
            JwtAuthenticationToken authentication) {
        if (jwtClaimExtractor.hasPrivilegedReadAccess(authentication)) {
            return auditService.findAll(limit, page).stream().map(AuditLogResponse::from).toList();
        }
        String requester = jwtClaimExtractor.extractSubject(authentication.getToken());
        return auditService.findByRequester(requester, limit, page).stream()
                .map(AuditLogResponse::from)
                .toList();
    }

    @GetMapping("/orders/{orderId}")
    public List<AuditLogResponse> listByOrder(
            @PathVariable Long orderId, JwtAuthenticationToken authentication) {
        if (!jwtClaimExtractor.hasPrivilegedReadAccess(authentication)) {
            String requester = jwtClaimExtractor.extractSubject(authentication.getToken());
            orderService.findByIdForRequester(orderId, requester);
        }
        return auditService.findByOrderId(orderId).stream().map(AuditLogResponse::from).toList();
    }
}
