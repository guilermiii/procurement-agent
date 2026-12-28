package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.Quote;
import com.portfolio.procurement.model.SupplierStatus;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface QuoteRepository extends JpaRepository<Quote, Long> {
    @Query(
            "SELECT q FROM Quote q JOIN FETCH q.supplier JOIN FETCH q.catalogItem "
                    + "WHERE LOWER(TRIM(q.itemName)) = LOWER(TRIM(:itemName)) AND q.supplier.status = :status "
                    + "ORDER BY q.unitPrice ASC, q.deliveryDays ASC, q.supplier.id ASC")
    List<Quote> findActiveQuotesByItemName(
            @Param("itemName") String itemName, @Param("status") SupplierStatus status);

    @Query(
            "SELECT q FROM Quote q JOIN FETCH q.supplier JOIN FETCH q.catalogItem "
                    + "WHERE q.catalogItem.id = :catalogItemId AND q.supplier.status = :status "
                    + "ORDER BY q.unitPrice ASC, q.deliveryDays ASC, q.supplier.id ASC")
    List<Quote> findByCatalogItemIdAndSupplierStatus(
            @Param("catalogItemId") Long catalogItemId, @Param("status") SupplierStatus status);

    Optional<Quote> findBySupplierIdAndCatalogItemId(Long supplierId, Long catalogItemId);

    long countByCatalogItemIdAndSupplierStatus(Long catalogItemId, SupplierStatus status);

    long countByItemNameIgnoreCaseAndSupplierStatus(String itemName, SupplierStatus status);

    @Query(
            "SELECT q FROM Quote q JOIN FETCH q.supplier JOIN FETCH q.catalogItem "
                    + "WHERE q.supplier.status = :status")
    List<Quote> findAllBySupplierStatus(@Param("status") SupplierStatus status);

    @Query("SELECT q.supplier.id, COUNT(q) FROM Quote q GROUP BY q.supplier.id")
    List<Object[]> countQuotesGroupedBySupplier();

    long countBySupplierId(Long supplierId);

    @Query(
            "SELECT q FROM Quote q JOIN FETCH q.catalogItem JOIN FETCH q.supplier "
                    + "WHERE q.supplier.id = :supplierId "
                    + "ORDER BY LOWER(q.itemName) ASC, q.id ASC")
    List<Quote> findBySupplierIdWithCatalogItem(@Param("supplierId") Long supplierId);

    @Query(
            "SELECT q FROM Quote q JOIN FETCH q.catalogItem JOIN FETCH q.supplier "
                    + "WHERE q.id = :quoteId AND q.supplier.id = :supplierId")
    Optional<Quote> findByIdAndSupplierId(
            @Param("quoteId") Long quoteId, @Param("supplierId") Long supplierId);
}
