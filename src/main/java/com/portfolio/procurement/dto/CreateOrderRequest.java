package com.portfolio.procurement.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

@Schema(description = "Solicitacao estruturada direta de compra (RN-00..RN-12, RN-15).")
public record CreateOrderRequest(
        @Schema(
                        description =
                                "Ignorado pelo backend; identidade derivada exclusivamente do JWT (RN-00).")
                String requester,
        @Schema(
                        description =
                                "Ignorado pelo backend; departamento derivado exclusivamente do JWT (RN-00).")
                String department,
        @Schema(description = "Nome do item no catalogo de TI.", example = "monitor 27 polegadas")
                @NotBlank
                @Size(max = 200)
                String itemName,
        @Schema(description = "Quantidade desejada (1..10000).", example = "1")
                @NotNull
                @Positive
                @Max(10000)
                Integer quantity,
        @Schema(
                        description =
                                "ID opcional do fornecedor preferido (validado contra menor preco/prazo).")
                Long supplierId,
        @Schema(description = "Prazo maximo de entrega em dias (SLA, RN-07).", example = "10")
                @Positive
                Integer maxDeliveryDays,
        @Schema(description = "Justificativa opcional do agente/solicitante.") @Size(max = 1000)
                String agentJustification,
        @Schema(description = "Tokens de prompt reportados pelo agente.") @PositiveOrZero
                Integer promptTokens,
        @Schema(description = "Tokens de conclusao reportados pelo agente.") @PositiveOrZero
                Integer completionTokens,
        @Schema(description = "Custo estimado USD reportado pelo agente.") @PositiveOrZero
                BigDecimal estimatedCostUsd,
        @Schema(
                        description = "Subtime interno de TI beneficiario (informativo, RN-22).",
                        example = "engenharia")
                @Size(max = 100)
                String beneficiaryTeam) {

    public CreateOrderRequest(
            String requester,
            String department,
            String itemName,
            Integer quantity,
            Long supplierId,
            Integer maxDeliveryDays,
            String agentJustification,
            Integer promptTokens,
            Integer completionTokens,
            BigDecimal estimatedCostUsd) {
        this(
                requester,
                department,
                itemName,
                quantity,
                supplierId,
                maxDeliveryDays,
                agentJustification,
                promptTokens,
                completionTokens,
                estimatedCostUsd,
                null);
    }
}
