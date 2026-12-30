package com.portfolio.procurement.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Defense-in-depth CSRF guard for cookie-authenticated mutations on /api/**. Fails closed when
 * neither Origin, Referer nor Sec-Fetch-Site: same-origin is present. Requests using a non-empty
 * Authorization: Bearer header are exempt.
 */
public class CsrfOriginFilter extends OncePerRequestFilter {

    private static final String HEADER_SEC_FETCH_SITE = "Sec-Fetch-Site";
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

    private final ObjectMapper objectMapper;

    public CsrfOriginFilter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        if (!requiresOriginCheck(request)) {
            filterChain.doFilter(request, response);
            return;
        }
        String secFetchSite = request.getHeader(HEADER_SEC_FETCH_SITE);
        if (secFetchSite != null && "cross-site".equalsIgnoreCase(secFetchSite.trim())) {
            writeForbidden(response, request.getRequestURI());
            return;
        }

        String originHeader = request.getHeader(HttpHeaders.ORIGIN);
        String candidate =
                originHeader != null && !originHeader.isBlank()
                        ? originHeader
                        : request.getHeader(HttpHeaders.REFERER);

        if (candidate != null && !candidate.isBlank()) {
            if (!isSameOrigin(request, candidate)) {
                writeForbidden(response, request.getRequestURI());
                return;
            }
            filterChain.doFilter(request, response);
            return;
        }

        // Fail closed when Origin/Referer are both absent unless browser explicitly marks
        // same-origin.
        if (secFetchSite != null && "same-origin".equalsIgnoreCase(secFetchSite.trim())) {
            filterChain.doFilter(request, response);
            return;
        }
        writeForbidden(response, request.getRequestURI());
    }

    private boolean requiresOriginCheck(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null || !uri.startsWith("/api/")) {
            return false;
        }
        if (SAFE_METHODS.contains(request.getMethod())) {
            return false;
        }
        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authHeader != null
                && authHeader.regionMatches(true, 0, "Bearer ", 0, 7)
                && !authHeader.substring(7).trim().isEmpty()) {
            return false;
        }
        return AuthCookieSupport.readCookie(request, AuthCookieSupport.SESSION_COOKIE_NAME)
                .isPresent();
    }

    private boolean isSameOrigin(HttpServletRequest request, String candidate) {
        try {
            URI parsed = URI.create(candidate.trim());
            String scheme = parsed.getScheme();
            String host = parsed.getHost();
            if (scheme == null || host == null) {
                return false;
            }
            int candidatePort = effectivePort(scheme, parsed.getPort());
            int requestPort = effectivePort(request.getScheme(), request.getServerPort());
            return scheme.equalsIgnoreCase(request.getScheme())
                    && host.equalsIgnoreCase(request.getServerName())
                    && candidatePort == requestPort;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private int effectivePort(String scheme, int port) {
        if (port > 0) {
            return port;
        }
        return "https".equalsIgnoreCase(scheme) ? 443 : 80;
    }

    private void writeForbidden(HttpServletResponse response, String instance) throws IOException {
        ProblemDetail problem =
                ProblemDetail.forStatusAndDetail(
                        HttpStatus.FORBIDDEN, "Origem da requisicao nao autorizada");
        problem.setTitle("Forbidden");
        try {
            problem.setInstance(
                    URI.create(instance != null && !instance.isBlank() ? instance : "/"));
        } catch (IllegalArgumentException ex) {
            problem.setInstance(URI.create("/"));
        }
        response.setStatus(HttpStatus.FORBIDDEN.value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        objectMapper.writeValue(response.getWriter(), problem);
    }
}
