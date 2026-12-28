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
public class SupplierController {

    private final CatalogLookupService catalogLookupService;
    private final MasterDataAdminService adminService;

    public SupplierController(
            CatalogLookupService catalogLookupService, MasterDataAdminService adminService) {
        this.catalogLookupService = catalogLookupService;
        this.adminService = adminService;
    }

    @GetMapping
    public List<SupplierLookupResponse> listSuppliers(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) SupplierStatus status) {
        return catalogLookupService.listSuppliers(q, status);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public SupplierLookupResponse createSupplier(
            @Valid @RequestBody CreateSupplierRequest request, Authentication authentication) {
        String actor = authentication != null ? authentication.getName() : "unknown";
        return adminService.createSupplier(request, actor);
    }

    @PatchMapping("/{id}")
    public SupplierLookupResponse updateSupplier(
            @PathVariable Long id,
            @Valid @RequestBody UpdateSupplierRequest request,
            Authentication authentication) {
        String actor = authentication != null ? authentication.getName() : "unknown";
        return adminService.updateSupplier(id, request, actor);
    }

    @GetMapping("/{id}/quotes")
    public List<QuoteManagementResponse> listSupplierQuotes(@PathVariable Long id) {
        return adminService.listSupplierQuotes(id);
    }

    @PostMapping("/{id}/quotes")
    @ResponseStatus(HttpStatus.CREATED)
    public QuoteManagementResponse createSupplierQuote(
            @PathVariable Long id,
            @Valid @RequestBody CreateQuoteRequest request,
            Authentication authentication) {
        String actor = authentication != null ? authentication.getName() : "unknown";
        return adminService.createSupplierQuote(id, request, actor);
    }

    @PatchMapping("/{id}/quotes/{quoteId}")
    public QuoteManagementResponse updateSupplierQuote(
            @PathVariable Long id,
            @PathVariable Long quoteId,
            @Valid @RequestBody UpdateQuoteRequest request,
            Authentication authentication) {
        String actor = authentication != null ? authentication.getName() : "unknown";
        return adminService.updateSupplierQuote(id, quoteId, request, actor);
    }
}
