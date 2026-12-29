package com.portfolio.procurement.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
@Schema(description = "Requisicao de turno conversacional do agente (RN-19..RN-25).")
public record AgentOrderRequest(
        @Schema(
                        description =
                                "Ignorado pelo backend; identidade derivada exclusivamente do JWT (RN-00).")
                String requester,
        @Schema(description = "Mensagem em linguagem natural.", example = "Qual meu saldo de OPEX?")
                @NotBlank
                @Size(max = 2000)
                String message,
        @Schema(description = "ID opcional de conversa multi-turn pertencente ao usuario.")
                UUID conversationId,
        @Schema(
                        description =
                                "Quando true, exige preview deterministico antes de persistir PO (RN-24).")
                boolean requireConfirmationPreview) {

    public AgentOrderRequest(String requester, String message) {
        this(requester, message, null, false);
    }

    public AgentOrderRequest(String requester, String message, UUID conversationId) {
        this(requester, message, conversationId, false);
    }
}
