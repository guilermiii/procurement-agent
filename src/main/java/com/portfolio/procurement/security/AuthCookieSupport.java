package com.portfolio.procurement.security;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.ResponseCookie;

public final class AuthCookieSupport {

    public static final String SESSION_COOKIE_NAME = "pa_session";
    public static final String OAUTH_AUTH_REQ_COOKIE_NAME = "pa_oauth2_auth_req";
    public static final String OAUTH_NEXT_COOKIE_NAME = "pa_oauth_next";

    public static final Duration OAUTH_COOKIE_TTL = Duration.ofMinutes(5);

    private static final Set<String> ALLOWED_NEXT_ROUTES =
            Set.of("assistant", "orders", "approvals", "resources", "suppliers", "audit");

    private AuthCookieSupport() {}

    public static String sanitizeNextRoute(String rawNext) {
        if (rawNext == null || rawNext.isBlank()) {
            return "assistant";
        }
        String clean = rawNext.trim().toLowerCase(Locale.ROOT);
        return ALLOWED_NEXT_ROUTES.contains(clean) ? clean : "assistant";
    }

    public static ResponseCookie buildSessionCookie(String token, Duration maxAge, boolean secure) {
        return buildCookie(SESSION_COOKIE_NAME, token, maxAge, secure);
    }

    public static ResponseCookie clearSessionCookie(boolean secure) {
        return buildCookie(SESSION_COOKIE_NAME, "", Duration.ZERO, secure);
    }

    public static ResponseCookie buildCookie(
            String name, String value, Duration maxAge, boolean secure) {
        return ResponseCookie.from(name, value)
                .httpOnly(true)
                .secure(secure)
                .sameSite("Lax")
                .path("/")
                .maxAge(maxAge)
                .build();
    }

    public static ResponseCookie clearCookie(String name, boolean secure) {
        return buildCookie(name, "", Duration.ZERO, secure);
    }

    public static Optional<String> readCookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null || name == null) {
            return Optional.empty();
        }
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName())
                    && cookie.getValue() != null
                    && !cookie.getValue().isBlank()) {
                return Optional.of(cookie.getValue());
            }
        }
        return Optional.empty();
    }
}
