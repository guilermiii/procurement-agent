package com.portfolio.procurement.dto;

import com.portfolio.procurement.model.ApproverRole;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record ApprovalDecisionRequest(
        @NotBlank String approver,
        @NotNull ApproverRole approverRole,
        boolean approved,
        String reason
) {
}
