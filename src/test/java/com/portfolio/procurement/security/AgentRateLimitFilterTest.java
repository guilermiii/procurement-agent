package com.portfolio.procurement.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class AgentRateLimitFilterTest {

    private final ObjectMapper objectMapper =
            new ObjectMapper().addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class);

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void enforcesPerUserLimitWithoutAffectingOtherUsersAndResetsAfterWindow() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-29T10:00:00Z"));
        AgentRateLimitFilter filter =
                new AgentRateLimitFilter(true, 2, Duration.ofMinutes(1), 100, clock, objectMapper);

        // User A: 2 requests pass
        assertThat(execute(filter, "POST", "/api/agent/orders", "alice").getStatus())
                .isEqualTo(HttpStatus.OK.value());
        assertThat(execute(filter, "POST", "/api/agent/orders/stream", "alice").getStatus())
                .isEqualTo(HttpStatus.OK.value());

        // User A: 3rd request hits 429 ProblemDetail + Retry-After
        MockHttpServletResponse limited =
                execute(filter, "POST", "/api/agent/orders/confirm", "Alice ");
        assertThat(limited.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
        assertThat(limited.getContentType()).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        assertThat(limited.getHeader(HttpHeaders.RETRY_AFTER)).isNotBlank();
        long retryAfter = Long.parseLong(limited.getHeader(HttpHeaders.RETRY_AFTER));
        assertThat(retryAfter).isBetween(1L, 60L);

        JsonNode body = objectMapper.readTree(limited.getContentAsString());
        assertThat(body.get("status").asInt()).isEqualTo(429);
        assertThat(body.get("title").asText()).isEqualTo("Too Many Requests");
        assertThat(body.get("ruleTriggered").asText())
                .isEqualTo(AgentRateLimitFilter.RULE_RATE_LIMIT_EXCEEDED);

        // User B is unaffected
        assertThat(execute(filter, "POST", "/api/agent/orders", "bob").getStatus())
                .isEqualTo(HttpStatus.OK.value());
        assertThat(execute(filter, "POST", "/api/agent/orders", "bob").getStatus())
                .isEqualTo(HttpStatus.OK.value());

        // Advance clock past window: User A is allowed again
        clock.advance(Duration.ofMinutes(1));
        assertThat(execute(filter, "POST", "/api/agent/orders", "alice").getStatus())
                .isEqualTo(HttpStatus.OK.value());
    }

    @Test
    void ignoresNonProtectedPathsAndNonPostMethodsAndDisabledFlag() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-29T10:00:00Z"));
        AgentRateLimitFilter strictFilter =
                new AgentRateLimitFilter(true, 1, Duration.ofMinutes(1), 100, clock, objectMapper);

        for (int i = 0; i < 3; i++) {
            assertThat(execute(strictFilter, "GET", "/api/agent/orders", "alice").getStatus())
                    .isEqualTo(HttpStatus.OK.value());
            assertThat(execute(strictFilter, "POST", "/api/orders", "alice").getStatus())
                    .isEqualTo(HttpStatus.OK.value());
            assertThat(execute(strictFilter, "GET", "/api/budgets", "alice").getStatus())
                    .isEqualTo(HttpStatus.OK.value());
        }

        AgentRateLimitFilter disabledFilter =
                new AgentRateLimitFilter(false, 1, Duration.ofMinutes(1), 100, clock, objectMapper);
        for (int i = 0; i < 3; i++) {
            assertThat(execute(disabledFilter, "POST", "/api/agent/orders", "alice").getStatus())
                    .isEqualTo(HttpStatus.OK.value());
        }
    }

    @Test
    void evictsStaleBucketsAndFallsBackToRemoteAddrWhenUnauthenticated() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-29T10:00:00Z"));
        AgentRateLimitFilter filter =
                new AgentRateLimitFilter(true, 1, Duration.ofSeconds(30), 2, clock, objectMapper);

        SecurityContextHolder.clearContext();
        MockHttpServletRequest req1 = new MockHttpServletRequest("POST", "/api/agent/orders");
        req1.setServletPath("/api/agent/orders");
        req1.setRemoteAddr("10.0.0.1");
        MockHttpServletResponse resp1 = new MockHttpServletResponse();
        filter.doFilter(req1, resp1, new MockFilterChain());
        assertThat(resp1.getStatus()).isEqualTo(HttpStatus.OK.value());

        MockHttpServletResponse resp2 = new MockHttpServletResponse();
        filter.doFilter(req1, resp2, new MockFilterChain());
        assertThat(resp2.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());

        // Advance past window and hit with a different IP -> stale bucket gets evicted
        clock.advance(Duration.ofSeconds(31));
        assertThat(execute(filter, "POST", "/api/agent/orders", "carol").getStatus())
                .isEqualTo(HttpStatus.OK.value());
        assertThat(filter.trackedBucketCount()).isEqualTo(1);
    }

    private MockHttpServletResponse execute(
            AgentRateLimitFilter filter, String method, String path, String subject)
            throws Exception {
        Jwt jwt =
                Jwt.withTokenValue("token-" + subject)
                        .header("alg", "none")
                        .subject(subject)
                        .claim("department_id", "TI")
                        .build();
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new JwtAuthenticationToken(
                                jwt,
                                List.of(new SimpleGrantedAuthority("ROLE_EMPLOYEE")),
                                subject));

        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setServletPath(path);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> current;

        MutableClock(Instant initial) {
            this.current = new AtomicReference<>(initial);
        }

        void advance(Duration duration) {
            current.updateAndGet(instant -> instant.plus(duration));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }
}
