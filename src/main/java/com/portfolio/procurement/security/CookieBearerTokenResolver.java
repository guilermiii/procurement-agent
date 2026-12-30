package com.portfolio.procurement.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;

public class CookieBearerTokenResolver implements BearerTokenResolver {

    private final DefaultBearerTokenResolver headerResolver = new DefaultBearerTokenResolver();

    @Override
    public String resolve(HttpServletRequest request) {
        // Explicit Authorization: Bearer header always takes precedence (API / QA scripts).
        String headerToken = headerResolver.resolve(request);
        if (headerToken != null && !headerToken.isBlank()) {
            return headerToken;
        }
        if (shouldSkipCookieResolution(request.getRequestURI())) {
            return null;
        }
        return AuthCookieSupport.readCookie(request, AuthCookieSupport.SESSION_COOKIE_NAME)
                .orElse(null);
    }

    public static boolean shouldSkipCookieResolution(String uri) {
        if (uri == null || uri.isEmpty()) {
            return true;
        }
        return "/".equals(uri)
                || "/index.html".equals(uri)
                || "/api/auth/providers".equals(uri)
                || "/api/auth/logout".equals(uri)
                || uri.startsWith("/styles/")
                || uri.startsWith("/js/")
                || uri.startsWith("/oauth2/")
                || uri.startsWith("/login/oauth2/")
                || uri.startsWith("/actuator/health")
                || uri.startsWith("/v3/api-docs");
    }
}
