package com.portfolio.procurement.dto;

import com.portfolio.procurement.model.ApproverRole;

public record ApprovalDecisionRequest(
        String approver,
        ApproverRole approverRole,
        boolean approved,
        String reason
) {
}
