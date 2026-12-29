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
import com.portfolio.procurement.model.AgentConversation;
import com.portfolio.procurement.model.AgentConversationStatus;
import com.portfolio.procurement.model.AgentMessage;
import com.portfolio.procurement.model.AgentMessageRole;
import com.portfolio.procurement.model.AgentResponseMode;
import com.portfolio.procurement.model.IdempotencyKeyRecord;
import com.portfolio.procurement.repository.AgentConversationRepository;
import com.portfolio.procurement.repository.AgentMessageRepository;
import com.portfolio.procurement.repository.AuditLogRepository;
import com.portfolio.procurement.repository.IdempotencyKeyRepository;
import com.portfolio.procurement.service.ConversationExpirationJob;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
    @Autowired private AgentConversationRepository conversationRepository;
    @Autowired private AgentMessageRepository messageRepository;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private IdempotencyKeyRepository idempotencyKeyRepository;
    @Autowired private ConversationExpirationJob conversationExpirationJob;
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

    @Test
    void shouldHandleConcurrentIdenticalRequestsWithout25P02OrOrphanConversation()
            throws Exception {
        CountDownLatch bothInLlm = new CountDownLatch(2);
        when(chatModel.call(any(Prompt.class)))
                .thenAnswer(
                        inv -> {
                            bothInLlm.countDown();
                            bothInLlm.await(5, TimeUnit.SECONDS);
                            return new ChatResponse(
                                    List.of(
                                            new Generation(
                                                    new AssistantMessage(
                                                            "Qual item voce deseja comprar?"))));
                        });

        String alice = "alice-race-" + UUID.randomUUID();
        String key = "race-key-" + UUID.randomUUID();

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<ResponseEntity<AgentOrderResponse>> f1 =
                    pool.submit(
                            () ->
                                    restTemplate.exchange(
                                            "/api/agent/orders",
                                            HttpMethod.POST,
                                            new HttpEntity<>(
                                                    new AgentOrderRequest(
                                                            alice, "preciso de periferico"),
                                                    authHeaders(alice, "TI", key)),
                                            AgentOrderResponse.class));
            Future<ResponseEntity<AgentOrderResponse>> f2 =
                    pool.submit(
                            () ->
                                    restTemplate.exchange(
                                            "/api/agent/orders",
                                            HttpMethod.POST,
                                            new HttpEntity<>(
                                                    new AgentOrderRequest(
                                                            alice, "preciso de periferico"),
                                                    authHeaders(alice, "TI", key)),
                                            AgentOrderResponse.class));

            ResponseEntity<AgentOrderResponse> r1 = f1.get(15, TimeUnit.SECONDS);
            ResponseEntity<AgentOrderResponse> r2 = f2.get(15, TimeUnit.SECONDS);

            assertThat(r1.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(r2.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(r1.getBody()).isNotNull();
            assertThat(r2.getBody()).isNotNull();
            assertThat(r1.getBody().conversationId())
                    .isNotNull()
                    .isEqualTo(r2.getBody().conversationId());

            List<AgentConversation> aliceConvs =
                    conversationRepository.findByOwnerSubNormalizedOrderByUpdatedAtDesc(
                            alice, org.springframework.data.domain.PageRequest.of(0, 10));
            assertThat(aliceConvs).hasSize(1);

            List<AgentMessage> messages =
                    messageRepository.findByConversationIdOrderByCreatedAtAscIdAsc(
                            r1.getBody().conversationId());
            assertThat(messages).hasSize(2);
        }
    }

    @Test
    void
            shouldReplayTransactionTurnPreservingConversationIdAndCardsAndConflictOnConversationMismatch() {
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(
                        new ChatResponse(
                                List.of(
                                        new Generation(
                                                new AssistantMessage(
                                                        "STATUS: REJECTED - solicitacao recusada.")))));

        String alice = "alice-tx-replay-" + UUID.randomUUID();
        String key = "tx-replay-" + UUID.randomUUID();
        String message = "preciso de mouse sem fio para o time de plataforma";

        ResponseEntity<AgentOrderResponse> firstResp =
                restTemplate.exchange(
                        "/api/agent/orders",
                        HttpMethod.POST,
                        new HttpEntity<>(
                                new AgentOrderRequest(alice, message),
                                authHeaders(alice, "TI", key)),
                        AgentOrderResponse.class);

        assertThat(firstResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        AgentOrderResponse first = firstResp.getBody();
        assertThat(first).isNotNull();
        assertThat(first.conversationId()).isNotNull();
        assertThat(first.responseMode()).isEqualTo(AgentResponseMode.TRANSACTION);
        assertThat(first.quickReplies()).isNotEmpty();

        // Replay with exact same payload (conversationId = null)
        ResponseEntity<AgentOrderResponse> replayResp =
                restTemplate.exchange(
                        "/api/agent/orders",
                        HttpMethod.POST,
                        new HttpEntity<>(
                                new AgentOrderRequest(alice, message),
                                authHeaders(alice, "TI", key)),
                        AgentOrderResponse.class);

        assertThat(replayResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        AgentOrderResponse replay = replayResp.getBody();
        assertThat(replay).isNotNull();
        assertThat(replay.conversationId()).isEqualTo(first.conversationId());
        assertThat(replay.responseMode()).isEqualTo(AgentResponseMode.TRANSACTION);
        assertThat(replay.beneficiaryTeam()).isEqualTo(first.beneficiaryTeam());
        assertThat(replay.quickReplies()).isEqualTo(first.quickReplies());
        assertThat(replay.promptTokens()).isZero();
        assertThat(replay.completionTokens()).isZero();
        assertThat(replay.estimatedCostUsd()).isEqualByComparingTo(BigDecimal.ZERO);

        // Same Idempotency-Key with a DIFFERENT conversationId -> 409 Conflict
        ResponseEntity<String> mismatchResp =
                restTemplate.exchange(
                        "/api/agent/orders",
                        HttpMethod.POST,
                        new HttpEntity<>(
                                new AgentOrderRequest(alice, message, first.conversationId()),
                                authHeaders(alice, "TI", key)),
                        String.class);
        assertThat(mismatchResp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void shouldReturn409WhenTwoDistinctTurnsRunSimultaneouslyOnSameConversation() throws Exception {
        String alice = "alice-lock-" + UUID.randomUUID();
        UUID convId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        conversationRepository.saveAndFlush(
                new AgentConversation(
                        convId,
                        alice,
                        "TI",
                        AgentConversationStatus.ACTIVE,
                        now.plusDays(30),
                        now));

        CountDownLatch enteredLlm = new CountDownLatch(1);
        CountDownLatch releaseLlm = new CountDownLatch(1);
        when(chatModel.call(any(Prompt.class)))
                .thenAnswer(
                        inv -> {
                            enteredLlm.countDown();
                            releaseLlm.await(5, TimeUnit.SECONDS);
                            return new ChatResponse(
                                    List.of(
                                            new Generation(
                                                    new AssistantMessage("Resposta do turno 1"))));
                        });

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<ResponseEntity<String>> firstTurn =
                    pool.submit(
                            () ->
                                    restTemplate.exchange(
                                            "/api/agent/orders",
                                            HttpMethod.POST,
                                            new HttpEntity<>(
                                                    new AgentOrderRequest(
                                                            alice, "primeiro turno", convId),
                                                    authHeaders(
                                                            alice,
                                                            "TI",
                                                            "lock-t1-" + UUID.randomUUID())),
                                            String.class));

            assertThat(enteredLlm.await(5, TimeUnit.SECONDS)).isTrue();

            ResponseEntity<String> secondTurn =
                    restTemplate.exchange(
                            "/api/agent/orders",
                            HttpMethod.POST,
                            new HttpEntity<>(
                                    new AgentOrderRequest(alice, "segundo turno", convId),
                                    authHeaders(alice, "TI", "lock-t2-" + UUID.randomUUID())),
                            String.class);

            releaseLlm.countDown();
            ResponseEntity<String> firstResult = firstTurn.get(15, TimeUnit.SECONDS);

            assertThat(firstResult.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(secondTurn.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(secondTurn.getBody()).contains("CONVERSATION_TURN_IN_PROGRESS");
        }
    }

    @Test
    void shouldExpireOverdueConversationsAndRespectGracePeriodAndActiveIdempotencyKeys() {
        String owner = "alice-lgpd-" + UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        // 1. Overdue ACTIVE -> should become EXPIRED, NOT purged yet
        UUID overdueActiveId = UUID.randomUUID();
        conversationRepository.saveAndFlush(
                new AgentConversation(
                        overdueActiveId,
                        owner,
                        "TI",
                        AgentConversationStatus.ACTIVE,
                        now.minusMinutes(5),
                        now.minusDays(31)));

        // 2. EXPIRED past grace period WITHOUT active idempotency key -> should be purged
        UUID purgeableId = UUID.randomUUID();
        conversationRepository.saveAndFlush(
                new AgentConversation(
                        purgeableId,
                        owner,
                        "TI",
                        AgentConversationStatus.EXPIRED,
                        now.minusDays(10),
                        now.minusDays(40)));
        messageRepository.saveAndFlush(
                new AgentMessage(
                        purgeableId,
                        "no-idem-key-" + UUID.randomUUID(),
                        AgentMessageRole.USER,
                        "mensagem antiga",
                        null,
                        null,
                        null,
                        0,
                        0,
                        BigDecimal.ZERO,
                        now.minusDays(40)));

        // 3. EXPIRED past grace period WITH active idempotency key -> must NOT be purged
        UUID retainedId = UUID.randomUUID();
        String activeKey = "retained-idem-" + UUID.randomUUID();
        conversationRepository.saveAndFlush(
                new AgentConversation(
                        retainedId,
                        owner,
                        "TI",
                        AgentConversationStatus.EXPIRED,
                        now.minusDays(10),
                        now.minusDays(40)));
        idempotencyKeyRepository.saveAndFlush(
                new IdempotencyKeyRecord(activeKey, "a".repeat(64), null, 200));
        messageRepository.saveAndFlush(
                new AgentMessage(
                        retainedId,
                        activeKey,
                        AgentMessageRole.USER,
                        "mensagem retida por idempotencia",
                        null,
                        null,
                        null,
                        0,
                        0,
                        BigDecimal.ZERO,
                        now.minusDays(40)));

        conversationExpirationJob.expireAndPurgeConversations();

        assertThat(conversationRepository.findById(overdueActiveId))
                .isPresent()
                .get()
                .extracting(AgentConversation::getStatus)
                .isEqualTo(AgentConversationStatus.EXPIRED);
        assertThat(conversationRepository.findById(purgeableId)).isEmpty();
        assertThat(conversationRepository.findById(retainedId)).isPresent();

        // Posting a new turn to the expired conversation returns 409 CONVERSATION_EXPIRED
        ResponseEntity<String> expiredTurnResp =
                restTemplate.exchange(
                        "/api/agent/orders",
                        HttpMethod.POST,
                        new HttpEntity<>(
                                new AgentOrderRequest(owner, "tentando continuar", overdueActiveId),
                                authHeaders(owner, "TI", "exp-turn-" + UUID.randomUUID())),
                        String.class);
        assertThat(expiredTurnResp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(expiredTurnResp.getBody()).contains("CONVERSATION_EXPIRED");
    }

    @Test
    void shouldReplayPersistedPurchaseOrderTransactionPreservingPayloadAndConversationId() {
        String alice = "alice-po-replay-" + UUID.randomUUID();
        String key = "po-replay-" + UUID.randomUUID();
        String message = "comprar 1 mouse sem fio para o departamento de RH";

        ResponseEntity<AgentOrderResponse> firstResp =
                restTemplate.exchange(
                        "/api/agent/orders",
                        HttpMethod.POST,
                        new HttpEntity<>(
                                new AgentOrderRequest(alice, message),
                                authHeaders(alice, "TI", key)),
                        AgentOrderResponse.class);

        assertThat(firstResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        AgentOrderResponse first = firstResp.getBody();
        assertThat(first).isNotNull();
        assertThat(first.purchaseOrderId()).isNotNull();
        assertThat(first.conversationId()).isNotNull();
        assertThat(first.responseMode()).isEqualTo(AgentResponseMode.TRANSACTION);
        assertThat(first.quickReplies()).isNotEmpty();

        IdempotencyKeyRecord savedIdempotency =
                idempotencyKeyRepository.findById(key).orElseThrow();
        assertThat(savedIdempotency.getPurchaseOrderId()).isEqualTo(first.purchaseOrderId());
        assertThat(savedIdempotency.getResponsePayload())
                .isNotNull()
                .contains(first.conversationId().toString());

        ResponseEntity<AgentOrderResponse> replayResp =
                restTemplate.exchange(
                        "/api/agent/orders",
                        HttpMethod.POST,
                        new HttpEntity<>(
                                new AgentOrderRequest(alice, message),
                                authHeaders(alice, "TI", key)),
                        AgentOrderResponse.class);

        assertThat(replayResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        AgentOrderResponse replay = replayResp.getBody();
        assertThat(replay).isNotNull();
        assertThat(replay.purchaseOrderId()).isEqualTo(first.purchaseOrderId());
        assertThat(replay.conversationId()).isEqualTo(first.conversationId());
        assertThat(replay.responseMode()).isEqualTo(AgentResponseMode.TRANSACTION);
        assertThat(replay.quickReplies()).isEqualTo(first.quickReplies());
        assertThat(replay.promptTokens()).isZero();
        assertThat(replay.completionTokens()).isZero();
        assertThat(replay.estimatedCostUsd()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void shouldReturn409ConversationExpiredWhenConversationExpiresMidTurn() throws Exception {
        String alice = "alice-exp-mid-" + UUID.randomUUID();
        UUID convId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        conversationRepository.saveAndFlush(
                new AgentConversation(
                        convId,
                        alice,
                        "TI",
                        AgentConversationStatus.ACTIVE,
                        now.plusMinutes(5),
                        now));

        CountDownLatch enteredLlm = new CountDownLatch(1);
        CountDownLatch expiredInDb = new CountDownLatch(1);
        when(chatModel.call(any(Prompt.class)))
                .thenAnswer(
                        inv -> {
                            enteredLlm.countDown();
                            expiredInDb.await(5, TimeUnit.SECONDS);
                            return new ChatResponse(
                                    List.of(
                                            new Generation(
                                                    new AssistantMessage("Resposta tardia"))));
                        });

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<ResponseEntity<String>> turnFuture =
                    pool.submit(
                            () ->
                                    restTemplate.exchange(
                                            "/api/agent/orders",
                                            HttpMethod.POST,
                                            new HttpEntity<>(
                                                    new AgentOrderRequest(
                                                            alice, "turno em andamento", convId),
                                                    authHeaders(
                                                            alice,
                                                            "TI",
                                                            "mid-exp-" + UUID.randomUUID())),
                                            String.class));

            assertThat(enteredLlm.await(5, TimeUnit.SECONDS)).isTrue();

            AgentConversation conv = conversationRepository.findById(convId).orElseThrow();
            conv.markStatus(AgentConversationStatus.EXPIRED, OffsetDateTime.now(ZoneOffset.UTC));
            conversationRepository.saveAndFlush(conv);
            expiredInDb.countDown();

            ResponseEntity<String> result = turnFuture.get(15, TimeUnit.SECONDS);
            assertThat(result.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(result.getBody()).contains("CONVERSATION_EXPIRED");
            assertThat(messageRepository.findByConversationIdOrderByCreatedAtAscIdAsc(convId))
                    .isEmpty();
        }
    }

    @Test
    void shouldPaginateConversationsListDeleteOwnedBlockIdorAndPreserveAuditLogs() {
        String alice = "alice-lgpd-" + UUID.randomUUID();
        String bob = "bob-lgpd-" + UUID.randomUUID();
        OffsetDateTime base = OffsetDateTime.now(ZoneOffset.UTC).minusHours(3);

        UUID conv1 = UUID.randomUUID();
        UUID conv2 = UUID.randomUUID();
        UUID conv3 = UUID.randomUUID();
        conversationRepository.saveAndFlush(
                new AgentConversation(
                        conv1,
                        alice,
                        "TI",
                        AgentConversationStatus.ACTIVE,
                        base.plusDays(30),
                        base));
        conversationRepository.saveAndFlush(
                new AgentConversation(
                        conv2,
                        alice,
                        "TI",
                        AgentConversationStatus.ACTIVE,
                        base.plusDays(30),
                        base.plusMinutes(10)));
        conversationRepository.saveAndFlush(
                new AgentConversation(
                        conv3,
                        alice,
                        "TI",
                        AgentConversationStatus.EXPIRED,
                        base.minusMinutes(5),
                        base.plusMinutes(20)));

        String msgKey = "lgpd-msg-" + UUID.randomUUID();
        messageRepository.saveAndFlush(
                new AgentMessage(
                        conv1,
                        msgKey,
                        AgentMessageRole.USER,
                        "Mensagem da conversa 1",
                        null,
                        null,
                        null,
                        0,
                        0,
                        BigDecimal.ZERO,
                        base));
        idempotencyKeyRepository.saveAndFlush(
                new IdempotencyKeyRecord(
                        msgKey,
                        "hash-lgpd-" + UUID.randomUUID(),
                        null,
                        200,
                        "{\"conversationId\":\""
                                + conv1
                                + "\",\"justification\":\"Dados pessoais da conversa\"}"));

        // Ensure an audit_log entry exists before deletion and remains immutable afterwards
        long auditCountBefore = auditLogRepository.count();
        com.portfolio.procurement.model.AuditLog audit =
                new com.portfolio.procurement.model.AuditLog(
                        null,
                        alice,
                        null,
                        "AGENT_TELEMETRY",
                        "POLICY_CHECK",
                        "Registro fiscal imutavel",
                        10,
                        5,
                        new BigDecimal("0.000100"));
        audit = auditLogRepository.saveAndFlush(audit);

        // Paginated listing: page 0 returns 2 items, page 1 returns 1 distinct item
        ResponseEntity<ConversationSummaryResponse[]> page0Resp =
                restTemplate.exchange(
                        "/api/agent/conversations?limit=2&page=0",
                        HttpMethod.GET,
                        new HttpEntity<>(authHeaders(alice, "TI", null)),
                        ConversationSummaryResponse[].class);
        assertThat(page0Resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(page0Resp.getBody()).hasSize(2);

        ResponseEntity<ConversationSummaryResponse[]> page1Resp =
                restTemplate.exchange(
                        "/api/agent/conversations?limit=2&page=1",
                        HttpMethod.GET,
                        new HttpEntity<>(authHeaders(alice, "TI", null)),
                        ConversationSummaryResponse[].class);
        assertThat(page1Resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(page1Resp.getBody()).hasSize(1);
        assertThat(page0Resp.getBody())
                .extracting(ConversationSummaryResponse::conversationId)
                .doesNotContain(page1Resp.getBody()[0].conversationId());

        // Anti-IDOR: Bob cannot delete Alice's conversation (404)
        ResponseEntity<String> bobDeleteResp =
                restTemplate.exchange(
                        "/api/agent/conversations/" + conv1,
                        HttpMethod.DELETE,
                        new HttpEntity<>(authHeaders(bob, "TI", null)),
                        String.class);
        assertThat(bobDeleteResp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(conversationRepository.findById(conv1)).isPresent();

        // Owner deletes active conversation -> 204, messages cascaded, idempotency payload
        // scrubbed, audit_logs preserved
        ResponseEntity<Void> aliceDeleteResp =
                restTemplate.exchange(
                        "/api/agent/conversations/" + conv1,
                        HttpMethod.DELETE,
                        new HttpEntity<>(authHeaders(alice, "TI", null)),
                        Void.class);
        assertThat(aliceDeleteResp.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(conversationRepository.findById(conv1)).isEmpty();
        assertThat(messageRepository.findByConversationIdOrderByCreatedAtAscIdAsc(conv1)).isEmpty();
        assertThat(idempotencyKeyRepository.findById(msgKey))
                .isPresent()
                .get()
                .extracting(IdempotencyKeyRecord::getResponsePayload)
                .isNull();
        assertThat(auditLogRepository.findById(audit.getId())).isPresent();
        assertThat(auditLogRepository.count()).isGreaterThanOrEqualTo(auditCountBefore + 1);

        // Subsequent GET returns 404
        ResponseEntity<String> getAfterDeleteResp =
                restTemplate.exchange(
                        "/api/agent/conversations/" + conv1,
                        HttpMethod.GET,
                        new HttpEntity<>(authHeaders(alice, "TI", null)),
                        String.class);
        assertThat(getAfterDeleteResp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // Owner can also voluntarily delete an expired conversation
        ResponseEntity<Void> aliceDeleteExpiredResp =
                restTemplate.exchange(
                        "/api/agent/conversations/" + conv3,
                        HttpMethod.DELETE,
                        new HttpEntity<>(authHeaders(alice, "TI", null)),
                        Void.class);
        assertThat(aliceDeleteExpiredResp.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(conversationRepository.findById(conv3)).isEmpty();
    }
}
