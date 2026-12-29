package com.portfolio.procurement.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.portfolio.procurement.dto.AgentOrderResponse;
import com.portfolio.procurement.dto.AgentStepEvent;
import com.portfolio.procurement.dto.AgentStreamErrorEvent;
import com.portfolio.procurement.model.AgentResponseMode;
import com.portfolio.procurement.service.ConflictException;
import com.portfolio.procurement.service.ResourceNotFoundException;
import com.portfolio.procurement.service.UnprocessableEntityException;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

class AgentStepStreamingTest {

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void streamOrderReturnsEmitterAndDispatchesAsyncWithTraceContext() throws Exception {
        ProcurementAgent agent = mock(ProcurementAgent.class);
        CountDownLatch invoked = new CountDownLatch(1);
        AtomicReference<String> workerTraceId = new AtomicReference<>();
        AtomicReference<String> workerSpanId = new AtomicReference<>();

        when(agent.handleRequest(
                        anyString(),
                        anyString(),
                        anyString(),
                        anyString(),
                        any(),
                        anyBoolean(),
                        any()))
                .thenAnswer(
                        inv -> {
                            workerTraceId.set(MDC.get("traceId"));
                            workerSpanId.set(MDC.get("spanId"));
                            invoked.countDown();
                            return new AgentOrderResponse(
                                    "key-async",
                                    UUID.randomUUID(),
                                    AgentResponseMode.QUERY,
                                    null,
                                    null,
                                    null,
                                    BigDecimal.ZERO,
                                    null,
                                    "READ_ONLY_QUERY",
                                    null,
                                    "Resposta segura",
                                    List.of(),
                                    List.of(),
                                    List.of(),
                                    List.of(),
                                    5,
                                    10,
                                    new BigDecimal("0.0001"));
                        });

        MDC.put("traceId", "trace-async-1");
        MDC.put("spanId", "span-async-1");
        AgentStepStreamService service = new AgentStepStreamService(agent, Duration.ofSeconds(10));

        SseEmitter emitter =
                service.streamOrder("key-async", "alice", "TI", "qual meu orcamento?", null, false);

        assertThat(emitter).isNotNull();
        assertThat(invoked.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(workerTraceId.get()).isEqualTo("trace-async-1");
        assertThat(workerSpanId.get()).isEqualTo("span-async-1");
    }

    @Test
    void streamsStepAndResultEventsWithPropagatedAndRestoredMdc() throws Exception {
        ProcurementAgent agent = mock(ProcurementAgent.class);
        AgentOrderResponse expectedResponse =
                new AgentOrderResponse(
                        "key-1",
                        UUID.randomUUID(),
                        AgentResponseMode.QUERY,
                        null,
                        null,
                        null,
                        BigDecimal.ZERO,
                        null,
                        "READ_ONLY_QUERY",
                        null,
                        "Resposta segura",
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        10,
                        20,
                        new BigDecimal("0.0001"));

        AtomicReference<String> workerTraceId = new AtomicReference<>();
        AtomicReference<String> workerSpanId = new AtomicReference<>();
        when(agent.handleRequest(
                        anyString(),
                        anyString(),
                        anyString(),
                        anyString(),
                        any(),
                        anyBoolean(),
                        any()))
                .thenAnswer(
                        inv -> {
                            workerTraceId.set(MDC.get("traceId"));
                            workerSpanId.set(MDC.get("spanId"));
                            AgentStepListener listener = inv.getArgument(6);
                            listener.onStep(
                                    "CLASSIFYING_INTENT",
                                    "Analisando intenção da solicitação...",
                                    "IN_PROGRESS");
                            listener.onStep("COMPLETED", "Processamento concluído.", "COMPLETED");
                            return expectedResponse;
                        });

        List<AgentStepEvent> capturedSteps = new ArrayList<>();
        AtomicReference<AgentOrderResponse> capturedResult = new AtomicReference<>();
        CountDownLatch completed = new CountDownLatch(1);
        AgentStepStreamService service = new AgentStepStreamService(agent, Duration.ofSeconds(10));

        MDC.put("traceId", "outer-trace");
        MDC.put("spanId", "outer-span");

        service.executeStream(
                "key-1",
                "alice",
                "TI",
                "qual meu orcamento?",
                null,
                false,
                new AgentStepStreamService.StreamSink() {
                    @Override
                    public void sendStep(AgentStepEvent event) {
                        capturedSteps.add(event);
                    }

                    @Override
                    public void sendResult(AgentOrderResponse response) {
                        capturedResult.set(response);
                    }

                    @Override
                    public void sendError(AgentStreamErrorEvent error) {
                        throw new AssertionError("Unexpected error event: " + error);
                    }

                    @Override
                    public void complete() {
                        completed.countDown();
                    }
                },
                "trace-abc-123",
                "span-xyz-789",
                new AtomicBoolean(false));

        assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(workerTraceId.get()).isEqualTo("trace-abc-123");
        assertThat(workerSpanId.get()).isEqualTo("span-xyz-789");
        assertThat(MDC.get("traceId")).isEqualTo("outer-trace");
        assertThat(MDC.get("spanId")).isEqualTo("outer-span");
        assertThat(capturedSteps).hasSize(2);
        assertThat(capturedSteps.get(0).step()).isEqualTo("CLASSIFYING_INTENT");
        assertThat(capturedSteps.get(0).traceId()).isEqualTo("trace-abc-123");
        assertThat(capturedSteps.get(0).spanId()).isEqualTo("span-xyz-789");
        assertThat(capturedSteps.get(1).step()).isEqualTo("COMPLETED");
        assertThat(capturedResult.get()).isEqualTo(expectedResponse);
    }

    @Test
    void mapsKnownAndUnexpectedExceptionsToSafeErrorEventsWithoutLeakingInternals() {
        assertThat(
                        AgentStepStreamService.toErrorEvent(
                                        new ConflictException("Conflito de idempotência"),
                                        "t1",
                                        "s1")
                                .status())
                .isEqualTo(409);
        assertThat(
                        AgentStepStreamService.toErrorEvent(
                                        new ResourceNotFoundException("Nao encontrado"), "t1", "s1")
                                .status())
                .isEqualTo(404);
        assertThat(
                        AgentStepStreamService.toErrorEvent(
                                        new UnprocessableEntityException(
                                                "BUDGET_EXCEEDED", "Sem saldo"),
                                        "t1",
                                        "s1")
                                .status())
                .isEqualTo(422);
        assertThat(
                        AgentStepStreamService.toErrorEvent(
                                        new IllegalArgumentException("Parametro invalido"),
                                        "t1",
                                        "s1")
                                .status())
                .isEqualTo(400);

        AgentStreamErrorEvent internalError =
                AgentStepStreamService.toErrorEvent(
                        new RuntimeException("SELECT * FROM secrets password=123"), "t1", "s1");
        assertThat(internalError.status()).isEqualTo(500);
        assertThat(internalError.error()).isEqualTo("INTERNAL_ERROR");
        assertThat(internalError.message()).doesNotContain("SELECT").doesNotContain("password");
        assertThat(internalError.traceId()).isEqualTo("t1");
        assertThat(internalError.spanId()).isEqualTo("s1");
    }

    @Test
    void doesNotThrowOrEmitWhenStreamIsAlreadyClosedOrAborted() {
        ProcurementAgent agent = mock(ProcurementAgent.class);
        AgentStepStreamService service = new AgentStepStreamService(agent, Duration.ofSeconds(10));
        AtomicBoolean closed = new AtomicBoolean(true);
        AtomicBoolean anySent = new AtomicBoolean(false);

        AgentStepStreamService.StreamSink sink =
                new AgentStepStreamService.StreamSink() {
                    @Override
                    public void sendStep(AgentStepEvent event) {
                        anySent.set(true);
                    }

                    @Override
                    public void sendResult(AgentOrderResponse response) {
                        anySent.set(true);
                    }

                    @Override
                    public void sendError(AgentStreamErrorEvent error) {
                        anySent.set(true);
                    }

                    @Override
                    public void complete() {
                        anySent.set(true);
                    }
                };

        assertThatCode(
                        () ->
                                service.executeStream(
                                        "key-abort",
                                        "alice",
                                        "TI",
                                        "mensagem",
                                        null,
                                        false,
                                        sink,
                                        "t1",
                                        "s1",
                                        closed))
                .doesNotThrowAnyException();
        assertThat(anySent.get()).isFalse();
    }
}
