package com.portfolio.procurement.dto;

import com.portfolio.procurement.model.SupplierStatus;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;

public record UpdateSupplierRequest(
        @Size(max = 150) String name,
        SupplierStatus status,
        Boolean infosecCertified,
        LocalDate infosecExpiresAt,
        Boolean clearInfosecExpiresAt,
        Boolean dpaSigned) {}
