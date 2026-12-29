package com.portfolio.procurement.service;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Set;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

public final class UpstreamAiFailureSupport {

    public static final String SAFE_LLM_TIMEOUT_MESSAGE =
            "O assistente de IA excedeu o tempo limite. Tente novamente.";
    public static final String SAFE_LLM_UNAVAILABLE_MESSAGE =
            "Serviço de IA temporariamente indisponível. Tente novamente em instantes.";
    public static final String RULE_LLM_TIMEOUT = "LLM_TIMEOUT";
    public static final String RULE_LLM_UNAVAILABLE = "LLM_UNAVAILABLE";

    private UpstreamAiFailureSupport() {}

    public static boolean isUpstreamAiException(Throwable throwable) {
        return throwable instanceof TransientAiException
                || throwable instanceof ResourceAccessException
                || throwable instanceof RestClientException
                || throwable instanceof SocketTimeoutException
                || throwable instanceof HttpTimeoutException;
    }

    public static boolean isTimeoutFailure(Throwable throwable) {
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
                if (lower.contains("timed out")
                        || lower.contains("stream cancelled")
                        || lower.contains("stream canceled")) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    public static String rootCauseClassName(Throwable throwable) {
        if (throwable == null) {
            return "none";
        }
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable current = throwable;
        Throwable last = throwable;
        while (current != null && visited.add(current)) {
            last = current;
            current = current.getCause();
        }
        return last.getClass().getName();
    }
}
