package com.portfolio.procurement.controller;

import com.portfolio.procurement.dto.CreateQuoteRequest;
import com.portfolio.procurement.dto.CreateSupplierRequest;
import com.portfolio.procurement.dto.QuoteManagementResponse;
import com.portfolio.procurement.dto.SupplierLookupResponse;
import com.portfolio.procurement.dto.UpdateQuoteRequest;
import com.portfolio.procurement.dto.UpdateSupplierRequest;
import com.portfolio.procurement.model.SupplierStatus;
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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/suppliers")
@Tag(
        name = "Fornecedores e Cotacoes",
        description =
                "Leitura autenticada e gestao RBAC de fornecedores, conformidade InfoSec/DPA e cotacoes (RN-04, RN-05, RN-18).")
public class SupplierController {

    private final CatalogLookupService catalogLookupService;
    private final MasterDataAdminService adminService;

    public SupplierController(
            CatalogLookupService catalogLookupService, MasterDataAdminService adminService) {
        this.catalogLookupService = catalogLookupService;
        this.adminService = adminService;
    }

    @GetMapping
    @Operation(
            summary = "Listar fornecedores",
            description =
                    "Filtra por termo e status com validade InfoSec calculada em UTC. Restrito a papeis privilegiados (RN-28).")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Fornecedores encontrados"),
        @ApiResponse(responseCode = "401", description = "JWT ausente ou invalido"),
        @ApiResponse(responseCode = "403", description = "Papel sem acesso a fornecedores")
    })
    public List<SupplierLookupResponse> listSuppliers(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) SupplierStatus status) {
        return catalogLookupService.listSuppliers(q, status);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(
            summary = "Cadastrar fornecedor",
            description = "Restrito a ROLE_IT_DIRECTOR ou ROLE_ADMIN (RN-18).")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "Fornecedor criado"),
        @ApiResponse(responseCode = "400", description = "Payload invalido"),
        @ApiResponse(responseCode = "401", description = "JWT ausente ou invalido"),
        @ApiResponse(responseCode = "403", description = "Papel insuficiente"),
        @ApiResponse(responseCode = "409", description = "Nome de fornecedor duplicado")
    })
    public SupplierLookupResponse createSupplier(
            @Valid @RequestBody CreateSupplierRequest request, Authentication authentication) {
        String actor = authentication != null ? authentication.getName() : "unknown";
        return adminService.createSupplier(request, actor);
    }

    @PatchMapping("/{id}")
    @Operation(
            summary = "Atualizar fornecedor e conformidade InfoSec/DPA",
            description = "Restrito a ROLE_IT_DIRECTOR ou ROLE_ADMIN sem DELETE fisico (RN-18).")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Fornecedor atualizado"),
        @ApiResponse(responseCode = "401", description = "JWT ausente ou invalido"),
        @ApiResponse(responseCode = "403", description = "Papel insuficiente"),
        @ApiResponse(responseCode = "404", description = "Fornecedor nao encontrado"),
        @ApiResponse(responseCode = "409", description = "Nome duplicado"),
        @ApiResponse(responseCode = "422", description = "Nome de fornecedor invalido")
    })
    public SupplierLookupResponse updateSupplier(
            @PathVariable Long id,
            @Valid @RequestBody UpdateSupplierRequest request,
            Authentication authentication) {
        String actor = authentication != null ? authentication.getName() : "unknown";
        return adminService.updateSupplier(id, request, actor);
    }

    @GetMapping("/{id}/quotes")
    @Operation(
            summary = "Listar cotacoes de um fornecedor",
            description =
                    "Calcula annualTcv e infosecEligible no backend em UTC. Restrito a papeis privilegiados (RN-28).")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Cotacoes do fornecedor"),
        @ApiResponse(responseCode = "401", description = "JWT ausente ou invalido"),
        @ApiResponse(responseCode = "403", description = "Papel sem acesso a cotacoes"),
        @ApiResponse(responseCode = "404", description = "Fornecedor nao encontrado")
    })
    public List<QuoteManagementResponse> listSupplierQuotes(@PathVariable Long id) {
        return adminService.listSupplierQuotes(id);
    }

    @PostMapping("/{id}/quotes")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(
            summary = "Cadastrar cotacao para fornecedor",
            description = "Restrito a ROLE_IT_DIRECTOR ou ROLE_ADMIN (RN-18).")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "Cotacao criada"),
        @ApiResponse(responseCode = "400", description = "Payload invalido"),
        @ApiResponse(responseCode = "401", description = "JWT ausente ou invalido"),
        @ApiResponse(responseCode = "403", description = "Papel insuficiente"),
        @ApiResponse(
                responseCode = "404",
                description = "Fornecedor ou item de catalogo nao encontrado"),
        @ApiResponse(
                responseCode = "409",
                description = "Cotacao duplicada para fornecedor e item"),
        @ApiResponse(responseCode = "422", description = "Preco ou prazo invalido")
    })
    public QuoteManagementResponse createSupplierQuote(
            @PathVariable Long id,
            @Valid @RequestBody CreateQuoteRequest request,
            Authentication authentication) {
        String actor = authentication != null ? authentication.getName() : "unknown";
        return adminService.createSupplierQuote(id, request, actor);
    }

    @PatchMapping("/{id}/quotes/{quoteId}")
    @Operation(
            summary = "Atualizar preco ou prazo de cotacao",
            description = "Restrito a ROLE_IT_DIRECTOR ou ROLE_ADMIN (RN-18).")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Cotacao atualizada"),
        @ApiResponse(responseCode = "401", description = "JWT ausente ou invalido"),
        @ApiResponse(responseCode = "403", description = "Papel insuficiente"),
        @ApiResponse(
                responseCode = "404",
                description = "Cotacao nao encontrada para o fornecedor"),
        @ApiResponse(responseCode = "422", description = "Preco ou prazo invalido")
    })
    public QuoteManagementResponse updateSupplierQuote(
            @PathVariable Long id,
            @PathVariable Long quoteId,
            @Valid @RequestBody UpdateQuoteRequest request,
            Authentication authentication) {
        String actor = authentication != null ? authentication.getName() : "unknown";
        return adminService.updateSupplierQuote(id, quoteId, request, actor);
    }
}
