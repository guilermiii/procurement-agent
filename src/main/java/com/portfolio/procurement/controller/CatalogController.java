package com.portfolio.procurement.controller;

import com.portfolio.procurement.dto.CatalogLookupResponse;
import com.portfolio.procurement.dto.CreateCatalogItemRequest;
import com.portfolio.procurement.rules.BusinessRule;
import com.portfolio.procurement.security.JwtClaimExtractor;
import com.portfolio.procurement.service.CatalogEmbeddingIndexService;
import com.portfolio.procurement.service.CatalogLookupService;
import com.portfolio.procurement.service.MasterDataAdminService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/catalog")
@Tag(
        name = "Catalogo de TI",
        description =
                "Consulta publica autenticada e gestao administrativa RBAC do catalogo e embeddings (RN-02, RN-18).")
public class CatalogController {

    public record EmbeddingReindexResponse(int indexedCount, boolean enabled, String model) {}

    private final CatalogLookupService catalogLookupService;
    private final MasterDataAdminService adminService;
    private final CatalogEmbeddingIndexService embeddingIndexService;
    private final JwtClaimExtractor jwtClaimExtractor;

    public CatalogController(
            CatalogLookupService catalogLookupService,
            MasterDataAdminService adminService,
            CatalogEmbeddingIndexService embeddingIndexService,
            JwtClaimExtractor jwtClaimExtractor) {
        this.catalogLookupService = catalogLookupService;
        this.adminService = adminService;
        this.embeddingIndexService = embeddingIndexService;
        this.jwtClaimExtractor = jwtClaimExtractor;
    }

    @GetMapping
    @BusinessRule(
            id = "RN-30",
            title = "Projecao sanitizada de GET /api/catalog para perfil operacional",
            phase = "SECURITY",
            summary =
                    "Redige referenceUnitPrice, expenseType, availableInternalQuantity e activeQuotesCount como null para usuarios sem papel privilegiado.")
    @Operation(
            summary = "Pesquisar itens do catalogo de TI",
            description =
                    "Retorna projecao sanitizada (sem preco, estoque, cotacoes ou CAPEX/OPEX) para perfil operacional e visao completa para papeis privilegiados (RN-30).")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Itens encontrados"),
        @ApiResponse(responseCode = "401", description = "JWT ausente ou invalido")
    })
    public List<CatalogLookupResponse> listCatalog(
            @RequestParam(required = false) String q, JwtAuthenticationToken authentication) {
        List<CatalogLookupResponse> items = catalogLookupService.listCatalog(q);
        if (jwtClaimExtractor.hasPrivilegedReadAccess(authentication)) {
            return items;
        }
        return items.stream().map(CatalogLookupResponse::redactForOperational).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(
            summary = "Cadastrar novo item no catalogo",
            description =
                    "Restrito a ROLE_IT_DIRECTOR ou ROLE_ADMIN (RN-18). Dispara indexacao vetorial assincrona se habilitada.")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "Item criado"),
        @ApiResponse(responseCode = "400", description = "Payload invalido"),
        @ApiResponse(responseCode = "401", description = "JWT ausente ou invalido"),
        @ApiResponse(responseCode = "403", description = "Papel insuficiente"),
        @ApiResponse(
                responseCode = "409",
                description = "Item ja existente com mesmo nome normalizado")
    })
    public CatalogLookupResponse createCatalogItem(
            @Valid @RequestBody CreateCatalogItemRequest request, Authentication authentication) {
        String actor = authentication != null ? authentication.getName() : "unknown";
        return adminService.createCatalogItem(request, actor);
    }

    @PostMapping("/embeddings/reindex")
    @Operation(
            summary = "Reindexar embeddings pgvector ausentes",
            description = "Backfill idempotente restrito a ROLE_IT_DIRECTOR ou ROLE_ADMIN.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Resultado da reindexacao"),
        @ApiResponse(responseCode = "401", description = "JWT ausente ou invalido"),
        @ApiResponse(responseCode = "403", description = "Papel insuficiente")
    })
    public EmbeddingReindexResponse reindexCatalogEmbeddings() {
        int indexed = embeddingIndexService.reindexMissingEmbeddings();
        return new EmbeddingReindexResponse(
                indexed, embeddingIndexService.isEnabled(), embeddingIndexService.currentModel());
    }
}
