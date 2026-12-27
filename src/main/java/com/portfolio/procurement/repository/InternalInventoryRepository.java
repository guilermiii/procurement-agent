package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.InternalInventory;
import com.portfolio.procurement.model.InventoryType;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface InternalInventoryRepository extends JpaRepository<InternalInventory, Long> {

    List<InternalInventory> findByCatalogItemIdAndInventoryTypeAndAvailableQuantityGreaterThan(
            Long catalogItemId, InventoryType inventoryType, int minQuantity);

    List<InternalInventory> findByCapabilityKeyAndInventoryTypeAndAvailableQuantityGreaterThan(
            String capabilityKey, InventoryType inventoryType, int minQuantity);
}
