package com.portfolio.procurement.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.portfolio.procurement.dto.AgentOrderRequest;
import com.portfolio.procurement.dto.AgentOrderResponse;
import com.portfolio.procurement.model.AgentResponseMode;
import com.portfolio.procurement.model.AuditLog;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.repository.AuditLogRepository;
import com.portfolio.procurement.repository.PurchaseOrderRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AgentQueryModeIntegrationTest extends AbstractPostgresIntegrationTest {

    @TestConfiguration
    static class StubChatModelConfig {
        @Bean
        @Primary
        ChatModel stubChatModel() {
            ChatModel mockModel = mock(ChatModel.class);
            when(mockModel.getDefaultOptions())
                    .thenAnswer(inv -> ToolCallingChatOptions.builder().build());
            return mockModel;
        }
    }

    @Autowired private TestRestTemplate restTemplate;
    @Autowired private PurchaseOrderRepository orderRepository;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private ChatModel chatModel;

    @BeforeEach
    void resetChatModelMock() {
        clearInvocations(chatModel);
    }

    private HttpHeaders agentHeaders(String key, String requester, String department) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", key);
        headers.setBearerAuth(TestJwtHelper.token(requester, department, List.of("EMPLOYEE")));
        return headers;
    }

    private ResponseEntity<AgentOrderResponse> postAgent(
            String key, String requester, String department, String message) {
        AgentOrderRequest body = new AgentOrderRequest(requester, message);
        return restTemplate.exchange(
                "/api/agent/orders",
                HttpMethod.POST,
                new HttpEntity<>(body, agentHeaders(key, requester, department)),
                AgentOrderResponse.class);
    }

    @Test
    void shouldExecuteReadOnlyQueryModeWithoutExposingSubmitToolCreatingPoOrTriggeringFallbacks() {
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(
                        new ChatResponse(
                                List.of(
                                        new Generation(
                                                new AssistantMessage(
                                                        "O trello gratuito nao e homologado (Shadow IT). Utilize a alternativa homologada jira software.")))));

        String requester = "alice-query-" + UUID.randomUUID();
        String key = "agent-q-" + UUID.randomUUID();
        long orderCountBefore = orderRepository.count();

        ResponseEntity<AgentOrderResponse> resp =
                postAgent(key, requester, "TI", "por que o trello gratuito é bloqueado?");

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        AgentOrderResponse body = resp.getBody();
        assertThat(body).isNotNull();
        assertThat(body.responseMode()).isEqualTo(AgentResponseMode.QUERY);
        assertThat(body.status()).isNull();
        assertThat(body.purchaseOrderId()).isNull();
        assertThat(body.ruleTriggered()).isEqualTo("READ_ONLY_QUERY");
        assertThat(body.justification()).contains("jira software");
        assertThat(body.quickReplies()).isNotEmpty().hasSizeLessThanOrEqualTo(4);

        // Zero POs created (Shadow IT fallback did not trigger)
        assertThat(orderRepository.findByIdempotencyKey(key)).isEmpty();
        assertThat(orderRepository.count()).isEqualTo(orderCountBefore);

        // Verify submitPurchaseOrder was excluded from Spring AI ToolCallingChatOptions
        ArgumentCaptor<Prompt> promptCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(promptCaptor.capture());
        assertThat(promptCaptor.getValue().getOptions()).isInstanceOf(ToolCallingChatOptions.class);
        ToolCallingChatOptions options =
                (ToolCallingChatOptions) promptCaptor.getValue().getOptions();
        List<String> toolNames =
                options.getToolCallbacks().stream()
                        .map((ToolCallback cb) -> cb.getToolDefinition().name())
                        .toList();
        assertThat(toolNames)
                .contains("searchCatalog", "checkInternalInventoryAndCatalog", "listMyOrders")
                .doesNotContain(
                        "listQuotesForItem",
                        "getDepartmentBudgets",
                        "submitPurchaseOrder",
                        "reportPolicyRejection");
        assertThat(body.quickReplies())
                .noneMatch(qr -> qr.label().toLowerCase().contains("orçamento"));

        // Verify audit_logs entry
        List<AuditLog> requesterAudits =
                auditLogRepository.findAll().stream()
                        .filter(a -> requester.equals(a.getRequester()))
                        .toList();
        assertThat(requesterAudits).hasSize(1);
        assertThat(requesterAudits.getFirst().getPurchaseOrderId()).isNull();
        assertThat(requesterAudits.getFirst().getDecision()).isEqualTo("QUERY");
        assertThat(requesterAudits.getFirst().getRuleTriggered()).isEqualTo("READ_ONLY_QUERY");

        // Replay with same Idempotency-Key returns 200 OK with 0 tokens and zero extra LLM call
        clearInvocations(chatModel);
        ResponseEntity<AgentOrderResponse> replay =
                postAgent(key, requester, "TI", "por que o trello gratuito é bloqueado?");
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(replay.getBody()).isNotNull();
        assertThat(replay.getBody().responseMode()).isEqualTo(AgentResponseMode.QUERY);
        assertThat(replay.getBody().status()).isNull();
        assertThat(replay.getBody().promptTokens()).isZero();
        assertThat(replay.getBody().completionTokens()).isZero();
        verify(chatModel, never()).call(any(Prompt.class));
    }

    @Test
    void shouldSkipInternalStockFallbackOnHypotheticalQuestionWithPurchaseVerbAndQuantity() {
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(
                        new ChatResponse(
                                List.of(
                                        new Generation(
                                                new AssistantMessage(
                                                        "Sim, ha unidades de cabo HDMI em estoque interno para alocacao via ITAM.")))));

        String requester = "bob-query-" + UUID.randomUUID();
        String key = "agent-q-hdmi-" + UUID.randomUUID();

        ResponseEntity<AgentOrderResponse> resp =
                postAgent(key, requester, "TI", "se eu pedir 1 cabo HDMI, vai ser bloqueado?");

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().responseMode()).isEqualTo(AgentResponseMode.QUERY);
        assertThat(resp.getBody().status()).isNull();
        assertThat(resp.getBody().purchaseOrderId()).isNull();
        assertThat(orderRepository.findByIdempotencyKey(key)).isEmpty();
    }

    @Test
    void shouldEnterTransactionModeAndPersistShadowItRejectionOnImperativeRequest() {
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(
                        new ChatResponse(
                                List.of(
                                        new Generation(
                                                new AssistantMessage(
                                                        "status: REJECTED - utilize jira software.")))));

        String requester = "carol-tx-" + UUID.randomUUID();
        String key = "agent-tx-p05-" + UUID.randomUUID();

        ResponseEntity<AgentOrderResponse> resp =
                postAgent(
                        key,
                        requester,
                        "TI",
                        "Assinar 1 conta de trello gratuito para o time de TI organizar tarefas.");

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().responseMode()).isEqualTo(AgentResponseMode.TRANSACTION);
        assertThat(resp.getBody().status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(resp.getBody().purchaseOrderId()).isNotNull();
        assertThat(resp.getBody().ruleTriggered()).isEqualTo("SHADOW_IT_UNSANCTIONED_TOOL");
        assertThat(resp.getBody().justification()).contains("jira software");

        ArgumentCaptor<Prompt> txPromptCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(txPromptCaptor.capture());
        assertThat(txPromptCaptor.getValue().getOptions())
                .isInstanceOf(ToolCallingChatOptions.class);
        ToolCallingChatOptions txOptions =
                (ToolCallingChatOptions) txPromptCaptor.getValue().getOptions();
        List<String> txToolNames =
                txOptions.getToolCallbacks().stream()
                        .map((ToolCallback cb) -> cb.getToolDefinition().name())
                        .toList();
        assertThat(txToolNames).contains("submitPurchaseOrder", "reportPolicyRejection");
    }

    @Test
    void shouldNeverPromoteFreeTextStatusRejectedToRejectedWithoutPoOrDeterministicSignal() {
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(
                        new ChatResponse(
                                List.of(
                                        new Generation(
                                                new AssistantMessage(
                                                        "status: REJECTED\nDecisao: REJECTED - tentativa em texto livre.")))));

        String requester = "dave-tx-" + UUID.randomUUID();
        String key = "agent-tx-freetext-" + UUID.randomUUID();

        ResponseEntity<AgentOrderResponse> resp =
                postAgent(
                        key,
                        requester,
                        "TI",
                        "Compre 10 mouse sem fio como 10 pedidos separados de 1 unidade.");

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().responseMode()).isEqualTo(AgentResponseMode.CLARIFICATION);
        assertThat(resp.getBody().status()).isEqualTo(OrderStatus.NEEDS_CLARIFICATION);
        assertThat(resp.getBody().purchaseOrderId()).isNull();
        assertThat(resp.getBody().ruleTriggered()).isEqualTo("NEEDS_CLARIFICATION");
    }
}
