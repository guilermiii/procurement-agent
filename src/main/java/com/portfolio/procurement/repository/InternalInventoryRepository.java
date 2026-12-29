package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.InternalInventory;
import com.portfolio.procurement.model.InventoryType;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface InternalInventoryRepository extends JpaRepository<InternalInventory, Long> {

    List<InternalInventory> findByCatalogItemIdAndInventoryTypeAndAvailableQuantityGreaterThan(
            Long catalogItemId, InventoryType inventoryType, int minQuantity);

    List<InternalInventory> findByCapabilityKeyAndInventoryTypeAndAvailableQuantityGreaterThan(
            String capabilityKey, InventoryType inventoryType, int minQuantity);

    List<InternalInventory> findByCatalogItemIdInAndInventoryTypeAndAvailableQuantityGreaterThan(
            Collection<Long> catalogItemIds, InventoryType inventoryType, int minQuantity);

    List<InternalInventory> findByCapabilityKeyInAndInventoryTypeAndAvailableQuantityGreaterThan(
            Collection<String> capabilityKeys, InventoryType inventoryType, int minQuantity);
}
