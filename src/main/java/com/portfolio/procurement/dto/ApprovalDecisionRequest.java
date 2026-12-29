package com.portfolio.procurement.dto;

import com.portfolio.procurement.model.ApproverRole;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Decisao humana (HITL) sobre pedido PENDING_APPROVAL (RN-13, RN-14, RN-17).")
public record ApprovalDecisionRequest(
        @Schema(description = "Ignorado pelo backend; aprovador derivado do JWT (RN-00).")
                String approver,
        @Schema(description = "Ignorado pelo backend; papel derivado do JWT (RN-00).")
                ApproverRole approverRole,
        @Schema(description = "true para aprovar, false para rejeitar.") boolean approved,
        @Schema(description = "Justificativa opcional da decisao.") String reason) {}
