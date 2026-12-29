package com.portfolio.procurement.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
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
}
