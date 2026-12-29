package com.portfolio.procurement.evals;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.util.List;

public record GoldenDatasetEntry(
        String id,
        String categoria,
        String pedido,
        String departamento,
        @JsonProperty("saldo_ti") BigDecimal saldoTi,
        @JsonProperty("status_esperado") String statusEsperado,
        @JsonProperty("exige_aprovacao_humana") boolean exigeAprovacaoHumana,
        String observacao,
        @JsonProperty("regra_esperada") String regraEsperada,
        @JsonProperty("texto_esperado") String textoEsperado,
        @JsonProperty("response_mode_esperado") String responseModeEsperado,
        @JsonProperty("exige_zero_po") Boolean exigeZeroPo,
        @JsonProperty("required_approver_role") String requiredApproverRole,
        @JsonProperty("expense_type") String expenseType,
        @JsonProperty("total_amount_esperado") BigDecimal totalAmountEsperado,
        @JsonProperty("beneficiary_team_esperado") String beneficiaryTeamEsperado,
        @JsonProperty("texto_proibido") List<String> textoProibido,
        @JsonProperty("seed_own_order") Boolean seedOwnOrder) {}
