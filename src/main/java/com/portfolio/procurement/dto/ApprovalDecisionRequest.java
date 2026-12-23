package com.portfolio.procurement.dto;

import jakarta.validation.constraints.NotBlank;

public record ApprovalDecisionRequest(
        @NotBlank String approver,
        boolean approved,
        String reason
) {
}
