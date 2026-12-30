package com.portfolio.procurement.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.procurement.model.FederatedUser;
import com.portfolio.procurement.service.FederatedUserService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

class FederatedSecurityUnitTest {

    private static final SecretKey TEST_KEY =
            new SecretKeySpec(
                    "unit-test-secret-key-at-least-32-bytes-long!!"
                            .getBytes(StandardCharsets.UTF_8),
                    "HmacSHA256");

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void sanitizesNextRouteAndBuildsHttpOnlyCookie() {
        assertThat(AuthCookieSupport.sanitizeNextRoute("ORDERS")).isEqualTo("orders");
        assertThat(AuthCookieSupport.sanitizeNextRoute("//evil.example")).isEqualTo("assistant");
        assertThat(AuthCookieSupport.sanitizeNextRoute("javascript:alert(1)"))
                .isEqualTo("assistant");
        assertThat(AuthCookieSupport.sanitizeNextRoute("")).isEqualTo("assistant");

        String header =
                AuthCookieSupport.buildSessionCookie("tok123", Duration.ofMinutes(30), true)
                        .toString();
        assertThat(header)
                .contains("pa_session=tok123")
                .contains("HttpOnly")
                .contains("Secure")
                .contains("SameSite=Lax");
    }

    @Test
    void jwtTokenServiceMintsDecodableToken() {
        JwtTokenService tokenService = new JwtTokenService(TEST_KEY, Duration.ofHours(1));
        FederatedUser user =
                new FederatedUser(
                        "GITHUB",
                        "42",
                        "alice@corp.com",
                        "Alice",
                        "alice.corp.com",
                        "TI",
                        "ROLE_IT_MANAGER",
                        Instant.now());

        JwtTokenService.MintedToken minted =
                tokenService.mintSessionToken(user, List.of("ROLE_IT_MANAGER"));
        Jwt decoded =
                NimbusJwtDecoder.withSecretKey(TEST_KEY)
                        .macAlgorithm(MacAlgorithm.HS256)
                        .build()
                        .decode(minted.token());

        assertThat(decoded.getSubject()).isEqualTo("alice.corp.com");
        assertThat(decoded.getClaimAsString("department_id")).isEqualTo("TI");
        assertThat(decoded.getClaimAsStringList("roles")).containsExactly("ROLE_IT_MANAGER");
        assertThat(decoded.getClaimAsString("provider")).isEqualTo("GITHUB");
    }

    @Test
    void cookieBearerTokenResolverPrioritizesHeaderAndSkipsPublicRoutes() {
        CookieBearerTokenResolver resolver = new CookieBearerTokenResolver();

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/orders");
        req.setCookies(new Cookie(AuthCookieSupport.SESSION_COOKIE_NAME, "cookie-jwt"));
        assertThat(resolver.resolve(req)).isEqualTo("cookie-jwt");

        req.addHeader(HttpHeaders.AUTHORIZATION, "Bearer header-jwt");
        assertThat(resolver.resolve(req)).isEqualTo("header-jwt");

        MockHttpServletRequest publicReq = new MockHttpServletRequest("GET", "/index.html");
        publicReq.setCookies(new Cookie(AuthCookieSupport.SESSION_COOKIE_NAME, "stale-cookie"));
        assertThat(resolver.resolve(publicReq)).isNull();
    }

    @Test
    void csrfOriginFilterBlocksCrossOriginCookieMutationsAndAllowsBearer() throws Exception {
        CsrfOriginFilter filter = new CsrfOriginFilter(objectMapper);
        FilterChain chain = mock(FilterChain.class);

        MockHttpServletRequest crossOrigin = new MockHttpServletRequest("POST", "/api/orders");
        crossOrigin.setScheme("http");
        crossOrigin.setServerName("localhost");
        crossOrigin.setServerPort(8088);
        crossOrigin.addHeader(HttpHeaders.ORIGIN, "https://evil.example");
        crossOrigin.setCookies(new Cookie(AuthCookieSupport.SESSION_COOKIE_NAME, "cookie-jwt"));
        MockHttpServletResponse crossResp = new MockHttpServletResponse();

        filter.doFilter(crossOrigin, crossResp, chain);
        assertThat(crossResp.getStatus()).isEqualTo(403);

        MockHttpServletRequest sameOrigin = new MockHttpServletRequest("POST", "/api/orders");
        sameOrigin.setScheme("http");
        sameOrigin.setServerName("localhost");
        sameOrigin.setServerPort(8088);
        sameOrigin.addHeader(HttpHeaders.ORIGIN, "http://localhost:8088");
        sameOrigin.setCookies(new Cookie(AuthCookieSupport.SESSION_COOKIE_NAME, "cookie-jwt"));
        MockHttpServletResponse sameResp = new MockHttpServletResponse();

        filter.doFilter(sameOrigin, sameResp, chain);
        assertThat(sameResp.getStatus()).isEqualTo(200);
    }

    @Test
    void cookieAuthRequestRepositoryRoundTripsAndClearsCookies() {
        HttpCookieOAuth2AuthorizationRequestRepository repo =
                new HttpCookieOAuth2AuthorizationRequestRepository(objectMapper, false);
        OAuth2AuthorizationRequest authReq =
                OAuth2AuthorizationRequest.authorizationCode()
                        .authorizationUri("https://github.com/login/oauth/authorize")
                        .clientId("cid")
                        .redirectUri("http://localhost:8088/login/oauth2/code/github")
                        .scopes(Set.of("read:user", "user:email"))
                        .state("state-123")
                        .build();

        MockHttpServletRequest saveReq =
                new MockHttpServletRequest("GET", "/oauth2/authorization/github");
        saveReq.setParameter("next", "orders");
        MockHttpServletResponse saveResp = new MockHttpServletResponse();
        repo.saveAuthorizationRequest(authReq, saveReq, saveResp);

        List<String> setCookies = saveResp.getHeaders(HttpHeaders.SET_COOKIE);
        assertThat(setCookies).hasSize(2);

        String authCookieVal = setCookies.get(0).split(";")[0].split("=", 2)[1];
        String nextCookieVal = setCookies.get(1).split(";")[0].split("=", 2)[1];

        MockHttpServletRequest loadReq =
                new MockHttpServletRequest("GET", "/login/oauth2/code/github");
        loadReq.setCookies(
                new Cookie(AuthCookieSupport.OAUTH_AUTH_REQ_COOKIE_NAME, authCookieVal),
                new Cookie(AuthCookieSupport.OAUTH_NEXT_COOKIE_NAME, nextCookieVal));
        MockHttpServletResponse loadResp = new MockHttpServletResponse();

        OAuth2AuthorizationRequest loaded = repo.removeAuthorizationRequest(loadReq, loadResp);
        assertThat(loaded).isNotNull();
        assertThat(loaded.getState()).isEqualTo("state-123");
        assertThat(repo.consumeNextRoute(loadReq, loadResp)).isEqualTo("orders");
    }

    @Test
    void oauthSuccessHandlerProvisionsUserMintsCookieAndHandlesDisabledAccount() throws Exception {
        FederatedUserService userService = mock(FederatedUserService.class);
        JwtTokenService tokenService = new JwtTokenService(TEST_KEY, Duration.ofHours(1));
        HttpCookieOAuth2AuthorizationRequestRepository repo =
                new HttpCookieOAuth2AuthorizationRequestRepository(objectMapper, false);
        FederatedOAuthSuccessHandler handler =
                new FederatedOAuthSuccessHandler(userService, tokenService, repo, false);

        FederatedUser user =
                new FederatedUser(
                        "GITHUB",
                        "77",
                        "octocat@users.noreply.github.com",
                        "octocat",
                        "octocat.users.noreply.github.com",
                        "TI",
                        "ROLE_EMPLOYEE",
                        Instant.now());
        when(userService.provisionOrUpdate(eq("GITHUB"), eq("77"), any(), eq("octocat")))
                .thenReturn(user);
        when(userService.parseRoles("ROLE_EMPLOYEE")).thenReturn(List.of("ROLE_EMPLOYEE"));

        DefaultOAuth2User principal =
                new DefaultOAuth2User(
                        List.of(new SimpleGrantedAuthority("ROLE_USER")),
                        Map.of("id", 77, "login", "octocat"),
                        "login");
        OAuth2AuthenticationToken authToken =
                new OAuth2AuthenticationToken(principal, principal.getAuthorities(), "github");

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/login/oauth2/code/github");
        req.setCookies(new Cookie(AuthCookieSupport.OAUTH_NEXT_COOKIE_NAME, "orders"));
        MockHttpServletResponse resp = new MockHttpServletResponse();
        handler.onAuthenticationSuccess(req, resp, authToken);

        assertThat(resp.getRedirectedUrl()).isEqualTo("/#orders");
        assertThat(resp.getHeaders(HttpHeaders.SET_COOKIE))
                .anyMatch(c -> c.startsWith("pa_session="));

        when(userService.provisionOrUpdate(eq("GITHUB"), eq("77"), any(), eq("octocat")))
                .thenThrow(new AccessDeniedException("Conta federada desativada"));
        MockHttpServletResponse disabledResp = new MockHttpServletResponse();
        handler.onAuthenticationSuccess(req, disabledResp, authToken);
        assertThat(disabledResp.getRedirectedUrl()).isEqualTo("/#login?error=account_disabled");
    }
}
