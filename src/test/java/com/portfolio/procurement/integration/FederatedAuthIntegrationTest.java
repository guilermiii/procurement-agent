package com.portfolio.procurement.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.portfolio.procurement.model.FederatedUser;
import com.portfolio.procurement.security.AuthCookieSupport;
import com.portfolio.procurement.service.FederatedUserService;
import jakarta.servlet.http.Cookie;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class FederatedAuthIntegrationTest extends AbstractPostgresIntegrationTest {

    @Autowired private MockMvc mockMvc;

    @Autowired private FederatedUserService federatedUserService;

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
    void authenticatesMeViaBearerAndHttpOnlyCookieAndHealsInvalidCookie() throws Exception {
        String token = TestJwtHelper.token("fed.alice", "TI", List.of("IT_MANAGER"));

        mockMvc.perform(get("/api/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        mockMvc.perform(get("/api/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.sub").value("fed.alice"))
                .andExpect(jsonPath("$.primaryRole").value("IT_MANAGER"));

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

        // Public root still loads cleanly even with stale invalid cookie
        mockMvc.perform(
                        get("/").cookie(
                                        new Cookie(
                                                AuthCookieSupport.SESSION_COOKIE_NAME,
                                                "invalid-cookie")))
                .andExpect(status().isOk());
    }

    @Test
    void blocksCrossOriginCookieMutationAndPersistsFederatedUser() throws Exception {
        String token = TestJwtHelper.token("fed.csrf", "TI", List.of("EMPLOYEE"));
        mockMvc.perform(
                        post("/api/orders")
                                .cookie(new Cookie(AuthCookieSupport.SESSION_COOKIE_NAME, token))
                                .header(HttpHeaders.ORIGIN, "https://attacker.example")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"itemName\":\"mouse\",\"quantity\":1}"))
                .andExpect(status().isForbidden());

        FederatedUser user =
                federatedUserService.provisionOrUpdate(
                        "GITHUB", "gh-1001", "dev.user@corp.com", "Dev User");
        assertThat(user.getId()).isNotNull();
        assertThat(user.getDepartmentId()).isEqualTo("TI");
        assertThat(user.getRolesCsv()).isEqualTo("ROLE_EMPLOYEE");
    }
}
