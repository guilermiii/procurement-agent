package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.AuditLog;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {
    List<AuditLog> findByPurchaseOrderIdOrderByCreatedAtAsc(Long purchaseOrderId);

    List<AuditLog> findAllByOrderByCreatedAtDescIdDesc(Pageable pageable);

    @Query(
            "SELECT a FROM AuditLog a "
                    + "WHERE LOWER(TRIM(a.requester)) = LOWER(TRIM(:requester)) "
                    + "ORDER BY a.createdAt DESC, a.id DESC")
    List<AuditLog> findByRequesterNormalizedOrderByCreatedAtDescIdDesc(
            @Param("requester") String requester);

    @Query(
            "SELECT a FROM AuditLog a "
                    + "WHERE LOWER(TRIM(a.requester)) = LOWER(TRIM(:requester)) "
                    + "ORDER BY a.createdAt DESC, a.id DESC")
    List<AuditLog> findByRequesterNormalizedOrderByCreatedAtDescIdDesc(
            @Param("requester") String requester, Pageable pageable);
}
