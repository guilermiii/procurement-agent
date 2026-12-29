package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.Supplier;
import com.portfolio.procurement.model.SupplierStatus;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SupplierRepository extends JpaRepository<Supplier, Long> {
    Optional<Supplier> findByNameIgnoreCase(String name);

    List<Supplier> findByStatus(SupplierStatus status);
}
