package com.portfolio.procurement.controller;

import com.portfolio.procurement.dto.InventoryResponse;
import com.portfolio.procurement.repository.InternalInventoryRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/inventory")
public class InventoryController {

    private final InternalInventoryRepository inventoryRepository;

    public InventoryController(InternalInventoryRepository inventoryRepository) {
        this.inventoryRepository = inventoryRepository;
    }

    @GetMapping
    public List<InventoryResponse> listAll() {
        return inventoryRepository.findAll()
                .stream()
                .map(InventoryResponse::from)
                .toList();
    }
}
