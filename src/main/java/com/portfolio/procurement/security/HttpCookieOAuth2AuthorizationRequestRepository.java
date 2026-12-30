package com.portfolio.procurement.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;

/**
 * Stateless JSON-cookie repository for OAuth2 authorization requests. Avoids HttpSession and Java
 * ObjectInputStream deserialization.
 */
public class HttpCookieOAuth2AuthorizationRequestRepository
        implements AuthorizationRequestRepository<OAuth2AuthorizationRequest> {

    private static final Logger log =
            LoggerFactory.getLogger(HttpCookieOAuth2AuthorizationRequestRepository.class);

    private final ObjectMapper objectMapper;
    private final boolean cookieSecure;

    public HttpCookieOAuth2AuthorizationRequestRepository(
            ObjectMapper objectMapper, boolean cookieSecure) {
        this.objectMapper = objectMapper;
        this.cookieSecure = cookieSecure;
    }

    @Override
    public OAuth2AuthorizationRequest loadAuthorizationRequest(HttpServletRequest request) {
        return AuthCookieSupport.readCookie(request, AuthCookieSupport.OAUTH_AUTH_REQ_COOKIE_NAME)
                .map(this::deserialize)
                .orElse(null);
    }

    @Override
    public void saveAuthorizationRequest(
            OAuth2AuthorizationRequest authorizationRequest,
            HttpServletRequest request,
            HttpServletResponse response) {
        if (authorizationRequest == null) {
            clearCookies(response);
            return;
        }
        String serialized = serialize(authorizationRequest);
        response.addHeader(
                HttpHeaders.SET_COOKIE,
                AuthCookieSupport.buildCookie(
                                AuthCookieSupport.OAUTH_AUTH_REQ_COOKIE_NAME,
                                serialized,
                                AuthCookieSupport.OAUTH_COOKIE_TTL,
                                cookieSecure)
                        .toString());

        String next = AuthCookieSupport.sanitizeNextRoute(request.getParameter("next"));
        response.addHeader(
                HttpHeaders.SET_COOKIE,
                AuthCookieSupport.buildCookie(
                                AuthCookieSupport.OAUTH_NEXT_COOKIE_NAME,
                                next,
                                AuthCookieSupport.OAUTH_COOKIE_TTL,
                                cookieSecure)
                        .toString());
    }

    @Override
    public OAuth2AuthorizationRequest removeAuthorizationRequest(
            HttpServletRequest request, HttpServletResponse response) {
        OAuth2AuthorizationRequest req = loadAuthorizationRequest(request);
        response.addHeader(
                HttpHeaders.SET_COOKIE,
                AuthCookieSupport.clearCookie(
                                AuthCookieSupport.OAUTH_AUTH_REQ_COOKIE_NAME, cookieSecure)
                        .toString());
        return req;
    }

    public String consumeNextRoute(HttpServletRequest request, HttpServletResponse response) {
        String next =
                AuthCookieSupport.readCookie(request, AuthCookieSupport.OAUTH_NEXT_COOKIE_NAME)
                        .map(AuthCookieSupport::sanitizeNextRoute)
                        .orElse("assistant");
        response.addHeader(
                HttpHeaders.SET_COOKIE,
                AuthCookieSupport.clearCookie(
                                AuthCookieSupport.OAUTH_NEXT_COOKIE_NAME, cookieSecure)
                        .toString());
        return next;
    }

    public void clearCookies(HttpServletResponse response) {
        response.addHeader(
                HttpHeaders.SET_COOKIE,
                AuthCookieSupport.clearCookie(
                                AuthCookieSupport.OAUTH_AUTH_REQ_COOKIE_NAME, cookieSecure)
                        .toString());
        response.addHeader(
                HttpHeaders.SET_COOKIE,
                AuthCookieSupport.clearCookie(
                                AuthCookieSupport.OAUTH_NEXT_COOKIE_NAME, cookieSecure)
                        .toString());
    }

    private String serialize(OAuth2AuthorizationRequest request) {
        try {
            StoredAuthRequest payload =
                    new StoredAuthRequest(
                            request.getAuthorizationUri(),
                            request.getClientId(),
                            request.getRedirectUri(),
                            request.getScopes() != null
                                    ? List.copyOf(request.getScopes())
                                    : List.of(),
                            request.getState(),
                            request.getAuthorizationRequestUri(),
                            stringMap(request.getAdditionalParameters()),
                            stringMap(request.getAttributes()));
            byte[] json = objectMapper.writeValueAsBytes(payload);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(json);
        } catch (Exception ex) {
            throw new IllegalStateException("Falha ao serializar OAuth2AuthorizationRequest", ex);
        }
    }

    private OAuth2AuthorizationRequest deserialize(String cookieValue) {
        try {
            byte[] json =
                    Base64.getUrlDecoder().decode(cookieValue.getBytes(StandardCharsets.UTF_8));
            StoredAuthRequest payload = objectMapper.readValue(json, StoredAuthRequest.class);
            Set<String> scopes =
                    payload.scopes() != null ? new LinkedHashSet<>(payload.scopes()) : Set.of();
            Map<String, Object> additionalParams =
                    payload.additionalParameters() != null
                            ? new LinkedHashMap<>(payload.additionalParameters())
                            : Map.of();
            Map<String, Object> attrs =
                    payload.attributes() != null
                            ? new LinkedHashMap<>(payload.attributes())
                            : Map.of();
            return OAuth2AuthorizationRequest.authorizationCode()
                    .authorizationUri(payload.authorizationUri())
                    .clientId(payload.clientId())
                    .redirectUri(payload.redirectUri())
                    .scopes(scopes)
                    .state(payload.state())
                    .authorizationRequestUri(payload.authorizationRequestUri())
                    .additionalParameters(additionalParams)
                    .attributes(attrs)
                    .build();
        } catch (IOException | IllegalArgumentException ex) {
            log.debug("Cookie OAuth2 invalido ignorado");
            return null;
        }
    }

    private Map<String, String> stringMap(Map<String, Object> source) {
        Map<String, String> result = new LinkedHashMap<>();
        if (source == null) {
            return result;
        }
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            if (entry.getKey() != null && entry.getValue() instanceof String value) {
                result.put(entry.getKey(), value);
            }
        }
        return result;
    }

    public record StoredAuthRequest(
            String authorizationUri,
            String clientId,
            String redirectUri,
            List<String> scopes,
            String state,
            String authorizationRequestUri,
            Map<String, String> additionalParameters,
            Map<String, String> attributes) {}
}
