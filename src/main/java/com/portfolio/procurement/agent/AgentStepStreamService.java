package com.portfolio.procurement.agent;

import com.portfolio.procurement.dto.AgentOrderResponse;
import com.portfolio.procurement.dto.AgentStepEvent;
import com.portfolio.procurement.dto.AgentStreamErrorEvent;
import com.portfolio.procurement.rules.BusinessRule;
import com.portfolio.procurement.rules.RuleCode;
import com.portfolio.procurement.service.ConflictException;
import com.portfolio.procurement.service.ResourceNotFoundException;
import com.portfolio.procurement.service.UnprocessableEntityException;
import com.portfolio.procurement.service.UpstreamAiFailureSupport;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Service
@BusinessRule(
        id = "RN-25",
        title = "Resiliencia SSE e controle de concorrencia",
        phase = "SSE",
        summary =
                "Limita streams simultaneos por Semaphore (503 STREAM_CAPACITY_EXCEEDED), sincroniza sink atomico e emite 504 GATEWAY_TIMEOUT em timeout.",
        codes = {RuleCode.STREAM_CAPACITY_EXCEEDED, RuleCode.LLM_TIMEOUT, RuleCode.LLM_UNAVAILABLE})
public class AgentStepStreamService {

    public static final int DEFAULT_MAX_CONCURRENT_STREAMS = 32;
    public static final String RULE_STREAM_CAPACITY_EXCEEDED =
            RuleCode.STREAM_CAPACITY_EXCEEDED.code();

    private static final Logger log = LoggerFactory.getLogger(AgentStepStreamService.class);
    private static final String TRACE_ID_KEY = "traceId";
    private static final String SPAN_ID_KEY = "spanId";
    private static final String EVENT_STEP = "step";
    private static final String EVENT_RESULT = "result";
    private static final String EVENT_ERROR = "error";

    private final ProcurementAgent procurementAgent;
    private final Duration streamTimeout;
    private final Semaphore concurrencySemaphore;

    public AgentStepStreamService(ProcurementAgent procurementAgent, Duration streamTimeout) {
        this(procurementAgent, streamTimeout, DEFAULT_MAX_CONCURRENT_STREAMS);
    }

    @Autowired
    public AgentStepStreamService(
            ProcurementAgent procurementAgent,
            @Value("${procurement.agent.stream-timeout:PT60S}") Duration streamTimeout,
            @Value("${procurement.agent.stream-max-concurrent:32}") int maxConcurrentStreams) {
        this.procurementAgent = procurementAgent;
        this.streamTimeout =
                streamTimeout != null && !streamTimeout.isNegative() && !streamTimeout.isZero()
                        ? streamTimeout
                        : Duration.ofSeconds(60);
        int effectiveMax =
                maxConcurrentStreams > 0 ? maxConcurrentStreams : DEFAULT_MAX_CONCURRENT_STREAMS;
        this.concurrencySemaphore = new Semaphore(effectiveMax);
    }

    int availablePermits() {
        return concurrencySemaphore.availablePermits();
    }

    public SseEmitter streamOrder(
            String idempotencyKey,
            String requester,
            String department,
            String message,
            UUID conversationId,
            boolean requireConfirmationPreview) {
        return streamOrder(
                idempotencyKey,
                requester,
                department,
                message,
                conversationId,
                requireConfirmationPreview,
                false);
    }

    public SseEmitter streamOrder(
            String idempotencyKey,
            String requester,
            String department,
            String message,
            UUID conversationId,
            boolean requireConfirmationPreview,
            boolean privilegedRead) {
        SseEmitter emitter = new SseEmitter(streamTimeout.toMillis());
        AtomicBoolean closed = new AtomicBoolean(false);
        String traceId = MDC.get(TRACE_ID_KEY);
        String spanId = MDC.get(SPAN_ID_KEY);
        StreamSink sink = new SseStreamSink(emitter, closed);

        if (!concurrencySemaphore.tryAcquire()) {
            AgentStreamErrorEvent capacityError =
                    new AgentStreamErrorEvent(
                            503,
                            RULE_STREAM_CAPACITY_EXCEEDED,
                            "Limite máximo de conexões simultâneas atingido. Tente novamente em instantes.",
                            RULE_STREAM_CAPACITY_EXCEEDED,
                            Instant.now(),
                            traceId,
                            spanId);
            log.warn(
                    "SSE stream rejected due to capacity limit traceId={} spanId={}",
                    traceId,
                    spanId);
            sink.sendFinalErrorAndComplete(capacityError);
            return emitter;
        }

        AtomicReference<Thread> workerRef = new AtomicReference<>();
        AtomicBoolean permitReleased = new AtomicBoolean(false);
        Runnable releasePermit =
                () -> {
                    if (permitReleased.compareAndSet(false, true)) {
                        concurrencySemaphore.release();
                    }
                };

        emitter.onCompletion(
                () -> {
                    sink.markContainerClosed();
                    interruptWorker(workerRef);
                });
        emitter.onTimeout(() -> handleTimeout(sink, traceId, spanId, workerRef));
        emitter.onError(
                ex -> {
                    sink.markContainerClosed();
                    interruptWorker(workerRef);
                    log.debug("SSE stream closed with error for traceId={}", traceId);
                });

        Thread worker =
                Thread.ofVirtual()
                        .name("agent-sse-", 0)
                        .unstarted(
                                () -> {
                                    try {
                                        executeStream(
                                                idempotencyKey,
                                                requester,
                                                department,
                                                message,
                                                conversationId,
                                                requireConfirmationPreview,
                                                privilegedRead,
                                                sink,
                                                traceId,
                                                spanId,
                                                closed);
                                    } finally {
                                        workerRef.set(null);
                                        sink.complete();
                                        releasePermit.run();
                                    }
                                });
        workerRef.set(worker);
        try {
            worker.start();
        } catch (RuntimeException ex) {
            workerRef.set(null);
            sink.complete();
            releasePermit.run();
            throw ex;
        }
        return emitter;
    }

    void executeStream(
            String idempotencyKey,
            String requester,
            String department,
            String message,
            UUID conversationId,
            boolean requireConfirmationPreview,
            StreamSink sink,
            String traceId,
            String spanId,
            AtomicBoolean closed) {
        executeStream(
                idempotencyKey,
                requester,
                department,
                message,
                conversationId,
                requireConfirmationPreview,
                false,
                sink,
                traceId,
                spanId,
                closed);
    }

    void executeStream(
            String idempotencyKey,
            String requester,
            String department,
            String message,
            UUID conversationId,
            boolean requireConfirmationPreview,
            boolean privilegedRead,
            StreamSink sink,
            String traceId,
            String spanId,
            AtomicBoolean closed) {
        if (closed.get()) {
            return;
        }
        String previousTraceId = MDC.get(TRACE_ID_KEY);
        String previousSpanId = MDC.get(SPAN_ID_KEY);
        applyMdc(traceId, spanId);
        try {
            AgentStepListener listener =
                    (step, label, status) -> {
                        if (closed.get()) {
                            return;
                        }
                        sink.sendStep(
                                new AgentStepEvent(
                                        step, label, status, Instant.now(), traceId, spanId));
                    };

            AgentOrderResponse response =
                    procurementAgent.handleRequest(
                            idempotencyKey,
                            requester,
                            department,
                            message,
                            conversationId,
                            requireConfirmationPreview,
                            listener,
                            privilegedRead);

            sink.sendFinalResultAndComplete(response);
        } catch (RuntimeException ex) {
            AgentStreamErrorEvent errorEvent = toErrorEvent(ex, traceId, spanId);
            if (sink.sendFinalErrorAndComplete(errorEvent)) {
                log.warn(
                        "SSE stream error status={} type={} traceId={} spanId={}",
                        errorEvent.status(),
                        ex.getClass().getSimpleName(),
                        traceId,
                        spanId);
            }
        } finally {
            sink.complete();
            applyMdc(previousTraceId, previousSpanId);
        }
    }

    void handleTimeout(StreamSink sink, String traceId, String spanId) {
        handleTimeout(sink, traceId, spanId, null);
    }

    void handleTimeout(
            StreamSink sink, String traceId, String spanId, AtomicReference<Thread> workerRef) {
        // Lock-free signaling first: cancel immediately even if a slow emitter.send holds ioLock.
        boolean firstClose = sink.markClosed();
        if (workerRef != null) {
            interruptWorker(workerRef);
        }
        AgentStreamErrorEvent timeoutEvent =
                new AgentStreamErrorEvent(
                        504,
                        "GATEWAY_TIMEOUT",
                        "Tempo limite ao processar a solicitação.",
                        null,
                        Instant.now(),
                        traceId,
                        spanId);
        boolean sent = sink.trySendTimeoutErrorAndComplete(timeoutEvent);
        if (sent || firstClose) {
            log.warn(
                    "SSE stream timed out for traceId={} spanId={} timeoutEventSent={}",
                    traceId,
                    spanId,
                    sent);
        }
    }

    private static void interruptWorker(AtomicReference<Thread> workerRef) {
        Thread worker = workerRef.get();
        if (worker != null && worker != Thread.currentThread()) {
            worker.interrupt();
        }
    }

    static AgentStreamErrorEvent toErrorEvent(RuntimeException ex, String traceId, String spanId) {
        Instant now = Instant.now();
        if (ex instanceof ConflictException conflict) {
            return new AgentStreamErrorEvent(
                    409,
                    "CONFLICT",
                    sanitizeErrorMessage(
                            conflict.getMessage(), "Conflito ao processar a solicitação."),
                    conflict.getRuleTriggered(),
                    now,
                    traceId,
                    spanId);
        }
        if (ex instanceof ResourceNotFoundException) {
            return new AgentStreamErrorEvent(
                    404,
                    "NOT_FOUND",
                    sanitizeErrorMessage(ex.getMessage(), "Recurso não encontrado."),
                    null,
                    now,
                    traceId,
                    spanId);
        }
        if (ex instanceof UnprocessableEntityException unprocessable) {
            return new AgentStreamErrorEvent(
                    422,
                    "UNPROCESSABLE_ENTITY",
                    sanitizeErrorMessage(unprocessable.getMessage(), "Regra de negócio violada."),
                    unprocessable.getRuleTriggered(),
                    now,
                    traceId,
                    spanId);
        }
        if (ex instanceof AccessDeniedException) {
            return new AgentStreamErrorEvent(
                    403,
                    "FORBIDDEN",
                    "Acesso negado para executar esta operação.",
                    null,
                    now,
                    traceId,
                    spanId);
        }
        if (ex instanceof DataIntegrityViolationException) {
            return new AgentStreamErrorEvent(
                    409,
                    "CONFLICT",
                    "Conflito de integridade dos dados. Verifique se o registro já existe ou tente novamente.",
                    null,
                    now,
                    traceId,
                    spanId);
        }
        if (ex instanceof IllegalArgumentException) {
            return new AgentStreamErrorEvent(
                    400, "BAD_REQUEST", "Requisição inválida.", null, now, traceId, spanId);
        }
        if (UpstreamAiFailureSupport.isUpstreamAiException(ex)) {
            if (UpstreamAiFailureSupport.isTimeoutFailure(ex)) {
                return new AgentStreamErrorEvent(
                        504,
                        "GATEWAY_TIMEOUT",
                        UpstreamAiFailureSupport.SAFE_LLM_TIMEOUT_MESSAGE,
                        UpstreamAiFailureSupport.RULE_LLM_TIMEOUT,
                        now,
                        traceId,
                        spanId);
            }
            return new AgentStreamErrorEvent(
                    502,
                    "BAD_GATEWAY",
                    UpstreamAiFailureSupport.SAFE_LLM_UNAVAILABLE_MESSAGE,
                    UpstreamAiFailureSupport.RULE_LLM_UNAVAILABLE,
                    now,
                    traceId,
                    spanId);
        }
        return new AgentStreamErrorEvent(
                500,
                "INTERNAL_ERROR",
                "Erro interno ao processar a solicitação.",
                null,
                now,
                traceId,
                spanId);
    }

    private static String sanitizeErrorMessage(String message, String fallback) {
        if (message == null || message.isBlank()) {
            return fallback;
        }
        String sanitized = message.replace('\r', ' ').replace('\n', ' ').trim();
        return sanitized.length() > 300 ? sanitized.substring(0, 300) : sanitized;
    }

    private static void applyMdc(String traceId, String spanId) {
        if (traceId != null && !traceId.isBlank()) {
            MDC.put(TRACE_ID_KEY, traceId);
        } else {
            MDC.remove(TRACE_ID_KEY);
        }
        if (spanId != null && !spanId.isBlank()) {
            MDC.put(SPAN_ID_KEY, spanId);
        } else {
            MDC.remove(SPAN_ID_KEY);
        }
    }

    private static void safeComplete(SseEmitter emitter) {
        try {
            emitter.complete();
        } catch (IllegalStateException ex) {
            log.debug("SSE emitter already completed");
        }
    }

    interface StreamSink {
        void sendStep(AgentStepEvent event);

        void sendResult(AgentOrderResponse response);

        void sendError(AgentStreamErrorEvent error);

        void complete();

        default boolean markClosed() {
            return false;
        }

        default void markContainerClosed() {
            markClosed();
        }

        default boolean trySendTimeoutErrorAndComplete(AgentStreamErrorEvent error) {
            return sendFinalErrorAndComplete(error);
        }

        default boolean sendFinalResultAndComplete(AgentOrderResponse response) {
            sendResult(response);
            complete();
            return true;
        }

        default boolean sendFinalErrorAndComplete(AgentStreamErrorEvent error) {
            sendError(error);
            complete();
            return true;
        }
    }

    static final class SseStreamSink implements StreamSink {

        private final SseEmitter emitter;
        private final AtomicBoolean closed;
        private final AtomicBoolean completed = new AtomicBoolean(false);
        private final ReentrantLock ioLock = new ReentrantLock();

        SseStreamSink(SseEmitter emitter, AtomicBoolean closed) {
            this.emitter = emitter;
            this.closed = closed;
        }

        @Override
        public boolean markClosed() {
            return closed.compareAndSet(false, true);
        }

        @Override
        public void markContainerClosed() {
            closed.set(true);
            completed.set(true);
        }

        @Override
        public void sendStep(AgentStepEvent event) {
            send(EVENT_STEP, event);
        }

        @Override
        public void sendResult(AgentOrderResponse response) {
            send(EVENT_RESULT, response);
        }

        @Override
        public void sendError(AgentStreamErrorEvent error) {
            send(EVENT_ERROR, error);
        }

        @Override
        public void complete() {
            closed.set(true);
            if (!ioLock.tryLock()) {
                return;
            }
            try {
                if (completed.compareAndSet(false, true)) {
                    safeComplete(emitter);
                }
            } finally {
                ioLock.unlock();
            }
        }

        @Override
        public boolean sendFinalResultAndComplete(AgentOrderResponse response) {
            ioLock.lock();
            try {
                if (closed.get() || !completed.compareAndSet(false, true)) {
                    return false;
                }
                closed.set(true);
                sendUnchecked(EVENT_RESULT, response);
                safeComplete(emitter);
                return true;
            } finally {
                ioLock.unlock();
            }
        }

        @Override
        public boolean sendFinalErrorAndComplete(AgentStreamErrorEvent error) {
            ioLock.lock();
            try {
                if (closed.get() || !completed.compareAndSet(false, true)) {
                    return false;
                }
                closed.set(true);
                sendUnchecked(EVENT_ERROR, error);
                safeComplete(emitter);
                return true;
            } finally {
                ioLock.unlock();
            }
        }

        @Override
        public boolean trySendTimeoutErrorAndComplete(AgentStreamErrorEvent error) {
            closed.set(true);
            if (!ioLock.tryLock()) {
                // Slow write owns emitter I/O: delegate abort to the Servlet container rather than
                // invoking SseEmitter concurrently.
                return false;
            }
            try {
                if (!completed.compareAndSet(false, true)) {
                    return false;
                }
                sendUnchecked(EVENT_ERROR, error);
                safeComplete(emitter);
                return true;
            } finally {
                ioLock.unlock();
            }
        }

        private void send(String eventName, Object payload) {
            if (closed.get() || completed.get()) {
                return;
            }
            ioLock.lock();
            try {
                if (closed.get() || completed.get()) {
                    return;
                }
                if (!sendUnchecked(eventName, payload)) {
                    closed.set(true);
                }
            } finally {
                ioLock.unlock();
            }
        }

        private boolean sendUnchecked(String eventName, Object payload) {
            try {
                emitter.send(SseEmitter.event().name(eventName).data(payload));
                return true;
            } catch (IOException | IllegalStateException ex) {
                log.debug("SSE client disconnected while sending event={}", eventName);
                return false;
            }
        }
    }
}
