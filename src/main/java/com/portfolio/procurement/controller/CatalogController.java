package com.portfolio.procurement.controller;

import com.portfolio.procurement.dto.CatalogLookupResponse;
import com.portfolio.procurement.dto.CreateCatalogItemRequest;
import com.portfolio.procurement.service.CatalogEmbeddingIndexService;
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

    public record EmbeddingReindexResponse(int indexedCount, boolean enabled, String model) {}

    private final CatalogLookupService catalogLookupService;
    private final MasterDataAdminService adminService;
    private final CatalogEmbeddingIndexService embeddingIndexService;

    public CatalogController(
            CatalogLookupService catalogLookupService,
            MasterDataAdminService adminService,
            CatalogEmbeddingIndexService embeddingIndexService) {
        this.catalogLookupService = catalogLookupService;
        this.adminService = adminService;
        this.embeddingIndexService = embeddingIndexService;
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

    @PostMapping("/embeddings/reindex")
    public EmbeddingReindexResponse reindexCatalogEmbeddings() {
        int indexed = embeddingIndexService.reindexMissingEmbeddings();
        return new EmbeddingReindexResponse(
                indexed, embeddingIndexService.isEnabled(), embeddingIndexService.currentModel());
    }
}
