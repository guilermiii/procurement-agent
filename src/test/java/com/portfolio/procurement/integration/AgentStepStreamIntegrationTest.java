package com.portfolio.procurement.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.procurement.dto.AgentOrderRequest;
import com.portfolio.procurement.repository.PurchaseOrderRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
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
class AgentStepStreamIntegrationTest extends AbstractPostgresIntegrationTest {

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
    @Autowired private ObjectMapper objectMapper;
    @Autowired private PurchaseOrderRepository orderRepository;
    @Autowired private ChatModel chatModel;

    @BeforeEach
    void resetChatModelMock() {
        clearInvocations(chatModel);
    }

    private record ParsedSseEvent(String name, String data) {}

    private List<ParsedSseEvent> parseSseBody(String rawBody) {
        List<ParsedSseEvent> events = new ArrayList<>();
        if (rawBody == null || rawBody.isBlank()) {
            return events;
        }
        String[] blocks = rawBody.split("\\n\\n+");
        for (String block : blocks) {
            String eventName = null;
            StringBuilder data = new StringBuilder();
            for (String line : block.split("\\r?\\n")) {
                if (line.startsWith("event:")) {
                    eventName = line.substring("event:".length()).trim();
                } else if (line.startsWith("data:")) {
                    if (!data.isEmpty()) {
                        data.append('\n');
                    }
                    data.append(line.substring("data:".length()).trim());
                }
            }
            if (eventName != null && !data.isEmpty()) {
                events.add(new ParsedSseEvent(eventName, data.toString()));
            }
        }
        return events;
    }

    private HttpHeaders streamHeaders(String idempotencyKey, String requester, String department) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(List.of(MediaType.TEXT_EVENT_STREAM));
        headers.set("Idempotency-Key", idempotencyKey);
        headers.setBearerAuth(TestJwtHelper.token(requester, department, List.of("EMPLOYEE")));
        return headers;
    }

    @Test
    void streamEndpointReturns401WithoutBearerToken() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(List.of(MediaType.TEXT_EVENT_STREAM));
        headers.set("Idempotency-Key", "unauth-stream-" + UUID.randomUUID());

        ResponseEntity<String> response =
                restTemplate.exchange(
                        "/api/agent/orders/stream",
                        HttpMethod.POST,
                        new HttpEntity<>(
                                new AgentOrderRequest("anon", "qual meu orcamento?"), headers),
                        String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void streamEndpointEmitsStructuredStepsAndResultWithoutLeakingSensitiveData() throws Exception {
        String userMessage = "qual meu orcamento disponivel segredo-XYZ-999?";
        String requester = "stream-user-" + UUID.randomUUID().toString().substring(0, 8);
        String idempKey = "stream-ok-" + UUID.randomUUID();
        long initialOrders = orderRepository.count();

        when(chatModel.call(any(Prompt.class)))
                .thenReturn(
                        new ChatResponse(
                                List.of(
                                        new Generation(
                                                new AssistantMessage(
                                                        "Você tem saldo disponível em TI.")))));

        ResponseEntity<String> response =
                restTemplate.exchange(
                        "/api/agent/orders/stream",
                        HttpMethod.POST,
                        new HttpEntity<>(
                                new AgentOrderRequest(requester, userMessage),
                                streamHeaders(idempKey, requester, "TI")),
                        String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getContentType())
                .isNotNull()
                .satisfies(
                        ct ->
                                assertThat(ct.isCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                                        .isTrue());
        assertThat(response.getHeaders().getCacheControl()).contains("no-cache");
        assertThat(response.getHeaders().getFirst("X-Accel-Buffering")).isEqualTo("no");

        List<ParsedSseEvent> events = parseSseBody(response.getBody());
        List<ParsedSseEvent> stepEvents =
                events.stream().filter(e -> "step".equals(e.name())).toList();
        List<ParsedSseEvent> resultEvents =
                events.stream().filter(e -> "result".equals(e.name())).toList();

        assertThat(stepEvents).isNotEmpty();
        assertThat(stepEvents)
                .anySatisfy(
                        e -> {
                            JsonNode node = objectMapper.readTree(e.data());
                            assertThat(node.get("step").asText()).isEqualTo("CLASSIFYING_INTENT");
                            assertThat(node.get("label").asText()).isNotBlank();
                            assertThat(node.get("status").asText()).isNotBlank();
                            assertThat(node.has("timestamp")).isTrue();
                            assertThat(node.has("traceId")).isTrue();
                            assertThat(node.has("spanId")).isTrue();
                        });
        assertThat(stepEvents)
                .allSatisfy(
                        e -> {
                            assertThat(e.data()).doesNotContain("segredo-XYZ-999");
                            assertThat(e.data()).doesNotContain("Bearer ");
                        });

        assertThat(resultEvents).hasSize(1);
        JsonNode resultJson = objectMapper.readTree(resultEvents.getFirst().data());
        assertThat(resultJson.get("responseMode").asText()).isEqualTo("QUERY");
        assertThat(resultJson.get("idempotencyKey").asText()).isEqualTo(idempKey);
        assertThat(orderRepository.count()).isEqualTo(initialOrders);
    }

    @Test
    void streamEndpointPreservesIdempotencyAndEmitsConflictErrorOnDivergentPayload()
            throws Exception {
        String requester = "stream-idemp-" + UUID.randomUUID().toString().substring(0, 8);
        String idempKey = "stream-idemp-" + UUID.randomUUID();

        when(chatModel.call(any(Prompt.class)))
                .thenReturn(
                        new ChatResponse(
                                List.of(
                                        new Generation(
                                                new AssistantMessage("Resposta inicial.")))));

        // First call executes LLM once
        ResponseEntity<String> first =
                restTemplate.exchange(
                        "/api/agent/orders/stream",
                        HttpMethod.POST,
                        new HttpEntity<>(
                                new AgentOrderRequest(requester, "qual meu orcamento?"),
                                streamHeaders(idempKey, requester, "TI")),
                        String.class);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(chatModel, times(1)).call(any(Prompt.class));

        // Second call with same key & payload replays without invoking LLM again
        ResponseEntity<String> replay =
                restTemplate.exchange(
                        "/api/agent/orders/stream",
                        HttpMethod.POST,
                        new HttpEntity<>(
                                new AgentOrderRequest(requester, "qual meu orcamento?"),
                                streamHeaders(idempKey, requester, "TI")),
                        String.class);
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(chatModel, times(1)).call(any(Prompt.class));
        List<ParsedSseEvent> replayEvents = parseSseBody(replay.getBody());
        assertThat(replayEvents)
                .anySatisfy(
                        e -> {
                            assertThat(e.name()).isEqualTo("step");
                            assertThat(e.data()).contains("REPLAYING_RESPONSE");
                        });
        assertThat(replayEvents.stream().filter(e -> "result".equals(e.name())).count())
                .isEqualTo(1);

        // Third call with same key & divergent payload emits error event with 409
        ResponseEntity<String> conflict =
                restTemplate.exchange(
                        "/api/agent/orders/stream",
                        HttpMethod.POST,
                        new HttpEntity<>(
                                new AgentOrderRequest(requester, "outra mensagem diferente"),
                                streamHeaders(idempKey, requester, "TI")),
                        String.class);
        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<ParsedSseEvent> conflictEvents = parseSseBody(conflict.getBody());
        List<ParsedSseEvent> errorEvents =
                conflictEvents.stream().filter(e -> "error".equals(e.name())).toList();
        assertThat(errorEvents).hasSize(1);
        JsonNode errJson = objectMapper.readTree(errorEvents.getFirst().data());
        assertThat(errJson.get("status").asInt()).isEqualTo(409);
        assertThat(errJson.get("error").asText()).isEqualTo("CONFLICT");
    }
}
