package com.portfolio.procurement.controller;

import com.portfolio.procurement.dto.SupplierLookupResponse;
import com.portfolio.procurement.model.SupplierStatus;
import com.portfolio.procurement.service.CatalogLookupService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/suppliers")
public class SupplierController {

    private final CatalogLookupService catalogLookupService;

    public SupplierController(CatalogLookupService catalogLookupService) {
        this.catalogLookupService = catalogLookupService;
    }

    @GetMapping
    public List<SupplierLookupResponse> listSuppliers(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) SupplierStatus status) {
        return catalogLookupService.listSuppliers(q, status);
    }
}
