package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.IdempotencyKeyRecord;
import org.springframework.data.jpa.repository.JpaRepository;

public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKeyRecord, String> {
}
