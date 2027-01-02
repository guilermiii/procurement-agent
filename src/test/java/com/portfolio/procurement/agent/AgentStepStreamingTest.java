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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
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
                        any(),
                        anyBoolean()))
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
                        any(),
                        anyBoolean()))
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
        AgentStreamErrorEvent conflict =
                AgentStepStreamService.toErrorEvent(
                        new ConflictException("Conflito de idempotência", "CONVERSATION_EXPIRED"),
                        "t1",
                        "s1");
        assertThat(conflict.status()).isEqualTo(409);
        assertThat(conflict.error()).isEqualTo("CONFLICT");
        assertThat(conflict.ruleTriggered()).isEqualTo("CONVERSATION_EXPIRED");

        assertThat(
                        AgentStepStreamService.toErrorEvent(
                                        new ResourceNotFoundException("Nao encontrado"), "t1", "s1")
                                .status())
                .isEqualTo(404);

        AgentStreamErrorEvent unprocessable =
                AgentStepStreamService.toErrorEvent(
                        new UnprocessableEntityException("BUDGET_EXCEEDED", "Sem saldo"),
                        "t1",
                        "s1");
        assertThat(unprocessable.status()).isEqualTo(422);
        assertThat(unprocessable.error()).isEqualTo("UNPROCESSABLE_ENTITY");
        assertThat(unprocessable.ruleTriggered()).isEqualTo("BUDGET_EXCEEDED");

        AgentStreamErrorEvent forbidden =
                AgentStepStreamService.toErrorEvent(
                        new AccessDeniedException("role=ADMIN required"), "t1", "s1");
        assertThat(forbidden.status()).isEqualTo(403);
        assertThat(forbidden.error()).isEqualTo("FORBIDDEN");
        assertThat(forbidden.ruleTriggered()).isNull();
        assertThat(forbidden.message()).doesNotContain("role=ADMIN");

        AgentStreamErrorEvent dataIntegrity =
                AgentStepStreamService.toErrorEvent(
                        new DataIntegrityViolationException(
                                "ERROR: duplicate key value violates unique constraint uq_secret_col"),
                        "t1",
                        "s1");
        assertThat(dataIntegrity.status()).isEqualTo(409);
        assertThat(dataIntegrity.error()).isEqualTo("CONFLICT");
        assertThat(dataIntegrity.ruleTriggered()).isNull();
        assertThat(dataIntegrity.message())
                .doesNotContain("duplicate key")
                .doesNotContain("uq_secret_col");

        AgentStreamErrorEvent badRequest =
                AgentStepStreamService.toErrorEvent(
                        new IllegalArgumentException(
                                "Invalid enum value com.portfolio.internal.SecretEnum"),
                        "t1",
                        "s1");
        assertThat(badRequest.status()).isEqualTo(400);
        assertThat(badRequest.error()).isEqualTo("BAD_REQUEST");
        assertThat(badRequest.message()).doesNotContain("SecretEnum");

        AgentStreamErrorEvent internalError =
                AgentStepStreamService.toErrorEvent(
                        new RuntimeException("SELECT * FROM secrets password=123"), "t1", "s1");
        assertThat(internalError.status()).isEqualTo(500);
        assertThat(internalError.error()).isEqualTo("INTERNAL_ERROR");
        assertThat(internalError.message()).doesNotContain("SELECT").doesNotContain("password");
        assertThat(internalError.traceId()).isEqualTo("t1");
        assertThat(internalError.spanId()).isEqualTo("s1");

        AgentStreamErrorEvent aiSocketTimeout =
                AgentStepStreamService.toErrorEvent(
                        new org.springframework.ai.retry.TransientAiException(
                                "POST https://secret-llm.internal failed",
                                new java.net.SocketTimeoutException("Read timed out")),
                        "t1",
                        "s1");
        assertThat(aiSocketTimeout.status()).isEqualTo(504);
        assertThat(aiSocketTimeout.error()).isEqualTo("GATEWAY_TIMEOUT");
        assertThat(aiSocketTimeout.ruleTriggered()).isEqualTo("LLM_TIMEOUT");
        assertThat(aiSocketTimeout.message())
                .doesNotContain("secret-llm")
                .doesNotContain("https://");

        AgentStreamErrorEvent aiStreamCanceled =
                AgentStepStreamService.toErrorEvent(
                        new org.springframework.web.client.RestClientException(
                                "Stream canceled https://secret-llm.internal"),
                        "t1",
                        "s1");
        assertThat(aiStreamCanceled.status()).isEqualTo(504);
        assertThat(aiStreamCanceled.ruleTriggered()).isEqualTo("LLM_TIMEOUT");
        assertThat(aiStreamCanceled.message()).doesNotContain("secret-llm");

        AgentStreamErrorEvent aiUnavailable =
                AgentStepStreamService.toErrorEvent(
                        new org.springframework.web.client.ResourceAccessException(
                                "503 from https://secret-llm.internal key=sk-secret"),
                        "t1",
                        "s1");
        assertThat(aiUnavailable.status()).isEqualTo(502);
        assertThat(aiUnavailable.error()).isEqualTo("BAD_GATEWAY");
        assertThat(aiUnavailable.ruleTriggered()).isEqualTo("LLM_UNAVAILABLE");
        assertThat(aiUnavailable.message())
                .doesNotContain("secret-llm")
                .doesNotContain("sk-secret");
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

    @Test
    void timeoutEmits504ErrorEventBeforeCompletingOnce() {
        ProcurementAgent agent = mock(ProcurementAgent.class);
        AgentStepStreamService service = new AgentStepStreamService(agent, Duration.ofSeconds(10));
        AtomicBoolean closed = new AtomicBoolean(false);
        List<AgentStreamErrorEvent> errors = new ArrayList<>();
        List<String> order = new ArrayList<>();

        AgentStepStreamService.StreamSink sink =
                new AgentStepStreamService.StreamSink() {
                    @Override
                    public void sendStep(AgentStepEvent event) {
                        order.add("step");
                    }

                    @Override
                    public void sendResult(AgentOrderResponse response) {
                        order.add("result");
                    }

                    @Override
                    public void sendError(AgentStreamErrorEvent error) {
                        order.add("error");
                        errors.add(error);
                    }

                    @Override
                    public void complete() {
                        order.add("complete");
                    }

                    @Override
                    public synchronized boolean sendFinalErrorAndComplete(
                            AgentStreamErrorEvent error) {
                        if (!closed.compareAndSet(false, true)) {
                            return false;
                        }
                        order.add("error");
                        errors.add(error);
                        order.add("complete");
                        return true;
                    }
                };

        service.handleTimeout(sink, "trace-timeout", "span-timeout");
        service.handleTimeout(sink, "trace-timeout", "span-timeout");

        assertThat(closed.get()).isTrue();
        assertThat(order).containsExactly("error", "complete");
        assertThat(errors).hasSize(1);
        assertThat(errors.getFirst().status()).isEqualTo(504);
        assertThat(errors.getFirst().error()).isEqualTo("GATEWAY_TIMEOUT");
        assertThat(errors.getFirst().traceId()).isEqualTo("trace-timeout");
        assertThat(errors.getFirst().spanId()).isEqualTo("span-timeout");
    }

    @Test
    void timeoutDoesNotEmitWhenResultAlreadyCompletedStream() {
        ProcurementAgent agent = mock(ProcurementAgent.class);
        AgentStepStreamService service = new AgentStepStreamService(agent, Duration.ofSeconds(10));
        AtomicBoolean closed = new AtomicBoolean(false);
        List<String> order = new ArrayList<>();

        AgentStepStreamService.StreamSink sink =
                new AgentStepStreamService.StreamSink() {
                    @Override
                    public void sendStep(AgentStepEvent event) {
                        order.add("step");
                    }

                    @Override
                    public void sendResult(AgentOrderResponse response) {
                        order.add("result");
                    }

                    @Override
                    public void sendError(AgentStreamErrorEvent error) {
                        order.add("error");
                    }

                    @Override
                    public void complete() {
                        order.add("complete");
                    }

                    @Override
                    public synchronized boolean sendFinalResultAndComplete(
                            AgentOrderResponse response) {
                        if (!closed.compareAndSet(false, true)) {
                            return false;
                        }
                        order.add("result");
                        order.add("complete");
                        return true;
                    }

                    @Override
                    public synchronized boolean sendFinalErrorAndComplete(
                            AgentStreamErrorEvent error) {
                        if (!closed.compareAndSet(false, true)) {
                            return false;
                        }
                        order.add("error");
                        order.add("complete");
                        return true;
                    }
                };

        sink.sendFinalResultAndComplete(null);
        service.handleTimeout(sink, "trace-late", "span-late");

        assertThat(closed.get()).isTrue();
        assertThat(order).containsExactly("result", "complete");
    }

    @Test
    void rejectsNewStreamsWith503StreamCapacityExceededWhenSemaphoreExhausted() throws Exception {
        ProcurementAgent agent = mock(ProcurementAgent.class);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch completed = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger invocations =
                new java.util.concurrent.atomic.AtomicInteger(0);

        when(agent.handleRequest(
                        anyString(),
                        anyString(),
                        anyString(),
                        anyString(),
                        any(),
                        anyBoolean(),
                        any(),
                        anyBoolean()))
                .thenAnswer(
                        inv -> {
                            invocations.incrementAndGet();
                            entered.countDown();
                            release.await(5, TimeUnit.SECONDS);
                            return new AgentOrderResponse(
                                    "key-cap",
                                    UUID.randomUUID(),
                                    AgentResponseMode.QUERY,
                                    null,
                                    null,
                                    null,
                                    BigDecimal.ZERO,
                                    null,
                                    "READ_ONLY_QUERY",
                                    null,
                                    "ok",
                                    List.of(),
                                    List.of(),
                                    List.of(),
                                    List.of(),
                                    1,
                                    1,
                                    BigDecimal.ZERO);
                        });

        AgentStepStreamService service =
                new AgentStepStreamService(agent, Duration.ofSeconds(10), 1);

        SseEmitter firstEmitter =
                service.streamOrder("k1", "alice", "TI", "consulta 1", null, false);
        firstEmitter.onCompletion(completed::countDown);
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(service.availablePermits()).isZero();

        SseEmitter rejectedEmitter =
                service.streamOrder("k2", "bob", "TI", "consulta 2", null, false);
        assertThat(rejectedEmitter).isNotNull();
        assertThat(invocations.get()).isEqualTo(1);
        assertThat(service.availablePermits()).isZero();

        release.countDown();
        assertThat(waitForPermit(service, 5000)).isTrue();
        assertThat(service.availablePermits()).isEqualTo(1);
    }

    @Test
    void interruptsWorkerThreadWhenTimeoutFires() throws Exception {
        ProcurementAgent agent = mock(ProcurementAgent.class);
        AgentStepStreamService service =
                new AgentStepStreamService(agent, Duration.ofSeconds(10), 2);

        AtomicBoolean closed = new AtomicBoolean(false);
        AtomicBoolean interrupted = new AtomicBoolean(false);
        CountDownLatch started = new CountDownLatch(1);
        AtomicReference<Thread> workerRef = new AtomicReference<>();
        Thread worker =
                Thread.ofVirtual()
                        .name("agent-sse-test")
                        .start(
                                () -> {
                                    started.countDown();
                                    try {
                                        Thread.sleep(10_000);
                                    } catch (InterruptedException e) {
                                        interrupted.set(true);
                                        Thread.currentThread().interrupt();
                                    }
                                });
        workerRef.set(worker);
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        AgentStepStreamService.StreamSink sink =
                new AgentStepStreamService.StreamSink() {
                    @Override
                    public void sendStep(AgentStepEvent event) {}

                    @Override
                    public void sendResult(AgentOrderResponse response) {}

                    @Override
                    public void sendError(AgentStreamErrorEvent error) {}

                    @Override
                    public void complete() {}

                    @Override
                    public boolean sendFinalErrorAndComplete(AgentStreamErrorEvent error) {
                        return closed.compareAndSet(false, true);
                    }
                };

        service.handleTimeout(sink, "trace-int", "span-int", workerRef);
        worker.join(2000);

        assertThat(closed.get()).isTrue();
        assertThat(worker.isAlive()).isFalse();
        assertThat(interrupted.get()).isTrue();
    }

    @Test
    void timeoutDuringSlowSendDoesNotRunConcurrentEmitterIoAndInterruptsWorkerImmediately()
            throws Exception {
        ProcurementAgent agent = mock(ProcurementAgent.class);
        AgentStepStreamService service =
                new AgentStepStreamService(agent, Duration.ofSeconds(10), 1);

        CountDownLatch sendEntered = new CountDownLatch(1);
        CountDownLatch releaseSend = new CountDownLatch(1);
        CountDownLatch workerInterrupted = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger concurrentIo =
                new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger maxConcurrentIo =
                new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger sendCalls =
                new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger completeCalls =
                new java.util.concurrent.atomic.AtomicInteger();

        SseEmitter emitter =
                new SseEmitter(10_000L) {
                    @Override
                    public void send(SseEventBuilder builder) throws java.io.IOException {
                        int active = concurrentIo.incrementAndGet();
                        maxConcurrentIo.accumulateAndGet(active, Math::max);
                        try {
                            if (sendCalls.incrementAndGet() == 1) {
                                sendEntered.countDown();
                                boolean wasInterrupted = false;
                                while (true) {
                                    try {
                                        releaseSend.await(5, TimeUnit.SECONDS);
                                        break;
                                    } catch (InterruptedException ex) {
                                        wasInterrupted = true;
                                    }
                                }
                                if (wasInterrupted) {
                                    Thread.currentThread().interrupt();
                                }
                            }
                        } finally {
                            concurrentIo.decrementAndGet();
                        }
                    }

                    @Override
                    public void complete() {
                        int active = concurrentIo.incrementAndGet();
                        maxConcurrentIo.accumulateAndGet(active, Math::max);
                        try {
                            completeCalls.incrementAndGet();
                        } finally {
                            concurrentIo.decrementAndGet();
                        }
                    }
                };

        AtomicBoolean closed = new AtomicBoolean(false);
        AgentStepStreamService.SseStreamSink sink =
                new AgentStepStreamService.SseStreamSink(emitter, closed);
        AtomicReference<Thread> workerRef = new AtomicReference<>();

        Thread worker =
                Thread.ofVirtual()
                        .name("agent-sse-slow-send")
                        .start(
                                () -> {
                                    try {
                                        sink.sendStep(
                                                new AgentStepEvent(
                                                        "STEP_1",
                                                        "Slow",
                                                        "IN_PROGRESS",
                                                        java.time.Instant.now(),
                                                        "t-slow",
                                                        "s-slow"));
                                        if (Thread.currentThread().isInterrupted()) {
                                            workerInterrupted.countDown();
                                        }
                                        // Must not emit another step or result after timeout closed
                                        sink.sendStep(
                                                new AgentStepEvent(
                                                        "STEP_2",
                                                        "After timeout",
                                                        "IN_PROGRESS",
                                                        java.time.Instant.now(),
                                                        "t-slow",
                                                        "s-slow"));
                                        sink.sendFinalResultAndComplete(null);
                                    } finally {
                                        sink.complete();
                                    }
                                });
        workerRef.set(worker);

        assertThat(sendEntered.await(5, TimeUnit.SECONDS)).isTrue();

        // Timeout fires while worker holds ioLock in slow emitter.send():
        // must return immediately without blocking and without touching emitter concurrently.
        long startNanos = System.nanoTime();
        service.handleTimeout(sink, "t-slow", "s-slow", workerRef);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

        assertThat(elapsedMs).isLessThan(1_000L);
        assertThat(closed.get()).isTrue();
        assertThat(maxConcurrentIo.get()).isEqualTo(1);
        assertThat(sendCalls.get()).isEqualTo(1);
        assertThat(completeCalls.get()).isZero();

        releaseSend.countDown();
        worker.join(2_000L);

        assertThat(worker.isAlive()).isFalse();
        assertThat(workerInterrupted.await(1, TimeUnit.SECONDS)).isTrue();
        assertThat(maxConcurrentIo.get()).isEqualTo(1);
        // No step or result emitted after timeout closed
        assertThat(sendCalls.get()).isEqualTo(1);
        assertThat(completeCalls.get()).isLessThanOrEqualTo(1);
    }

    @Test
    void sseStreamSinkPreventsEventsAfterFinalResultAndReleasesSemaphoreOnTimeout()
            throws Exception {
        ProcurementAgent agent = mock(ProcurementAgent.class);
        AgentStepStreamService service =
                new AgentStepStreamService(agent, Duration.ofSeconds(10), 1);

        java.util.concurrent.atomic.AtomicInteger sendCalls =
                new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger completeCalls =
                new java.util.concurrent.atomic.AtomicInteger();
        SseEmitter emitter =
                new SseEmitter(10_000L) {
                    @Override
                    public void send(SseEventBuilder builder) {
                        sendCalls.incrementAndGet();
                    }

                    @Override
                    public void complete() {
                        completeCalls.incrementAndGet();
                    }
                };

        AtomicBoolean closed = new AtomicBoolean(false);
        AgentStepStreamService.SseStreamSink sink =
                new AgentStepStreamService.SseStreamSink(emitter, closed);

        assertThat(sink.sendFinalResultAndComplete(null)).isTrue();
        sink.sendStep(
                new AgentStepEvent(
                        "LATE", "Late step", "IN_PROGRESS", java.time.Instant.now(), "t", "s"));
        service.handleTimeout(sink, "t", "s", null);
        sink.complete();

        assertThat(closed.get()).isTrue();
        assertThat(sendCalls.get()).isEqualTo(1);
        assertThat(completeCalls.get()).isEqualTo(1);

        // Also test handleTimeout when ioLock is free -> emits 504 once and completes once
        sendCalls.set(0);
        completeCalls.set(0);
        AtomicBoolean closedTimeout = new AtomicBoolean(false);
        AgentStepStreamService.SseStreamSink timeoutSink =
                new AgentStepStreamService.SseStreamSink(emitter, closedTimeout);
        service.handleTimeout(timeoutSink, "t2", "s2", null);
        service.handleTimeout(timeoutSink, "t2", "s2", null);
        timeoutSink.sendStep(
                new AgentStepEvent(
                        "AFTER",
                        "After timeout",
                        "IN_PROGRESS",
                        java.time.Instant.now(),
                        "t2",
                        "s2"));
        assertThat(timeoutSink.sendFinalResultAndComplete(null)).isFalse();
        assertThat(sendCalls.get()).isEqualTo(1);
        assertThat(completeCalls.get()).isEqualTo(1);

        // Test container onCompletion / onError prevents subsequent complete/send
        sendCalls.set(0);
        completeCalls.set(0);
        AtomicBoolean closedContainer = new AtomicBoolean(false);
        AgentStepStreamService.SseStreamSink containerSink =
                new AgentStepStreamService.SseStreamSink(emitter, closedContainer);
        containerSink.markContainerClosed();
        service.handleTimeout(containerSink, "t3", "s3", null);
        containerSink.complete();
        assertThat(sendCalls.get()).isZero();
        assertThat(completeCalls.get()).isZero();
        assertThat(service.availablePermits()).isEqualTo(1);
    }

    private static boolean waitForPermit(AgentStepStreamService service, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (service.availablePermits() > 0) {
                return true;
            }
            Thread.sleep(15);
        }
        return service.availablePermits() > 0;
    }
}
