package com.portfolio.procurement.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.procurement.dto.ConversationDetailResponse;
import com.portfolio.procurement.dto.ConversationMessageResponse;
import com.portfolio.procurement.dto.ConversationSummaryResponse;
import com.portfolio.procurement.security.JwtClaimExtractor;
import com.portfolio.procurement.security.OperationalRedactionSupport;
import com.portfolio.procurement.service.ConversationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/agent/conversations")
@Tag(
        name = "Conversas do Agente",
        description =
                "Historico multi-turn paginado por usuario e exclusao voluntaria LGPD (RN-23, RN-27).")
public class AgentConversationController {

    private final ConversationService conversationService;
    private final JwtClaimExtractor jwtClaimExtractor;
    private final ObjectMapper objectMapper;

    public AgentConversationController(
            ConversationService conversationService,
            JwtClaimExtractor jwtClaimExtractor,
            ObjectMapper objectMapper) {
        this.conversationService = conversationService;
        this.jwtClaimExtractor = jwtClaimExtractor;
        this.objectMapper = objectMapper;
    }

    @GetMapping
    @Operation(
            summary = "Listar conversas do usuario autenticado",
            description = "Retorna apenas conversas cujo owner_sub corresponde ao jwt.sub (RN-23).")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Lista paginada de conversas"),
        @ApiResponse(responseCode = "401", description = "JWT ausente ou invalido")
    })
    public List<ConversationSummaryResponse> listConversations(
            @RequestParam(name = "limit", defaultValue = "20") int limit,
            @RequestParam(name = "page", defaultValue = "0") int page,
            JwtAuthenticationToken authentication) {
        String ownerSub = jwtClaimExtractor.extractSubject(authentication.getToken());
        return conversationService.listConversations(ownerSub, limit, page);
    }

    @GetMapping("/{conversationId}")
    @Operation(
            summary = "Obter detalhe e mensagens de uma conversa",
            description =
                    "Aplica Anti-IDOR retornando 404 para conversas inexistentes ou de terceiros (RN-23).")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Detalhe e mensagens da conversa"),
        @ApiResponse(responseCode = "401", description = "JWT ausente ou invalido"),
        @ApiResponse(responseCode = "404", description = "Conversa nao encontrada")
    })
    public ConversationDetailResponse getConversation(
            @PathVariable UUID conversationId, JwtAuthenticationToken authentication) {
        String ownerSub = jwtClaimExtractor.extractSubject(authentication.getToken());
        ConversationDetailResponse detail =
                conversationService.getConversationDetail(conversationId, ownerSub);
        if (jwtClaimExtractor.hasPrivilegedReadAccess(authentication)) {
            return detail;
        }
        List<ConversationMessageResponse> redactedMessages =
                detail.messages().stream()
                        .map(
                                m -> {
                                    String ruleTriggered =
                                            OperationalRedactionSupport.extractRuleTriggered(
                                                    m.structuredPayload(), objectMapper);
                                    String redactedContent =
                                            OperationalRedactionSupport.redactRejectionReason(
                                                    ruleTriggered, m.content());
                                    return new ConversationMessageResponse(
                                            m.id(),
                                            m.idempotencyKey(),
                                            m.role(),
                                            redactedContent,
                                            m.responseMode(),
                                            m.purchaseOrderId(),
                                            OperationalRedactionSupport.redactStructuredPayloadJson(
                                                    m.structuredPayload(), objectMapper),
                                            m.promptTokens(),
                                            m.completionTokens(),
                                            m.estimatedCostUsd(),
                                            m.createdAt());
                                })
                        .toList();
        return new ConversationDetailResponse(
                detail.conversationId(),
                detail.department(),
                detail.status(),
                detail.expiresAt(),
                detail.createdAt(),
                detail.updatedAt(),
                redactedMessages);
    }

    @DeleteMapping("/{conversationId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(
            summary = "Excluir conversa voluntariamente (LGPD)",
            description =
                    "Remove mensagens em cascata e limpa response_payload de idempotencia, preservando POs fiscais e audit_logs (RN-27).")
    @ApiResponses({
        @ApiResponse(responseCode = "204", description = "Conversa excluida"),
        @ApiResponse(responseCode = "401", description = "JWT ausente ou invalido"),
        @ApiResponse(responseCode = "404", description = "Conversa nao encontrada")
    })
    public void deleteConversation(
            @PathVariable UUID conversationId, JwtAuthenticationToken authentication) {
        String ownerSub = jwtClaimExtractor.extractSubject(authentication.getToken());
        conversationService.deleteConversation(conversationId, ownerSub);
    }
}
