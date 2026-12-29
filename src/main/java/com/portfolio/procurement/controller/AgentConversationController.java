package com.portfolio.procurement.controller;

import com.portfolio.procurement.dto.ConversationDetailResponse;
import com.portfolio.procurement.dto.ConversationSummaryResponse;
import com.portfolio.procurement.security.JwtClaimExtractor;
import com.portfolio.procurement.service.ConversationService;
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
public class AgentConversationController {

    private final ConversationService conversationService;
    private final JwtClaimExtractor jwtClaimExtractor;

    public AgentConversationController(
            ConversationService conversationService, JwtClaimExtractor jwtClaimExtractor) {
        this.conversationService = conversationService;
        this.jwtClaimExtractor = jwtClaimExtractor;
    }

    @GetMapping
    public List<ConversationSummaryResponse> listConversations(
            @RequestParam(name = "limit", defaultValue = "20") int limit,
            @RequestParam(name = "page", defaultValue = "0") int page,
            JwtAuthenticationToken authentication) {
        String ownerSub = jwtClaimExtractor.extractSubject(authentication.getToken());
        return conversationService.listConversations(ownerSub, limit, page);
    }

    @GetMapping("/{conversationId}")
    public ConversationDetailResponse getConversation(
            @PathVariable UUID conversationId, JwtAuthenticationToken authentication) {
        String ownerSub = jwtClaimExtractor.extractSubject(authentication.getToken());
        return conversationService.getConversationDetail(conversationId, ownerSub);
    }

    @DeleteMapping("/{conversationId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteConversation(
            @PathVariable UUID conversationId, JwtAuthenticationToken authentication) {
        String ownerSub = jwtClaimExtractor.extractSubject(authentication.getToken());
        conversationService.deleteConversation(conversationId, ownerSub);
    }
}
