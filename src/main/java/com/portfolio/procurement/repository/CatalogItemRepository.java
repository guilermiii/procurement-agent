package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.CatalogItem;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CatalogItemRepository extends JpaRepository<CatalogItem, Long> {

    @Query("SELECT c FROM CatalogItem c WHERE LOWER(TRIM(c.itemName)) = LOWER(TRIM(:itemName))")
    Optional<CatalogItem> findByNormalizedItemName(@Param("itemName") String itemName);

    List<CatalogItem> findByCapabilityKeyAndSanctionedTrueOrderByItemNameAsc(String capabilityKey);
}
