package com.portfolio.procurement.dto;

import com.portfolio.procurement.model.SupplierStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;

public record CreateSupplierRequest(
        @NotBlank @Size(max = 150) String name,
        @NotNull SupplierStatus status,
        boolean infosecCertified,
        LocalDate infosecExpiresAt,
        boolean dpaSigned) {}
