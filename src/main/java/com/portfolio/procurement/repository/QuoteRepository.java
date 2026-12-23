package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.Quote;
import com.portfolio.procurement.model.SupplierStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface QuoteRepository extends JpaRepository<Quote, Long> {
    List<Quote> findTop3ByItemNameIgnoreCaseAndSupplierStatusOrderByUnitPriceAsc(
            String itemName,
            SupplierStatus status);
}
