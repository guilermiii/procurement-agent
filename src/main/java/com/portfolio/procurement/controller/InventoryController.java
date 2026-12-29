package com.portfolio.procurement.controller;

import com.portfolio.procurement.dto.InventoryResponse;
import com.portfolio.procurement.repository.InternalInventoryRepository;
import com.portfolio.procurement.security.JwtClaimExtractor;
import com.portfolio.procurement.service.PaginationSupport;
import com.portfolio.procurement.service.PolicyService;
import java.util.List;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/inventory")
public class InventoryController {

    private final InternalInventoryRepository inventoryRepository;
    private final JwtClaimExtractor jwtClaimExtractor;

    public InventoryController(
            InternalInventoryRepository inventoryRepository, JwtClaimExtractor jwtClaimExtractor) {
        this.inventoryRepository = inventoryRepository;
        this.jwtClaimExtractor = jwtClaimExtractor;
    }

    @GetMapping
    public List<InventoryResponse> listAll(
            @RequestParam(defaultValue = "" + PaginationSupport.DEFAULT_LIST_LIMIT) int limit,
            @RequestParam(defaultValue = "0") int page,
            JwtAuthenticationToken authentication) {
        if (!jwtClaimExtractor.hasPrivilegedReadAccess(authentication)) {
            String department = jwtClaimExtractor.extractDepartment(authentication.getToken());
            if (!PolicyService.ALLOWED_DEPARTMENT.equalsIgnoreCase(department)) {
                throw new AccessDeniedException(
                        "Acesso negado ao estoque interno de TI para o departamento " + department);
            }
        }
        var pageable = PaginationSupport.toPageable(limit, page, Sort.by(Sort.Direction.ASC, "id"));
        return inventoryRepository.findAll(pageable).getContent().stream()
                .map(InventoryResponse::from)
                .toList();
    }
}
