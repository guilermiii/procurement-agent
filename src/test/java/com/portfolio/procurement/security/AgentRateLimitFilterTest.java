package com.portfolio.procurement.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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

    @Test
    void overCapacityEvictsExpiredFirstThenOldestActiveBucket() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-29T10:00:00Z"));
        AgentRateLimitFilter filter =
                new AgentRateLimitFilter(true, 1, Duration.ofMinutes(1), 3, clock, objectMapper);

        // User oldest starts at t=0
        assertThat(execute(filter, "POST", "/api/agent/orders", "oldest").getStatus())
                .isEqualTo(HttpStatus.OK.value());

        // User middle starts at t=10s
        clock.advance(Duration.ofSeconds(10));
        assertThat(execute(filter, "POST", "/api/agent/orders", "middle").getStatus())
                .isEqualTo(HttpStatus.OK.value());

        // User newest starts at t=20s (bucket count is now 3 == maxBuckets)
        clock.advance(Duration.ofSeconds(10));
        assertThat(execute(filter, "POST", "/api/agent/orders", "newest").getStatus())
                .isEqualTo(HttpStatus.OK.value());
        assertThat(filter.trackedBucketCount()).isEqualTo(3);

        // 4th distinct user at t=25s triggers overCapacity sweep:
        // none expired yet, so "oldest" must be evicted while "middle" and "newest" remain
        clock.advance(Duration.ofSeconds(5));
        assertThat(execute(filter, "POST", "/api/agent/orders", "fourth").getStatus())
                .isEqualTo(HttpStatus.OK.value());
        assertThat(filter.trackedBucketCount()).isEqualTo(3);

        // "middle" and "newest" must still be rate-limited (429)
        assertThat(execute(filter, "POST", "/api/agent/orders", "middle").getStatus())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
        assertThat(execute(filter, "POST", "/api/agent/orders", "newest").getStatus())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());

        // "oldest" was evicted, so it gets a fresh bucket (200)
        // First advance slightly? No, fourth is newest, so oldest triggers another eviction
        assertThat(execute(filter, "POST", "/api/agent/orders", "oldest").getStatus())
                .isEqualTo(HttpStatus.OK.value());
    }

    @Test
    void overCapacityDropsMultipleOldestEntriesInSinglePassWithoutExceedingBound()
            throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-29T10:00:00Z"));
        AgentRateLimitFilter filter =
                new AgentRateLimitFilter(true, 1, Duration.ofMinutes(1), 5, clock, objectMapper);

        // Fill 5 buckets at staggered timestamps: u1 (oldest) .. u5 (newest)
        for (int i = 1; i <= 5; i++) {
            assertThat(execute(filter, "POST", "/api/agent/orders", "u" + i).getStatus())
                    .isEqualTo(HttpStatus.OK.value());
            clock.advance(Duration.ofSeconds(5));
        }
        assertThat(filter.trackedBucketCount()).isEqualTo(5);

        // Incoming u6 triggers linear eviction of u1 (oldest) while keeping u2..u5
        assertThat(execute(filter, "POST", "/api/agent/orders", "u6").getStatus())
                .isEqualTo(HttpStatus.OK.value());
        assertThat(filter.trackedBucketCount()).isEqualTo(5);

        // u2..u5 remain tracked and rate-limited
        for (int i = 2; i <= 5; i++) {
            assertThat(execute(filter, "POST", "/api/agent/orders", "u" + i).getStatus())
                    .isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
        }

        // u1 was evicted so it gets a fresh bucket (evicting u2 now)
        assertThat(execute(filter, "POST", "/api/agent/orders", "u1").getStatus())
                .isEqualTo(HttpStatus.OK.value());
        assertThat(filter.trackedBucketCount()).isEqualTo(5);

        // Directly verify multi-drop helper keeps the exact newest (maxBuckets - 1) entries
        java.lang.reflect.Method evict =
                AgentRateLimitFilter.class.getDeclaredMethod(
                        "evictStaleBucketsIfNeeded", long.class, String.class);
        evict.setAccessible(true);
        java.lang.reflect.Field maxBucketsField =
                AgentRateLimitFilter.class.getDeclaredField("maxBuckets");
        maxBucketsField.setAccessible(true);
        maxBucketsField.setInt(filter, 3);
        evict.invoke(filter, clock.instant().toEpochMilli(), "u-new");
        assertThat(filter.trackedBucketCount()).isEqualTo(2);
        // After u1 evicted u2, buckets held u3 (t=10s), u4 (t=15s), u5 (t=20s), u6 (t=25s), u1
        // (t=25s).
        // Dropping 3 oldest entries must retain u6 and u1 (both t=25s).
        assertThat(execute(filter, "POST", "/api/agent/orders", "u6").getStatus())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
        assertThat(execute(filter, "POST", "/api/agent/orders", "u1").getStatus())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
    }

    @Test
    void overCapacityEvictionPrefersExpiredBucketsOverActiveOnes() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-29T10:00:00Z"));
        AgentRateLimitFilter filter =
                new AgentRateLimitFilter(true, 1, Duration.ofSeconds(30), 2, clock, objectMapper);

        assertThat(execute(filter, "POST", "/api/agent/orders", "expired-user").getStatus())
                .isEqualTo(HttpStatus.OK.value());

        clock.advance(Duration.ofSeconds(20));
        assertThat(execute(filter, "POST", "/api/agent/orders", "active-user").getStatus())
                .isEqualTo(HttpStatus.OK.value());

        // At t=35s, "expired-user" is expired (35s >= 30s) while "active-user" is still active (15s
        // < 30s)
        clock.advance(Duration.ofSeconds(15));
        assertThat(execute(filter, "POST", "/api/agent/orders", "new-user").getStatus())
                .isEqualTo(HttpStatus.OK.value());
        assertThat(filter.trackedBucketCount()).isEqualTo(2);

        // "active-user" must remain tracked and rate-limited
        assertThat(execute(filter, "POST", "/api/agent/orders", "active-user").getStatus())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
    }

    @Test
    void concurrentRequestsUnderOverCapacityStayBoundedAndThreadSafe() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-29T10:00:00Z"));
        int maxBuckets = 16;
        AgentRateLimitFilter filter =
                new AgentRateLimitFilter(
                        true, 2, Duration.ofMinutes(1), maxBuckets, clock, objectMapper);

        int threads = 12;
        int requestsPerThread = 20;
        CountDownLatch startLatch = new CountDownLatch(1);
        AtomicInteger okCount = new AtomicInteger();
        AtomicInteger limitedCount = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();

        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            for (int t = 0; t < threads; t++) {
                final int threadId = t;
                futures.add(
                        executor.submit(
                                () -> {
                                    startLatch.await();
                                    try {
                                        for (int r = 0; r < requestsPerThread; r++) {
                                            String user = "user-" + ((threadId * 100) + r);
                                            int status =
                                                    execute(
                                                                    filter,
                                                                    "POST",
                                                                    "/api/agent/orders",
                                                                    user)
                                                            .getStatus();
                                            if (status == HttpStatus.OK.value()) {
                                                okCount.incrementAndGet();
                                            } else if (status
                                                    == HttpStatus.TOO_MANY_REQUESTS.value()) {
                                                limitedCount.incrementAndGet();
                                            } else {
                                                throw new AssertionError(
                                                        "Unexpected status: " + status);
                                            }
                                        }
                                    } finally {
                                        SecurityContextHolder.clearContext();
                                    }
                                    return null;
                                }));
            }
            startLatch.countDown();
            for (Future<?> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
        }

        assertThat(okCount.get() + limitedCount.get()).isEqualTo(threads * requestsPerThread);
        // Under heavy concurrent burst with single-flight sweeping, bucket map stays small and
        // bounded.
        assertThat(filter.trackedBucketCount()).isLessThanOrEqualTo(maxBuckets + threads);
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
