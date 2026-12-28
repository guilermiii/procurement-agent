package com.portfolio.procurement.dto;

import com.portfolio.procurement.model.SupplierStatus;
import java.time.LocalDate;

public record SupplierLookupResponse(
        Long id,
        String name,
        SupplierStatus status,
        boolean infosecCertified,
        LocalDate infosecExpiresAt,
        boolean dpaSigned,
        boolean infosecValid,
        long quotesCount) {}
