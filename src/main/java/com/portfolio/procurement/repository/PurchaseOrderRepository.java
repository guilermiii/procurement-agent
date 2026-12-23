package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.PurchaseOrder;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface PurchaseOrderRepository extends JpaRepository<PurchaseOrder, Long> {
    Optional<PurchaseOrder> findByIdempotencyKey(String idempotencyKey);
}
