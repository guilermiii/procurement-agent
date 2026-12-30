package com.portfolio.procurement.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.procurement.model.FederatedUser;
import com.portfolio.procurement.service.FederatedAccountDisabledException;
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
import org.springframework.security.oauth2.jwt.JwtDecoder;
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
    void jwtTokenServiceMintsDecodableTokenWithFederatedIssuerAndRoutesProperly() {
        JwtTokenService tokenService = new JwtTokenService(TEST_KEY, Duration.ofHours(1));
        FederatedUser user =
                new FederatedUser(
                        "GITHUB",
                        "42",
                        "alice@corp.com",
                        "Alice",
                        "gh.42",
                        "TI",
                        "ROLE_IT_MANAGER",
                        Instant.now());

        JwtTokenService.MintedToken minted =
                tokenService.mintSessionToken(user, List.of("ROLE_IT_MANAGER"));
        JwtDecoder localDecoder =
                NimbusJwtDecoder.withSecretKey(TEST_KEY).macAlgorithm(MacAlgorithm.HS256).build();
        JwtDecoder externalDecoder = mock(JwtDecoder.class);
        FederatedAwareJwtDecoder router =
                new FederatedAwareJwtDecoder(localDecoder, externalDecoder, objectMapper);

        Jwt decoded = router.decode(minted.token());
        assertThat(decoded.getSubject()).isEqualTo("gh.42");
        assertThat(decoded.getIssuer()).hasToString(JwtTokenService.FEDERATED_ISSUER);
        assertThat(decoded.getClaimAsString("department_id")).isEqualTo("TI");
        assertThat(decoded.getClaimAsStringList("roles")).containsExactly("ROLE_IT_MANAGER");
        assertThat(decoded.getClaimAsString("provider")).isEqualTo("GITHUB");

        router.decode("header.eyJpc3MiOiJodHRwczovL2lkcC5leGFtcGxlLmNvbSJ9.sig");
        verify(externalDecoder).decode("header.eyJpc3MiOiJodHRwczovL2lkcC5leGFtcGxlLmNvbSJ9.sig");
    }

    @Test
    void securityConfigRejectsShortJwtSecretFailFast() {
        SecurityConfig config = new SecurityConfig(new JwtClaimExtractor(), objectMapper);
        FederatedAuthProperties props =
                new FederatedAuthProperties(true, false, false, Duration.ofHours(1));
        assertThatThrownBy(() -> config.jwtSigningKey(props, "too-short-secret"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32 bytes");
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
    void csrfOriginFilterFailsClosedWithoutOriginAndHandlesSecFetchSiteAndBlankBearer()
            throws Exception {
        CsrfOriginFilter filter = new CsrfOriginFilter(objectMapper);
        FilterChain chain = mock(FilterChain.class);

        // Missing Origin + Referer + Sec-Fetch-Site -> 403
        MockHttpServletRequest noOrigin = new MockHttpServletRequest("POST", "/api/orders");
        noOrigin.setCookies(new Cookie(AuthCookieSupport.SESSION_COOKIE_NAME, "cookie-jwt"));
        MockHttpServletResponse noOriginResp = new MockHttpServletResponse();
        filter.doFilter(noOrigin, noOriginResp, chain);
        assertThat(noOriginResp.getStatus()).isEqualTo(403);

        // Blank "Bearer   " must NOT exempt cookie mutation
        MockHttpServletRequest blankBearer = new MockHttpServletRequest("POST", "/api/orders");
        blankBearer.addHeader(HttpHeaders.AUTHORIZATION, "Bearer   ");
        blankBearer.setCookies(new Cookie(AuthCookieSupport.SESSION_COOKIE_NAME, "cookie-jwt"));
        MockHttpServletResponse blankBearerResp = new MockHttpServletResponse();
        filter.doFilter(blankBearer, blankBearerResp, chain);
        assertThat(blankBearerResp.getStatus()).isEqualTo(403);

        // Origin: null -> 403
        MockHttpServletRequest nullOrigin = new MockHttpServletRequest("POST", "/api/orders");
        nullOrigin.addHeader(HttpHeaders.ORIGIN, "null");
        nullOrigin.setCookies(new Cookie(AuthCookieSupport.SESSION_COOKIE_NAME, "cookie-jwt"));
        MockHttpServletResponse nullOriginResp = new MockHttpServletResponse();
        filter.doFilter(nullOrigin, nullOriginResp, chain);
        assertThat(nullOriginResp.getStatus()).isEqualTo(403);

        // Sec-Fetch-Site: cross-site -> 403
        MockHttpServletRequest crossSite = new MockHttpServletRequest("POST", "/api/orders");
        crossSite.addHeader("Sec-Fetch-Site", "cross-site");
        crossSite.setCookies(new Cookie(AuthCookieSupport.SESSION_COOKIE_NAME, "cookie-jwt"));
        MockHttpServletResponse crossSiteResp = new MockHttpServletResponse();
        filter.doFilter(crossSite, crossSiteResp, chain);
        assertThat(crossSiteResp.getStatus()).isEqualTo(403);

        // Sec-Fetch-Site: same-origin without Origin -> 200
        MockHttpServletRequest sameSiteFetch = new MockHttpServletRequest("POST", "/api/orders");
        sameSiteFetch.addHeader("Sec-Fetch-Site", "same-origin");
        sameSiteFetch.setCookies(new Cookie(AuthCookieSupport.SESSION_COOKIE_NAME, "cookie-jwt"));
        MockHttpServletResponse sameSiteResp = new MockHttpServletResponse();
        filter.doFilter(sameSiteFetch, sameSiteResp, chain);
        assertThat(sameSiteResp.getStatus()).isEqualTo(200);
    }

    @Test
    void cookieAuthRequestRepositorySignsWithHmacAndRejectsTampering() {
        HttpCookieOAuth2AuthorizationRequestRepository repo =
                new HttpCookieOAuth2AuthorizationRequestRepository(objectMapper, TEST_KEY, false);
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

        // Tampered HMAC signature is rejected
        MockHttpServletRequest tamperedReq =
                new MockHttpServletRequest("GET", "/login/oauth2/code/github");
        tamperedReq.setCookies(
                new Cookie(
                        AuthCookieSupport.OAUTH_AUTH_REQ_COOKIE_NAME,
                        authCookieVal.substring(0, authCookieVal.length() - 2) + "AA"));
        assertThat(repo.loadAuthorizationRequest(tamperedReq)).isNull();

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
    void oauthSuccessHandlerValidatesGoogleEmailVerifiedAndSeparatesErrorCodes() throws Exception {
        FederatedUserService userService = mock(FederatedUserService.class);
        JwtTokenService tokenService = new JwtTokenService(TEST_KEY, Duration.ofHours(1));
        HttpCookieOAuth2AuthorizationRequestRepository repo =
                new HttpCookieOAuth2AuthorizationRequestRepository(objectMapper, TEST_KEY, false);
        FederatedOAuthSuccessHandler handler =
                new FederatedOAuthSuccessHandler(userService, tokenService, repo, false);

        FederatedUser user =
                new FederatedUser(
                        "GOOGLE",
                        "g-99",
                        null,
                        "Unverified Google",
                        "gg.g-99",
                        "TI",
                        "ROLE_EMPLOYEE",
                        Instant.now());
        when(userService.provisionOrUpdate(eq("GOOGLE"), eq("g-99"), eq(null), eq("Unverified")))
                .thenReturn(user);
        when(userService.parseRoles("ROLE_EMPLOYEE")).thenReturn(List.of("ROLE_EMPLOYEE"));

        DefaultOAuth2User googleUnverified =
                new DefaultOAuth2User(
                        List.of(new SimpleGrantedAuthority("ROLE_USER")),
                        Map.of(
                                "sub",
                                "g-99",
                                "name",
                                "Unverified",
                                "email",
                                "spoof@corp.com",
                                "email_verified",
                                false),
                        "sub");
        OAuth2AuthenticationToken googleAuth =
                new OAuth2AuthenticationToken(
                        googleUnverified, googleUnverified.getAuthorities(), "google");

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/login/oauth2/code/google");
        req.setCookies(new Cookie(AuthCookieSupport.OAUTH_NEXT_COOKIE_NAME, "orders"));
        MockHttpServletResponse resp = new MockHttpServletResponse();
        handler.onAuthenticationSuccess(req, resp, googleAuth);

        assertThat(resp.getRedirectedUrl()).isEqualTo("/#orders");
        assertThat(resp.getHeaders(HttpHeaders.SET_COOKIE))
                .anyMatch(c -> c.startsWith("pa_session="));

        when(userService.provisionOrUpdate(eq("GOOGLE"), eq("g-99"), any(), any()))
                .thenThrow(new FederatedAccountDisabledException("Desativada"));
        MockHttpServletResponse disabledResp = new MockHttpServletResponse();
        handler.onAuthenticationSuccess(req, disabledResp, googleAuth);
        assertThat(disabledResp.getRedirectedUrl()).isEqualTo("/#login?error=account_disabled");

        when(userService.provisionOrUpdate(eq("GOOGLE"), eq("g-99"), any(), any()))
                .thenThrow(new AccessDeniedException("Outro erro"));
        MockHttpServletResponse otherErrResp = new MockHttpServletResponse();
        handler.onAuthenticationSuccess(req, otherErrResp, googleAuth);
        assertThat(otherErrResp.getRedirectedUrl()).isEqualTo("/#login?error=oauth_failed");

        NoOpOAuth2AuthorizedClientRepository noOp = new NoOpOAuth2AuthorizedClientRepository();
        noOp.saveAuthorizedClient(null, googleAuth, req, resp);
        Object loadedClient = noOp.loadAuthorizedClient("google", googleAuth, req);
        assertThat(loadedClient).isNull();
    }
}
