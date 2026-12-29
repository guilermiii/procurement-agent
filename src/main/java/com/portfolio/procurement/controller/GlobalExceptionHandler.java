package com.portfolio.procurement.controller;

import com.portfolio.procurement.service.ConflictException;
import com.portfolio.procurement.service.ResourceNotFoundException;
import com.portfolio.procurement.service.UnprocessableEntityException;
import jakarta.validation.ConstraintViolationException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);
    private static final String SAFE_CONFLICT_MESSAGE =
            "Conflito de integridade dos dados. Verifique se o registro ja existe ou tente novamente.";
    private static final String SAFE_LLM_TIMEOUT_MESSAGE =
            "O assistente de IA excedeu o tempo limite. Tente novamente.";
    private static final String SAFE_LLM_UNAVAILABLE_MESSAGE =
            "Serviço de IA temporariamente indisponível. Tente novamente em instantes.";
    private static final String RULE_LLM_TIMEOUT = "LLM_TIMEOUT";
    private static final String RULE_LLM_UNAVAILABLE = "LLM_UNAVAILABLE";

    @ExceptionHandler(ResourceNotFoundException.class)
    public ProblemDetail handleNotFound(ResourceNotFoundException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    @ExceptionHandler(ConflictException.class)
    public ProblemDetail handleConflict(ConflictException ex) {
        ProblemDetail detail =
                ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        if (ex.getRuleTriggered() != null) {
            detail.setProperty("ruleTriggered", ex.getRuleTriggered());
        }
        return detail;
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ProblemDetail handleDataIntegrityViolation(DataIntegrityViolationException ex) {
        log.warn("Data integrity violation detected", ex);
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, SAFE_CONFLICT_MESSAGE);
    }

    @ExceptionHandler(UnprocessableEntityException.class)
    public ProblemDetail handleUnprocessable(UnprocessableEntityException ex) {
        ProblemDetail detail =
                ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, ex.getMessage());
        detail.setProperty("ruleTriggered", ex.getRuleTriggered());
        return detail;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidationError(MethodArgumentNotValidException ex) {
        String detail =
                ex.getBindingResult().getFieldErrors().stream()
                        .map(error -> error.getField() + ": " + error.getDefaultMessage())
                        .collect(Collectors.joining("; "));
        if (detail.isBlank()) {
            detail =
                    ex.getBindingResult().getGlobalErrors().stream()
                            .map(error -> error.getObjectName() + ": " + error.getDefaultMessage())
                            .collect(Collectors.joining("; "));
        }
        if (detail.isBlank()) {
            detail = "Dados da requisicao invalidos.";
        }
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
    }

    @ExceptionHandler({
        MissingRequestHeaderException.class,
        ConstraintViolationException.class,
        IllegalArgumentException.class
    })
    public ProblemDetail handleBadRequest(Exception ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ProblemDetail handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST, "Parametro invalido: " + ex.getName());
    }

    @ExceptionHandler({
        TransientAiException.class,
        ResourceAccessException.class,
        RestClientException.class,
        SocketTimeoutException.class
    })
    public ProblemDetail handleUpstreamAiFailure(Exception ex) {
        if (isTimeoutFailure(ex)) {
            log.warn("Upstream AI timeout detected", ex);
            ProblemDetail detail =
                    ProblemDetail.forStatusAndDetail(
                            HttpStatus.GATEWAY_TIMEOUT, SAFE_LLM_TIMEOUT_MESSAGE);
            detail.setTitle("Gateway Timeout");
            detail.setProperty("ruleTriggered", RULE_LLM_TIMEOUT);
            return detail;
        }
        log.warn("Upstream AI service failure detected", ex);
        ProblemDetail detail =
                ProblemDetail.forStatusAndDetail(
                        HttpStatus.BAD_GATEWAY, SAFE_LLM_UNAVAILABLE_MESSAGE);
        detail.setTitle("Bad Gateway");
        detail.setProperty("ruleTriggered", RULE_LLM_UNAVAILABLE);
        return detail;
    }

    private static boolean isTimeoutFailure(Throwable throwable) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable current = throwable;
        while (current != null && visited.add(current)) {
            if (current instanceof SocketTimeoutException
                    || current instanceof HttpTimeoutException) {
                return true;
            }
            String message = current.getMessage();
            if (message != null) {
                String lower = message.toLowerCase(Locale.ROOT);
                if (lower.contains("timed out") || lower.contains("stream cancelled")) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }
}
