package com.portfolio.procurement.agent;

import com.portfolio.procurement.agent.tools.ProcurementTools;
import com.portfolio.procurement.dto.AgentOrderResponse;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.PurchaseOrder;
import com.portfolio.procurement.repository.PurchaseOrderRepository;
import com.portfolio.procurement.service.AuditService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class ProcurementAgent {

    private static final Logger log = LoggerFactory.getLogger(ProcurementAgent.class);
    private static final String SYSTEM_PROMPT_PATH = "prompts/procurement-system.md";
    private static final Pattern STATUS_FIELD_PATTERN =
            Pattern.compile("(?i)[*`]{0,3}status[*`]{0,3}\\s*[:=]\\s*[*`]{0,3}(APPROVED|PENDING_APPROVAL|REJECTED|NEEDS_CLARIFICATION)[*`]{0,3}|(?i)[*`]{0,3}status\\s*[:=][*`]{0,3}\\s*[*`]{0,3}(APPROVED|PENDING_APPROVAL|REJECTED|NEEDS_CLARIFICATION)[*`]{0,3}");

    private final ChatClient chatClient;
    private final ProcurementTools procurementTools;
    private final CostTracker costTracker;
    private final AuditService auditService;
    private final PurchaseOrderRepository orderRepository;
    private final String systemPrompt;

    public ProcurementAgent(
            ChatClient.Builder chatClientBuilder,
            ProcurementTools procurementTools,
            CostTracker costTracker,
            AuditService auditService,
            PurchaseOrderRepository orderRepository) {
        this.chatClient = chatClientBuilder.build();
        this.procurementTools = procurementTools;
        this.costTracker = costTracker;
        this.auditService = auditService;
        this.orderRepository = orderRepository;
        this.systemPrompt = loadSystemPrompt();
    }

    public AgentOrderResponse handleRequest(String idempotencyKey, String requester, String message) {
        String userPrompt = "idempotencyKey: " + idempotencyKey
                + "\nrequester: " + requester
                + "\npedido: " + message;

        ChatResponse response = chatClient.prompt()
                .system(systemPrompt)
                .user(userPrompt)
                .tools(procurementTools)
                .call()
                .chatResponse();

        String content = (response != null && response.getResult() != null
                && response.getResult().getOutput() != null)
                ? response.getResult().getOutput().getText()
                : "Sem resposta do agente";

        int promptTokens = 0;
        int completionTokens = 0;
        if (response != null && response.getMetadata() != null && response.getMetadata().getUsage() != null) {
            Usage usage = response.getMetadata().getUsage();
            promptTokens = usage.getPromptTokens() != null ? usage.getPromptTokens() : 0;
            completionTokens = usage.getCompletionTokens() != null ? usage.getCompletionTokens() : 0;
        }
        BigDecimal cost = costTracker.estimateCostUsd(promptTokens, completionTokens);
        OrderStatus status = inferStatus(content);

        Optional<PurchaseOrder> createdOrder = orderRepository.findByIdempotencyKey(idempotencyKey);
        auditService.record(
                createdOrder.map(PurchaseOrder::getId).orElse(null),
                requester,
                createdOrder.map(PurchaseOrder::getSupplierId).orElse(null),
                status.name(),
                "AGENT_EXECUTION",
                content,
                promptTokens,
                completionTokens,
                cost);

        log.info("Agent handled idempotencyKey={} status={} tokens={}/{} cost={}",
                idempotencyKey, status, promptTokens, completionTokens, cost);

        return new AgentOrderResponse(idempotencyKey, status, content, promptTokens, completionTokens, cost);
    }

    public OrderStatus inferStatus(String text) {
        if (text == null || text.isBlank()) {
            return OrderStatus.NEEDS_CLARIFICATION;
        }
        Matcher matcher = STATUS_FIELD_PATTERN.matcher(text);
        if (matcher.find()) {
            String value = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
            return OrderStatus.valueOf(value.toUpperCase());
        }
        return OrderStatus.NEEDS_CLARIFICATION;
    }

    private String loadSystemPrompt() {
        try {
            ClassPathResource resource = new ClassPathResource(SYSTEM_PROMPT_PATH);
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Nao foi possivel carregar system prompt em " + SYSTEM_PROMPT_PATH, e);
        }
    }
}
