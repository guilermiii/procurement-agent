package com.portfolio.procurement.controller;

import com.portfolio.procurement.service.ConflictException;
import com.portfolio.procurement.service.ResourceNotFoundException;
import com.portfolio.procurement.service.UnprocessableEntityException;
import com.portfolio.procurement.service.UpstreamAiFailureSupport;
import jakarta.validation.ConstraintViolationException;
import java.net.SocketTimeoutException;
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

    @ExceptionHandler(ConstraintViolationException.class)
    public ProblemDetail handleConstraintViolation(ConstraintViolationException ex) {
        String detail = "";
        if (ex.getConstraintViolations() != null && !ex.getConstraintViolations().isEmpty()) {
            detail =
                    ex.getConstraintViolations().stream()
                            .map(
                                    violation -> {
                                        String path =
                                                violation.getPropertyPath() != null
                                                        ? violation.getPropertyPath().toString()
                                                        : "";
                                        int lastDot = path.lastIndexOf('.');
                                        String param =
                                                lastDot >= 0 ? path.substring(lastDot + 1) : path;
                                        String safeParam =
                                                "idempotencyKey".equals(param)
                                                        ? "Idempotency-Key"
                                                        : (param.isBlank() ? "parametro" : param);
                                        return safeParam + ": " + violation.getMessage();
                                    })
                            .collect(Collectors.joining("; "));
        }
        if (detail.isBlank()) {
            detail = "Parametro da requisicao invalido.";
        }
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
    }

    @ExceptionHandler({MissingRequestHeaderException.class, IllegalArgumentException.class})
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
        String rootCauseType = UpstreamAiFailureSupport.rootCauseClassName(ex);
        if (UpstreamAiFailureSupport.isTimeoutFailure(ex)) {
            log.warn(
                    "Upstream AI timeout detected type={} rootCause={}",
                    ex.getClass().getName(),
                    rootCauseType);
            ProblemDetail detail =
                    ProblemDetail.forStatusAndDetail(
                            HttpStatus.GATEWAY_TIMEOUT,
                            UpstreamAiFailureSupport.SAFE_LLM_TIMEOUT_MESSAGE);
            detail.setTitle("Gateway Timeout");
            detail.setProperty("ruleTriggered", UpstreamAiFailureSupport.RULE_LLM_TIMEOUT);
            return detail;
        }
        log.warn(
                "Upstream AI service failure detected type={} rootCause={}",
                ex.getClass().getName(),
                rootCauseType);
        ProblemDetail detail =
                ProblemDetail.forStatusAndDetail(
                        HttpStatus.BAD_GATEWAY,
                        UpstreamAiFailureSupport.SAFE_LLM_UNAVAILABLE_MESSAGE);
        detail.setTitle("Bad Gateway");
        detail.setProperty("ruleTriggered", UpstreamAiFailureSupport.RULE_LLM_UNAVAILABLE);
        return detail;
    }
}
