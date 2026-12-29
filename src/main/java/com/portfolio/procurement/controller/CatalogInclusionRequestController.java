package com.portfolio.procurement.controller;

import com.portfolio.procurement.dto.CatalogInclusionRequestResponse;
import com.portfolio.procurement.dto.CreateCatalogInclusionRequest;
import com.portfolio.procurement.dto.TriageCatalogInclusionRequest;
import com.portfolio.procurement.model.CatalogInclusionStatus;
import com.portfolio.procurement.security.JwtClaimExtractor;
import com.portfolio.procurement.service.CatalogInclusionRequestService;
import com.portfolio.procurement.service.PaginationSupport;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/catalog/inclusion-requests")
@Tag(
        name = "Inclusao no Catalogo",
        description =
                "Solicitacao estruturada, deduplicacao e triagem RBAC de itens fora do catalogo (RN-26).")
public class CatalogInclusionRequestController {

    private final CatalogInclusionRequestService inclusionRequestService;
    private final JwtClaimExtractor jwtClaimExtractor;

    public CatalogInclusionRequestController(
            CatalogInclusionRequestService inclusionRequestService,
            JwtClaimExtractor jwtClaimExtractor) {
        this.inclusionRequestService = inclusionRequestService;
        this.jwtClaimExtractor = jwtClaimExtractor;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(
            summary = "Abrir solicitacao de inclusao no catalogo",
            description =
                    "Deduplica solicitacoes PENDING_TRIAGE por nome normalizado (409 CATALOG_INCLUSION_ALREADY_PENDING, RN-26).")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "Solicitacao registrada"),
        @ApiResponse(responseCode = "400", description = "Payload invalido"),
        @ApiResponse(responseCode = "401", description = "JWT ausente ou invalido"),
        @ApiResponse(
                responseCode = "404",
                description = "Conversa informada nao pertence ao solicitante"),
        @ApiResponse(
                responseCode = "409",
                description = "Ja existe solicitacao pendente para este item"),
        @ApiResponse(responseCode = "422", description = "Item ja existe no catalogo homologado")
    })
    public CatalogInclusionRequestResponse create(
            @Valid @RequestBody CreateCatalogInclusionRequest request,
            JwtAuthenticationToken authentication) {
        String requester = jwtClaimExtractor.extractSubject(authentication.getToken());
        String department = jwtClaimExtractor.extractDepartment(authentication.getToken());
        return inclusionRequestService.createRequest(request, requester, department);
    }

    @GetMapping
    @Operation(
            summary = "Listar solicitacoes de inclusao no catalogo",
            description =
                    "Usuarios comuns veem proprias solicitacoes; IT_DIRECTOR/ADMIN veem fila global.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Lista paginada de solicitacoes"),
        @ApiResponse(responseCode = "401", description = "JWT ausente ou invalido")
    })
    public List<CatalogInclusionRequestResponse> list(
            @RequestParam(required = false) CatalogInclusionStatus status,
            @RequestParam(defaultValue = "" + PaginationSupport.DEFAULT_LIST_LIMIT) int limit,
            @RequestParam(defaultValue = "0") int page,
            JwtAuthenticationToken authentication) {
        String requester = jwtClaimExtractor.extractSubject(authentication.getToken());
        boolean isAdmin =
                authentication.getAuthorities().stream()
                        .anyMatch(
                                a ->
                                        "ROLE_IT_DIRECTOR".equals(a.getAuthority())
                                                || "ROLE_ADMIN".equals(a.getAuthority()));
        return inclusionRequestService.listRequests(status, requester, isAdmin, limit, page);
    }

    @PostMapping("/{id}/triage")
    @Operation(
            summary = "Executar triagem de solicitacao de inclusao",
            description =
                    "Restrito a ROLE_IT_DIRECTOR ou ROLE_ADMIN com lock pessimista FOR UPDATE e sanctioned=true explicito ao aprovar (RN-26).")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Solicitacao aprovada ou rejeitada"),
        @ApiResponse(responseCode = "401", description = "JWT ausente ou invalido"),
        @ApiResponse(responseCode = "403", description = "Papel insuficiente"),
        @ApiResponse(responseCode = "404", description = "Solicitacao nao encontrada"),
        @ApiResponse(responseCode = "409", description = "Solicitacao ja triada ou item duplicado"),
        @ApiResponse(
                responseCode = "422",
                description = "Decisao ou dados de homologacao invalidos")
    })
    public CatalogInclusionRequestResponse triage(
            @PathVariable Long id,
            @Valid @RequestBody TriageCatalogInclusionRequest request,
            JwtAuthenticationToken authentication) {
        String actor = jwtClaimExtractor.extractSubject(authentication.getToken());
        return inclusionRequestService.triageRequest(id, request, actor);
    }
}
