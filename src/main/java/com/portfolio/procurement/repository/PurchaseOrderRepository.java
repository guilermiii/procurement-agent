package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.PurchaseOrder;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PurchaseOrderRepository extends JpaRepository<PurchaseOrder, Long> {
    Optional<PurchaseOrder> findByIdempotencyKey(String idempotencyKey);

    List<PurchaseOrder> findAllByOrderByCreatedAtDescIdDesc(Pageable pageable);

    List<PurchaseOrder> findByStatusOrderByCreatedAtDescIdDesc(
            OrderStatus status, Pageable pageable);

    @Query(
            "SELECT p FROM PurchaseOrder p "
                    + "WHERE LOWER(TRIM(p.requester)) = LOWER(TRIM(:requester)) "
                    + "AND p.status = :status "
                    + "ORDER BY p.createdAt DESC, p.id DESC")
    List<PurchaseOrder> findByRequesterNormalizedAndStatusOrderByCreatedAtDescIdDesc(
            @Param("requester") String requester,
            @Param("status") OrderStatus status,
            Pageable pageable);

    @Query(
            "SELECT p FROM PurchaseOrder p "
                    + "WHERE LOWER(TRIM(p.requester)) = LOWER(TRIM(:requester)) "
                    + "ORDER BY p.createdAt DESC, p.id DESC")
    List<PurchaseOrder> findByRequesterNormalizedOrderByCreatedAtDescIdDesc(
            @Param("requester") String requester, Pageable pageable);

    @Query(
            "SELECT p FROM PurchaseOrder p "
                    + "WHERE LOWER(TRIM(p.requester)) = LOWER(TRIM(:requester)) "
                    + "ORDER BY p.createdAt DESC, p.id DESC")
    List<PurchaseOrder> findByRequesterNormalizedOrderByCreatedAtDescIdDesc(
            @Param("requester") String requester);

    @Query(
            "SELECT p FROM PurchaseOrder p "
                    + "WHERE p.id = :id AND LOWER(TRIM(p.requester)) = LOWER(TRIM(:requester))")
    Optional<PurchaseOrder> findByIdAndRequesterNormalized(
            @Param("id") Long id, @Param("requester") String requester);

    @Query(
            value = "SELECT * FROM purchase_orders WHERE id = :id FOR NO KEY UPDATE",
            nativeQuery = true)
    Optional<PurchaseOrder> findByIdForNoKeyUpdate(@Param("id") Long id);

    @Query(
            value = "SELECT pg_advisory_xact_lock(hashtext(LOWER(TRIM(:requester))))",
            nativeQuery = true)
    void acquireRequesterAdvisoryLock(@Param("requester") String requester);

    @Query(
            value =
                    "SELECT COALESCE(SUM(total_amount), 0) FROM purchase_orders "
                            + "WHERE LOWER(TRIM(requester)) = LOWER(TRIM(:requester)) "
                            + "AND status IN ('APPROVED', 'PENDING_APPROVAL') "
                            + "AND created_at >= :since",
            nativeQuery = true)
    BigDecimal sumRecentSpend24h(
            @Param("requester") String requester, @Param("since") OffsetDateTime since);

    @Query(
            value =
                    "SELECT * FROM purchase_orders "
                            + "WHERE status = 'PENDING_APPROVAL' "
                            + "AND budget_state = 'RESERVED' "
                            + "AND hold_expires_at IS NOT NULL "
                            + "AND hold_expires_at <= :now "
                            + "ORDER BY hold_expires_at ASC "
                            + "LIMIT :batchSize "
                            + "FOR UPDATE SKIP LOCKED",
            nativeQuery = true)
    List<PurchaseOrder> findExpiredHoldsForUpdateSkipLocked(
            @Param("now") OffsetDateTime now, @Param("batchSize") int batchSize);
}
