package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.AuditLog;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {
    List<AuditLog> findByPurchaseOrderIdOrderByCreatedAtAsc(Long purchaseOrderId);
}
