package com.portfolio.procurement.controller;

import com.portfolio.procurement.dto.CreateOrderRequest;
import com.portfolio.procurement.dto.OrderResponse;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.security.JwtClaimExtractor;
import com.portfolio.procurement.service.OrderService;
import com.portfolio.procurement.service.PaginationSupport;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(
        name = "Pedidos de Compra",
        description =
                "Criacao deterministica direta e consulta com escopo por jwt.sub (RN-00..RN-12, RN-15).")
public class OrderController {

    private final OrderService orderService;
    private final JwtClaimExtractor jwtClaimExtractor;

    public OrderController(OrderService orderService, JwtClaimExtractor jwtClaimExtractor) {
        this.orderService = orderService;
        this.jwtClaimExtractor = jwtClaimExtractor;
    }

    @PostMapping
    @Operation(
            summary = "Criar pedido de compra deterministico",
            description =
                    "Pipeline bifasico com locks ordenados, DoA, anti-split 24h e idempotencia SHA-256 (201 criado, 200 replay, 409 hash divergente).")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Replay idempotente de pedido existente"),
        @ApiResponse(
                responseCode = "201",
                description =
                        "Pedido avaliado e persistido (APPROVED, PENDING_APPROVAL ou REJECTED)"),
        @ApiResponse(
                responseCode = "400",
                description = "Header Idempotency-Key ou payload invalido"),
        @ApiResponse(responseCode = "401", description = "JWT ausente ou invalido"),
        @ApiResponse(
                responseCode = "404",
                description = "Item de catalogo ou fornecedor inexistente"),
        @ApiResponse(
                responseCode = "409",
                description = "Idempotency-Key reutilizada com payload divergente")
    })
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
        boolean privilegedRead = jwtClaimExtractor.hasPrivilegedReadAccess(authentication);
        try {
            OrderService.CreateOrderResult result =
                    orderService.createOrder(idempotencyKey, boundRequest);
            HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
            OrderResponse body = OrderResponse.from(result.order());
            return ResponseEntity.status(status)
                    .body(privilegedRead ? body : body.redactForOperational());
        } catch (DataIntegrityViolationException ex) {
            OrderService.CreateOrderResult replay =
                    orderService.createOrder(idempotencyKey, boundRequest);
            OrderResponse body = OrderResponse.from(replay.order());
            return ResponseEntity.status(HttpStatus.OK)
                    .body(privilegedRead ? body : body.redactForOperational());
        }
    }

    @GetMapping("/{id}")
    @Operation(
            summary = "Consultar pedido por ID",
            description =
                    "Usuarios comuns so acessam proprios pedidos (404 Anti-IDOR); papeis privilegiados tem visao global.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Pedido encontrado"),
        @ApiResponse(responseCode = "401", description = "JWT ausente ou invalido"),
        @ApiResponse(responseCode = "404", description = "Pedido nao encontrado")
    })
    public OrderResponse getById(@PathVariable Long id, JwtAuthenticationToken authentication) {
        if (jwtClaimExtractor.hasPrivilegedReadAccess(authentication)) {
            return OrderResponse.from(orderService.findById(id));
        }
        String requester = jwtClaimExtractor.extractSubject(authentication.getToken());
        return OrderResponse.from(orderService.findByIdForRequester(id, requester))
                .redactForOperational();
    }

    @GetMapping
    @Operation(
            summary = "Listar pedidos",
            description =
                    "Suporta filtro por status e paginacao; usuarios comuns veem apenas proprios pedidos (jwt.sub).")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Lista paginada de pedidos"),
        @ApiResponse(responseCode = "401", description = "JWT ausente ou invalido")
    })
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
                .map(OrderResponse::redactForOperational)
                .toList();
    }
}
