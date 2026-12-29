package com.portfolio.procurement.controller;

import com.portfolio.procurement.dto.CreateOrderRequest;
import com.portfolio.procurement.dto.OrderResponse;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.security.JwtClaimExtractor;
import com.portfolio.procurement.service.OrderService;
import com.portfolio.procurement.service.PaginationSupport;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/orders")
@Validated
public class OrderController {

    private final OrderService orderService;
    private final JwtClaimExtractor jwtClaimExtractor;

    public OrderController(OrderService orderService, JwtClaimExtractor jwtClaimExtractor) {
        this.orderService = orderService;
        this.jwtClaimExtractor = jwtClaimExtractor;
    }

    @PostMapping
    public ResponseEntity<OrderResponse> createOrder(
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 100) String idempotencyKey,
            @Valid @RequestBody CreateOrderRequest request,
            JwtAuthenticationToken authentication) {
        String requester = jwtClaimExtractor.extractSubject(authentication.getToken());
        String department = jwtClaimExtractor.extractDepartment(authentication.getToken());
        CreateOrderRequest boundRequest =
                new CreateOrderRequest(
                        requester,
                        department,
                        request.itemName(),
                        request.quantity(),
                        request.supplierId(),
                        request.maxDeliveryDays(),
                        request.agentJustification(),
                        request.promptTokens(),
                        request.completionTokens(),
                        request.estimatedCostUsd(),
                        request.beneficiaryTeam());
        try {
            OrderService.CreateOrderResult result =
                    orderService.createOrder(idempotencyKey, boundRequest);
            HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
            return ResponseEntity.status(status).body(OrderResponse.from(result.order()));
        } catch (DataIntegrityViolationException ex) {
            OrderService.CreateOrderResult replay =
                    orderService.createOrder(idempotencyKey, boundRequest);
            return ResponseEntity.status(HttpStatus.OK).body(OrderResponse.from(replay.order()));
        }
    }

    @GetMapping("/{id}")
    public OrderResponse getById(@PathVariable Long id, JwtAuthenticationToken authentication) {
        if (jwtClaimExtractor.hasPrivilegedReadAccess(authentication)) {
            return OrderResponse.from(orderService.findById(id));
        }
        String requester = jwtClaimExtractor.extractSubject(authentication.getToken());
        return OrderResponse.from(orderService.findByIdForRequester(id, requester));
    }

    @GetMapping
    public List<OrderResponse> listAll(
            @RequestParam(required = false) OrderStatus status,
            @RequestParam(defaultValue = "" + PaginationSupport.DEFAULT_LIST_LIMIT) int limit,
            @RequestParam(defaultValue = "0") int page,
            JwtAuthenticationToken authentication) {
        if (jwtClaimExtractor.hasPrivilegedReadAccess(authentication)) {
            return orderService.findAll(status, limit, page).stream()
                    .map(OrderResponse::from)
                    .toList();
        }
        String requester = jwtClaimExtractor.extractSubject(authentication.getToken());
        return orderService.findAllByRequester(requester, status, limit, page).stream()
                .map(OrderResponse::from)
                .toList();
    }
}
