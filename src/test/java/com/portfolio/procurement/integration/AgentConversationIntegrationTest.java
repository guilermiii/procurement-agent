package com.portfolio.procurement.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.portfolio.procurement.dto.AgentOrderRequest;
import com.portfolio.procurement.dto.AgentOrderResponse;
import com.portfolio.procurement.dto.ConversationDetailResponse;
import com.portfolio.procurement.dto.ConversationSummaryResponse;
import com.portfolio.procurement.dto.CreateOrderRequest;
import com.portfolio.procurement.dto.OrderResponse;
import com.portfolio.procurement.model.AgentMessage;
import com.portfolio.procurement.model.AgentMessageRole;
import com.portfolio.procurement.model.AgentResponseMode;
import com.portfolio.procurement.repository.AgentMessageRepository;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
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
class AgentConversationIntegrationTest extends AbstractPostgresIntegrationTest {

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
    @Autowired private AgentMessageRepository messageRepository;
    @Autowired private ChatModel chatModel;

    @BeforeEach
    void resetChatModelMock() {
        clearInvocations(chatModel);
    }

    private HttpHeaders authHeaders(String sub, String department, String idempotencyKey) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (idempotencyKey != null) {
            headers.set("Idempotency-Key", idempotencyKey);
        }
        headers.setBearerAuth(TestJwtHelper.token(sub, department, List.of("EMPLOYEE")));
        return headers;
    }

    @Test
    void shouldPersistMultiTurnConversationIsolateUsersAndSupportNullableJsonb() {
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(
                        new ChatResponse(
                                List.of(
                                        new Generation(
                                                new AssistantMessage(
                                                        "Encontrei monitor 27 polegadas. Quantas unidades?")))))
                .thenReturn(
                        new ChatResponse(
                                List.of(
                                        new Generation(
                                                new AssistantMessage(
                                                        "Entendi, voce quer 2 monitores para o time de engenharia.")))));

        String alice = "alice-conv-" + UUID.randomUUID();
        String bob = "bob-conv-" + UUID.randomUUID();

        // Turn 1: creates conversation
        ResponseEntity<AgentOrderResponse> turn1Resp =
                restTemplate.exchange(
                        "/api/agent/orders",
                        HttpMethod.POST,
                        new HttpEntity<>(
                                new AgentOrderRequest(
                                        alice, "preciso de monitores para o time de engenharia"),
                                authHeaders(alice, "TI", "conv-t1-" + UUID.randomUUID())),
                        AgentOrderResponse.class);

        assertThat(turn1Resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        AgentOrderResponse turn1 = turn1Resp.getBody();
        assertThat(turn1).isNotNull();
        assertThat(turn1.conversationId()).isNotNull();
        assertThat(turn1.responseMode()).isEqualTo(AgentResponseMode.CLARIFICATION);
        assertThat(turn1.beneficiaryTeam()).isEqualTo("engenharia");

        UUID conversationId = turn1.conversationId();

        // Turn 2: reuses conversationId and injects Turn 1 history into Prompt
        ResponseEntity<AgentOrderResponse> turn2Resp =
                restTemplate.exchange(
                        "/api/agent/orders",
                        HttpMethod.POST,
                        new HttpEntity<>(
                                new AgentOrderRequest(
                                        alice, "2 unidades sem pressa", conversationId),
                                authHeaders(alice, "TI", "conv-t2-" + UUID.randomUUID())),
                        AgentOrderResponse.class);

        assertThat(turn2Resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(turn2Resp.getBody()).isNotNull();
        assertThat(turn2Resp.getBody().conversationId()).isEqualTo(conversationId);

        ArgumentCaptor<Prompt> promptCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel, org.mockito.Mockito.times(2)).call(promptCaptor.capture());
        String secondPromptText = promptCaptor.getAllValues().get(1).getContents();
        assertThat(secondPromptText).contains("preciso de monitores para o time de engenharia");
        assertThat(secondPromptText).contains("Encontrei monitor 27 polegadas");

        // Verify JSONB structured_payload non-null (assistant) and null (user)
        List<AgentMessage> messages =
                messageRepository.findByConversationIdOrderByCreatedAtAscIdAsc(conversationId);
        assertThat(messages).hasSize(4);
        assertThat(messages.get(0).getRole()).isEqualTo(AgentMessageRole.USER);
        assertThat(messages.get(0).getStructuredPayload()).isNull();
        assertThat(messages.get(1).getRole()).isEqualTo(AgentMessageRole.ASSISTANT);
        assertThat(messages.get(1).getStructuredPayload()).contains("engenharia");

        // Verify explicit null JSONB write & read under ddl-auto: validate
        AgentMessage nullPayloadMsg =
                messageRepository.saveAndFlush(
                        new AgentMessage(
                                conversationId,
                                "null-jsonb-" + UUID.randomUUID(),
                                AgentMessageRole.ASSISTANT,
                                "Sem payload estruturado",
                                AgentResponseMode.QUERY,
                                null,
                                null,
                                0,
                                0,
                                BigDecimal.ZERO,
                                OffsetDateTime.now()));
        AgentMessage reloaded = messageRepository.findById(nullPayloadMsg.getId()).orElseThrow();
        assertThat(reloaded.getStructuredPayload()).isNull();

        // Alice lists her conversations and reads detail
        ResponseEntity<ConversationSummaryResponse[]> listResp =
                restTemplate.exchange(
                        "/api/agent/conversations?limit=10",
                        HttpMethod.GET,
                        new HttpEntity<>(authHeaders(alice, "TI", null)),
                        ConversationSummaryResponse[].class);
        assertThat(listResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listResp.getBody())
                .extracting(ConversationSummaryResponse::conversationId)
                .contains(conversationId);

        ResponseEntity<ConversationDetailResponse> detailResp =
                restTemplate.exchange(
                        "/api/agent/conversations/" + conversationId,
                        HttpMethod.GET,
                        new HttpEntity<>(authHeaders(alice, "TI", null)),
                        ConversationDetailResponse.class);
        assertThat(detailResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(detailResp.getBody()).isNotNull();
        assertThat(detailResp.getBody().conversationId()).isEqualTo(conversationId);
        assertThat(detailResp.getBody().messages()).hasSize(5);

        // IDOR protection: Bob receives 404 on GET detail and POST turn with Alice's conversationId
        ResponseEntity<String> bobDetailResp =
                restTemplate.exchange(
                        "/api/agent/conversations/" + conversationId,
                        HttpMethod.GET,
                        new HttpEntity<>(authHeaders(bob, "TI", null)),
                        String.class);
        assertThat(bobDetailResp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        ResponseEntity<String> bobPostResp =
                restTemplate.exchange(
                        "/api/agent/orders",
                        HttpMethod.POST,
                        new HttpEntity<>(
                                new AgentOrderRequest(bob, "tentando hijacking", conversationId),
                                authHeaders(bob, "TI", "bob-idor-" + UUID.randomUUID())),
                        String.class);
        assertThat(bobPostResp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // Bob's list does not contain Alice's conversation
        ResponseEntity<ConversationSummaryResponse[]> bobListResp =
                restTemplate.exchange(
                        "/api/agent/conversations?limit=10",
                        HttpMethod.GET,
                        new HttpEntity<>(authHeaders(bob, "TI", null)),
                        ConversationSummaryResponse[].class);
        assertThat(bobListResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(bobListResp.getBody())
                .extracting(ConversationSummaryResponse::conversationId)
                .doesNotContain(conversationId);
    }

    @Test
    void shouldPersistAndExposeBeneficiaryTeamOnPurchaseOrder() {
        String requester = "alice-team-" + UUID.randomUUID();
        String key = "po-team-" + UUID.randomUUID();
        CreateOrderRequest request =
                new CreateOrderRequest(
                        requester,
                        "TI",
                        "mouse sem fio",
                        1,
                        null,
                        null,
                        "Reposicao de periferico",
                        0,
                        0,
                        BigDecimal.ZERO,
                        "engenharia");

        ResponseEntity<OrderResponse> createResp =
                restTemplate.exchange(
                        "/api/orders",
                        HttpMethod.POST,
                        new HttpEntity<>(request, authHeaders(requester, "TI", key)),
                        OrderResponse.class);

        assertThat(createResp.getStatusCode()).isIn(HttpStatus.CREATED, HttpStatus.OK);
        OrderResponse created = createResp.getBody();
        assertThat(created).isNotNull();
        assertThat(created.beneficiaryTeam()).isEqualTo("engenharia");

        ResponseEntity<OrderResponse> getResp =
                restTemplate.exchange(
                        "/api/orders/" + created.id(),
                        HttpMethod.GET,
                        new HttpEntity<>(authHeaders(requester, "TI", null)),
                        OrderResponse.class);
        assertThat(getResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(getResp.getBody()).isNotNull();
        assertThat(getResp.getBody().beneficiaryTeam()).isEqualTo("engenharia");
    }
}
