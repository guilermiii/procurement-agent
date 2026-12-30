package com.portfolio.procurement.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;

/**
 * Stateless HMAC-SHA256 signed JSON-cookie repository for OAuth2 authorization requests. Avoids
 * HttpSession and Java ObjectInputStream deserialization while preventing cookie tampering.
 */
public final class HttpCookieOAuth2AuthorizationRequestRepository
        implements AuthorizationRequestRepository<OAuth2AuthorizationRequest> {

    private static final Logger log =
            LoggerFactory.getLogger(HttpCookieOAuth2AuthorizationRequestRepository.class);
    private static final String HMAC_ALG = "HmacSHA256";
    private static final int MAX_COOKIE_LENGTH = 3800;

    private final ObjectMapper objectMapper;
    private final SecretKey macKey;
    private final boolean cookieSecure;

    public HttpCookieOAuth2AuthorizationRequestRepository(
            ObjectMapper objectMapper, SecretKey signingKey, boolean cookieSecure) {
        this.objectMapper = objectMapper;
        this.macKey = deriveCookieKey(signingKey);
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
        if (serialized.length() > MAX_COOKIE_LENGTH) {
            throw new IllegalStateException("Cookie OAuth2 excedeu o limite seguro de 3800 bytes");
        }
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
            // Omit redundant authorizationRequestUri (already encoded by builder fields) to stay
            // compact.
            StoredAuthRequest payload =
                    new StoredAuthRequest(
                            request.getAuthorizationUri(),
                            request.getClientId(),
                            request.getRedirectUri(),
                            request.getScopes() != null
                                    ? List.copyOf(request.getScopes())
                                    : List.of(),
                            request.getState(),
                            stringMap(request.getAdditionalParameters()),
                            stringMap(request.getAttributes()));
            byte[] json = objectMapper.writeValueAsBytes(payload);
            String body = Base64.getUrlEncoder().withoutPadding().encodeToString(json);
            String sig = sign(body);
            return body + "." + sig;
        } catch (IOException ex) {
            throw new IllegalStateException("Falha ao serializar OAuth2AuthorizationRequest", ex);
        }
    }

    private OAuth2AuthorizationRequest deserialize(String cookieValue) {
        if (cookieValue == null || cookieValue.length() > MAX_COOKIE_LENGTH) {
            return null;
        }
        int dot = cookieValue.indexOf('.');
        if (dot <= 0 || dot == cookieValue.length() - 1) {
            log.debug("Cookie OAuth2 sem assinatura HMAC ignorado");
            return null;
        }
        String body = cookieValue.substring(0, dot);
        String providedSig = cookieValue.substring(dot + 1);
        String expectedSig = sign(body);
        if (!MessageDigest.isEqual(
                providedSig.getBytes(StandardCharsets.UTF_8),
                expectedSig.getBytes(StandardCharsets.UTF_8))) {
            log.warn("Cookie OAuth2 com assinatura HMAC invalida rejeitado");
            return null;
        }
        try {
            byte[] json = Base64.getUrlDecoder().decode(body.getBytes(StandardCharsets.UTF_8));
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
                    .additionalParameters(additionalParams)
                    .attributes(attrs)
                    .build();
        } catch (IOException | IllegalArgumentException ex) {
            log.debug("Cookie OAuth2 invalido ignorado");
            return null;
        }
    }

    private String sign(String data) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALG);
            mac.init(macKey);
            byte[] raw = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        } catch (NoSuchAlgorithmException | InvalidKeyException ex) {
            throw new IllegalStateException("Falha ao assinar cookie OAuth2", ex);
        }
    }

    private SecretKey deriveCookieKey(SecretKey baseKey) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update("procurement-oauth2-cookie-v1:".getBytes(StandardCharsets.UTF_8));
            byte[] derived = digest.digest(baseKey.getEncoded());
            return new SecretKeySpec(derived, HMAC_ALG);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Algoritmo SHA-256 indisponivel", ex);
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
            Map<String, String> additionalParameters,
            Map<String, String> attributes) {}
}
