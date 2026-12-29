package com.portfolio.procurement.controller;

import com.portfolio.procurement.dto.CatalogInclusionRequestResponse;
import com.portfolio.procurement.dto.CreateCatalogInclusionRequest;
import com.portfolio.procurement.dto.TriageCatalogInclusionRequest;
import com.portfolio.procurement.model.CatalogInclusionStatus;
import com.portfolio.procurement.security.JwtClaimExtractor;
import com.portfolio.procurement.service.CatalogInclusionRequestService;
import com.portfolio.procurement.service.PaginationSupport;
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
    public CatalogInclusionRequestResponse create(
            @Valid @RequestBody CreateCatalogInclusionRequest request,
            JwtAuthenticationToken authentication) {
        String requester = jwtClaimExtractor.extractSubject(authentication.getToken());
        String department = jwtClaimExtractor.extractDepartment(authentication.getToken());
        return inclusionRequestService.createRequest(request, requester, department);
    }

    @GetMapping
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
    public CatalogInclusionRequestResponse triage(
            @PathVariable Long id,
            @Valid @RequestBody TriageCatalogInclusionRequest request,
            JwtAuthenticationToken authentication) {
        String actor = jwtClaimExtractor.extractSubject(authentication.getToken());
        return inclusionRequestService.triageRequest(id, request, actor);
    }
}
