package com.portfolio.procurement.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Path;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void shouldNotExposeRawSqlMessageOnDataIntegrityViolation() {
        DataIntegrityViolationException ex =
                new DataIntegrityViolationException(
                        "could not execute statement [ERROR: duplicate key value violates unique constraint \"pk_secret_table\" Detail: Key (email)=(alice@corp.local) already exists.]");

        ProblemDetail detail = handler.handleDataIntegrityViolation(ex);

        assertThat(detail.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(detail.getDetail())
                .doesNotContain("pk_secret_table")
                .doesNotContain("alice@corp.local")
                .doesNotContain("duplicate key")
                .isNotBlank();
    }

    @Test
    void shouldReturn400ForIllegalArgumentException() {
        ProblemDetail detail =
                handler.handleBadRequest(new IllegalArgumentException("campo invalido"));

        assertThat(detail.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(detail.getDetail()).isEqualTo("campo invalido");
    }

    @Test
    void shouldReturn400ForMethodArgumentTypeMismatchException() {
        MethodArgumentTypeMismatchException ex = mock(MethodArgumentTypeMismatchException.class);
        when(ex.getName()).thenReturn("conversationId");

        ProblemDetail detail = handler.handleTypeMismatch(ex);

        assertThat(detail.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(detail.getDetail()).contains("conversationId");
    }

    @Test
    void shouldSanitizeMethodArgumentNotValidExceptionWithoutLeakingMethodSignature() {
        MethodArgumentNotValidException ex = mock(MethodArgumentNotValidException.class);
        BindingResult bindingResult = mock(BindingResult.class);
        when(ex.getBindingResult()).thenReturn(bindingResult);
        when(bindingResult.getFieldErrors())
                .thenReturn(
                        List.of(
                                new FieldError(
                                        "agentOrderConfirmRequest",
                                        "expectedUnitPrice",
                                        "must not be null"),
                                new FieldError(
                                        "agentOrderConfirmRequest",
                                        "quantity",
                                        "must be greater than 0")));
        when(ex.getMessage())
                .thenReturn(
                        "Validation failed for argument [0] in public com.portfolio.procurement.dto.AgentOrderResponse com.portfolio.procurement.controller.AgentController.confirmOrder(...)");

        ProblemDetail detail = handler.handleValidationError(ex);

        assertThat(detail.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(detail.getDetail())
                .isEqualTo("expectedUnitPrice: must not be null; quantity: must be greater than 0")
                .doesNotContain("com.portfolio.procurement")
                .doesNotContain("AgentController")
                .doesNotContain("confirmOrder");
    }

    @Test
    void shouldSanitizeConstraintViolationExceptionWithoutLeakingJavaMethodNames() {
        @SuppressWarnings("unchecked")
        ConstraintViolation<Object> v1 = mock(ConstraintViolation.class);
        Path p1 = mock(Path.class);
        when(p1.toString()).thenReturn("handleOrder.idempotencyKey");
        when(v1.getPropertyPath()).thenReturn(p1);
        when(v1.getMessage()).thenReturn("size must be between 0 and 100");

        ConstraintViolationException ex =
                new ConstraintViolationException(
                        "handleOrder.idempotencyKey: size must be between 0 and 100", Set.of(v1));

        ProblemDetail detail = handler.handleConstraintViolation(ex);

        assertThat(detail.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(detail.getDetail())
                .contains("Idempotency-Key")
                .contains("size must be between 0 and 100")
                .doesNotContain("handleOrder")
                .doesNotContain("createOrder")
                .doesNotContain("idempotencyKey");
    }

    @Test
    void shouldMapUpstreamAiTimeoutExceptionsTo504WithoutLeakingInternals() {
        TransientAiException socketTimeout =
                new TransientAiException(
                        "POST https://api.secret-llm.internal/v1/chat failed",
                        new SocketTimeoutException("Read timed out"));
        ResourceAccessException httpTimeout =
                new ResourceAccessException(
                        "I/O error on POST https://api.secret-llm.internal",
                        new HttpTimeoutException("request timed out"));
        RestClientException streamCancelled =
                new RestClientException("Stream cancelled while calling https://internal/api");
        RestClientException streamCanceledUs =
                new RestClientException("Stream canceled while calling https://internal/api");

        for (Exception ex :
                List.of(socketTimeout, httpTimeout, streamCancelled, streamCanceledUs)) {
            ProblemDetail detail = handler.handleUpstreamAiFailure(ex);

            assertThat(detail.getStatus()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT.value());
            assertThat(detail.getTitle()).isEqualTo("Gateway Timeout");
            assertThat(detail.getDetail())
                    .isEqualTo("O assistente de IA excedeu o tempo limite. Tente novamente.")
                    .doesNotContain("secret-llm")
                    .doesNotContain("https://");
            assertThat(detail.getProperties()).containsEntry("ruleTriggered", "LLM_TIMEOUT");
        }
    }

    @Test
    void shouldMapTransientAiAndRestClientFailuresTo502WithoutLeakingInternals() {
        TransientAiException transientFailure =
                new TransientAiException("503 from https://api.secret-llm.internal key=sk-secret");
        ResourceAccessException connectionRefused =
                new ResourceAccessException(
                        "Connection refused to https://api.secret-llm.internal");

        for (Exception ex : List.of(transientFailure, connectionRefused)) {
            ProblemDetail detail = handler.handleUpstreamAiFailure(ex);

            assertThat(detail.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY.value());
            assertThat(detail.getTitle()).isEqualTo("Bad Gateway");
            assertThat(detail.getDetail())
                    .isEqualTo(
                            "Serviço de IA temporariamente indisponível. Tente novamente em instantes.")
                    .doesNotContain("secret-llm")
                    .doesNotContain("sk-secret")
                    .doesNotContain("https://");
            assertThat(detail.getProperties()).containsEntry("ruleTriggered", "LLM_UNAVAILABLE");
        }
    }
}
