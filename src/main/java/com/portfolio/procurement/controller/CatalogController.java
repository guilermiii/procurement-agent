package com.portfolio.procurement.controller;

import com.portfolio.procurement.dto.CatalogLookupResponse;
import com.portfolio.procurement.dto.CreateCatalogItemRequest;
import com.portfolio.procurement.service.CatalogLookupService;
import com.portfolio.procurement.service.MasterDataAdminService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/catalog")
public class CatalogController {

    private final CatalogLookupService catalogLookupService;
    private final MasterDataAdminService adminService;

    public CatalogController(
            CatalogLookupService catalogLookupService, MasterDataAdminService adminService) {
        this.catalogLookupService = catalogLookupService;
        this.adminService = adminService;
    }

    @GetMapping
    public List<CatalogLookupResponse> listCatalog(@RequestParam(required = false) String q) {
        return catalogLookupService.listCatalog(q);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CatalogLookupResponse createCatalogItem(
            @Valid @RequestBody CreateCatalogItemRequest request, Authentication authentication) {
        String actor = authentication != null ? authentication.getName() : "unknown";
        return adminService.createCatalogItem(request, actor);
    }
}
