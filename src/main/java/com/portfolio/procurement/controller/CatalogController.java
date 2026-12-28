package com.portfolio.procurement.controller;

import com.portfolio.procurement.dto.CatalogLookupResponse;
import com.portfolio.procurement.service.CatalogLookupService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/catalog")
public class CatalogController {

    private final CatalogLookupService catalogLookupService;

    public CatalogController(CatalogLookupService catalogLookupService) {
        this.catalogLookupService = catalogLookupService;
    }

    @GetMapping
    public List<CatalogLookupResponse> listCatalog(@RequestParam(required = false) String q) {
        return catalogLookupService.listCatalog(q);
    }
}
