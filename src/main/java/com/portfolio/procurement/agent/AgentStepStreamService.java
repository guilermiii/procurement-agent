package com.portfolio.procurement.agent;

import com.portfolio.procurement.dto.AgentOrderResponse;
import com.portfolio.procurement.dto.AgentStepEvent;
import com.portfolio.procurement.dto.AgentStreamErrorEvent;
import com.portfolio.procurement.service.ConflictException;
import com.portfolio.procurement.service.ResourceNotFoundException;
import com.portfolio.procurement.service.UnprocessableEntityException;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Service
public class AgentStepStreamService {

    private static final Logger log = LoggerFactory.getLogger(AgentStepStreamService.class);
    private static final String TRACE_ID_KEY = "traceId";
    private static final String SPAN_ID_KEY = "spanId";
    private static final String EVENT_STEP = "step";
    private static final String EVENT_RESULT = "result";
    private static final String EVENT_ERROR = "error";

    private final ProcurementAgent procurementAgent;
    private final Duration streamTimeout;

    public AgentStepStreamService(
            ProcurementAgent procurementAgent,
            @Value("${procurement.agent.stream-timeout:PT60S}") Duration streamTimeout) {
        this.procurementAgent = procurementAgent;
        this.streamTimeout =
                streamTimeout != null && !streamTimeout.isNegative() && !streamTimeout.isZero()
                        ? streamTimeout
                        : Duration.ofSeconds(60);
    }

    public SseEmitter streamOrder(
            String idempotencyKey,
            String requester,
            String department,
            String message,
            UUID conversationId,
            boolean requireConfirmationPreview) {
        SseEmitter emitter = new SseEmitter(streamTimeout.toMillis());
        AtomicBoolean closed = new AtomicBoolean(false);
        String traceId = MDC.get(TRACE_ID_KEY);
        String spanId = MDC.get(SPAN_ID_KEY);

        emitter.onCompletion(() -> closed.set(true));
        emitter.onTimeout(
                () -> {
                    if (closed.compareAndSet(false, true)) {
                        log.warn("SSE stream timed out for traceId={} spanId={}", traceId, spanId);
                        safeComplete(emitter);
                    }
                });
        emitter.onError(
                ex -> {
                    closed.set(true);
                    log.debug("SSE stream closed with error for traceId={}", traceId);
                });

        StreamSink sink = new SseStreamSink(emitter, closed);
        Thread.ofVirtual()
                .name("agent-sse-", 0)
                .start(
                        () ->
                                executeStream(
                                        idempotencyKey,
                                        requester,
                                        department,
                                        message,
                                        conversationId,
                                        requireConfirmationPreview,
                                        sink,
                                        traceId,
                                        spanId,
                                        closed));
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
                            listener);

            if (!closed.get()) {
                sink.sendResult(response);
                sink.complete();
            }
        } catch (RuntimeException ex) {
            if (!closed.get()) {
                AgentStreamErrorEvent errorEvent = toErrorEvent(ex, traceId, spanId);
                log.warn(
                        "SSE stream error status={} type={} traceId={} spanId={}",
                        errorEvent.status(),
                        ex.getClass().getSimpleName(),
                        traceId,
                        spanId);
                sink.sendError(errorEvent);
                sink.complete();
            }
        } finally {
            applyMdc(previousTraceId, previousSpanId);
        }
    }

    static AgentStreamErrorEvent toErrorEvent(RuntimeException ex, String traceId, String spanId) {
        Instant now = Instant.now();
        if (ex instanceof ConflictException) {
            return new AgentStreamErrorEvent(
                    409,
                    "CONFLICT",
                    sanitizeErrorMessage(ex.getMessage(), "Conflito ao processar a solicitação."),
                    now,
                    traceId,
                    spanId);
        }
        if (ex instanceof ResourceNotFoundException) {
            return new AgentStreamErrorEvent(
                    404,
                    "NOT_FOUND",
                    sanitizeErrorMessage(ex.getMessage(), "Recurso não encontrado."),
                    now,
                    traceId,
                    spanId);
        }
        if (ex instanceof UnprocessableEntityException) {
            return new AgentStreamErrorEvent(
                    422,
                    "UNPROCESSABLE_ENTITY",
                    sanitizeErrorMessage(ex.getMessage(), "Regra de negócio violada."),
                    now,
                    traceId,
                    spanId);
        }
        if (ex instanceof IllegalArgumentException) {
            return new AgentStreamErrorEvent(
                    400,
                    "BAD_REQUEST",
                    sanitizeErrorMessage(ex.getMessage(), "Requisição inválida."),
                    now,
                    traceId,
                    spanId);
        }
        return new AgentStreamErrorEvent(
                500,
                "INTERNAL_ERROR",
                "Erro interno ao processar a solicitação.",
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
    }

    private static final class SseStreamSink implements StreamSink {

        private final SseEmitter emitter;
        private final AtomicBoolean closed;

        private SseStreamSink(SseEmitter emitter, AtomicBoolean closed) {
            this.emitter = emitter;
            this.closed = closed;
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
            if (closed.compareAndSet(false, true)) {
                safeComplete(emitter);
            }
        }

        private void send(String eventName, Object payload) {
            if (closed.get()) {
                return;
            }
            try {
                emitter.send(SseEmitter.event().name(eventName).data(payload));
            } catch (IOException | IllegalStateException ex) {
                closed.set(true);
                log.debug("SSE client disconnected while sending event={}", eventName);
            }
        }
    }
}
