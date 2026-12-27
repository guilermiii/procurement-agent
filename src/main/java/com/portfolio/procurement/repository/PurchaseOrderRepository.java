package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.PurchaseOrder;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Optional;

public interface PurchaseOrderRepository extends JpaRepository<PurchaseOrder, Long> {
    Optional<PurchaseOrder> findByIdempotencyKey(String idempotencyKey);

    @Query(value = "SELECT * FROM purchase_orders WHERE id = :id FOR NO KEY UPDATE", nativeQuery = true)
    Optional<PurchaseOrder> findByIdForNoKeyUpdate(@Param("id") Long id);

    @Query(value = "SELECT pg_advisory_xact_lock(hashtext(LOWER(TRIM(:requester))))", nativeQuery = true)
    void acquireRequesterAdvisoryLock(@Param("requester") String requester);

    @Query(value = "SELECT COALESCE(SUM(total_amount), 0) FROM purchase_orders " +
            "WHERE LOWER(TRIM(requester)) = LOWER(TRIM(:requester)) " +
            "AND status IN ('APPROVED', 'PENDING_APPROVAL') " +
            "AND created_at >= :since", nativeQuery = true)
    BigDecimal sumRecentSpend24h(@Param("requester") String requester, @Param("since") OffsetDateTime since);
}
