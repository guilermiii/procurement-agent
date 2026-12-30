package com.portfolio.procurement.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.portfolio.procurement.model.FederatedUser;
import com.portfolio.procurement.repository.FederatedUserRepository;
import com.portfolio.procurement.security.AuthCookieSupport;
import com.portfolio.procurement.security.JwtTokenService;
import com.portfolio.procurement.service.FederatedUserService;
import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class FederatedAuthIntegrationTest extends AbstractPostgresIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private FederatedUserService federatedUserService;
    @Autowired private FederatedUserRepository federatedUserRepository;
    @Autowired private JwtTokenService jwtTokenService;
    @Autowired private JdbcTemplate jdbcTemplate;

    @Test
    void exposesProvidersPubliclyAndLogoutClearsSessionCookie() throws Exception {
        mockMvc.perform(get("/api/auth/providers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.github").value(false))
                .andExpect(jsonPath("$.google").value(false));

        mockMvc.perform(post("/api/auth/logout"))
                .andExpect(status().isNoContent())
                .andExpect(
                        header().string(
                                        HttpHeaders.SET_COOKIE,
                                        org.hamcrest.Matchers.containsString("Max-Age=0")));
    }

    @Test
    void authenticatesMeViaBearerAndCookiePrioritizesAdminAndPreservesCookieOnSkippedDocs()
            throws Exception {
        String token = TestJwtHelper.token("fed.alice", "TI", List.of("EMPLOYEE", "ADMIN"));

        mockMvc.perform(get("/api/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        mockMvc.perform(get("/api/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.sub").value("fed.alice"))
                .andExpect(jsonPath("$.primaryRole").value("ADMIN"));

        mockMvc.perform(
                        get("/api/auth/me")
                                .cookie(new Cookie(AuthCookieSupport.SESSION_COOKIE_NAME, token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sub").value("fed.alice"));

        mockMvc.perform(
                        get("/api/auth/me")
                                .cookie(
                                        new Cookie(
                                                AuthCookieSupport.SESSION_COOKIE_NAME,
                                                "invalid-cookie")))
                .andExpect(status().isUnauthorized())
                .andExpect(
                        header().string(
                                        HttpHeaders.SET_COOKIE,
                                        org.hamcrest.Matchers.containsString("Max-Age=0")));

        // Valid cookie must NOT be cleared when hitting a skipped route like /v3/api-docs
        mockMvc.perform(
                        get("/v3/api-docs")
                                .cookie(new Cookie(AuthCookieSupport.SESSION_COOKIE_NAME, token)))
                .andExpect(status().isUnauthorized())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));

        // Public root still loads cleanly even with stale invalid cookie
        mockMvc.perform(
                        get("/").cookie(
                                        new Cookie(
                                                AuthCookieSupport.SESSION_COOKIE_NAME,
                                                "invalid-cookie")))
                .andExpect(status().isOk());
    }

    @Test
    void enforcesRevocationOnActiveFederatedCookieAndForwardedHeadersForCsrf() throws Exception {
        FederatedUser user =
                federatedUserService.provisionOrUpdate(
                        "GITHUB", "gh-revoke-1", "revoke@corp.com", "Revoke User");
        String fedToken = jwtTokenService.mintSessionToken(user, List.of("ROLE_EMPLOYEE")).token();

        mockMvc.perform(
                        get("/api/auth/me")
                                .cookie(
                                        new Cookie(
                                                AuthCookieSupport.SESSION_COOKIE_NAME, fedToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sub").value(user.getAppSubject()));

        // Behind TLS-terminating reverse proxy: forwarded https origin matches cleanly
        mockMvc.perform(
                        post("/api/orders")
                                .cookie(new Cookie(AuthCookieSupport.SESSION_COOKIE_NAME, fedToken))
                                .header("X-Forwarded-Proto", "https")
                                .header("X-Forwarded-Host", "app.example.com")
                                .header(HttpHeaders.ORIGIN, "https://app.example.com")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"itemName\":\"mouse\",\"quantity\":1}"))
                .andExpect(status().isBadRequest()); // Passed CSRF & auth; failed missing
        // Idempotency-Key

        // Disable account in DB -> already-issued cookie is revoked immediately
        jdbcTemplate.update("UPDATE federated_users SET active = FALSE WHERE id = ?", user.getId());
        mockMvc.perform(
                        get("/api/auth/me")
                                .cookie(
                                        new Cookie(
                                                AuthCookieSupport.SESSION_COOKIE_NAME, fedToken)))
                .andExpect(status().isUnauthorized())
                .andExpect(
                        header().string(
                                        HttpHeaders.SET_COOKIE,
                                        org.hamcrest.Matchers.containsString("Max-Age=0")));

        // Verify cross-origin cookie mutation is blocked with 403
        String bearerCookie = TestJwtHelper.token("fed.csrf", "TI", List.of("EMPLOYEE"));
        mockMvc.perform(
                        post("/api/orders")
                                .cookie(
                                        new Cookie(
                                                AuthCookieSupport.SESSION_COOKIE_NAME,
                                                bearerCookie))
                                .header(HttpHeaders.ORIGIN, "https://attacker.example")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"itemName\":\"mouse\",\"quantity\":1}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void handlesConcurrentFirstLoginProvisioningWithoutError() throws Exception {
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Callable<FederatedUser> loginTask =
                    () ->
                            federatedUserService.provisionOrUpdate(
                                    "GOOGLE", "gg-race-42", "race@corp.com", "Race User");
            Future<FederatedUser> f1 = pool.submit(loginTask);
            Future<FederatedUser> f2 = pool.submit(loginTask);

            FederatedUser u1 = f1.get();
            FederatedUser u2 = f2.get();
            assertThat(u1.getId()).isEqualTo(u2.getId());
            assertThat(
                            federatedUserRepository.findByProviderAndProviderSubject(
                                    "GOOGLE", "gg-race-42"))
                    .isPresent();
        }
    }
}
