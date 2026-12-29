package com.portfolio.procurement.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.procurement.rules.BusinessRule;
import com.portfolio.procurement.rules.RuleCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Lightweight, thread-safe, memory-bounded per-user fixed-window rate limiter protecting the
 * LLM-backed {@code POST /api/agent/orders*} endpoints.
 */
@BusinessRule(
        id = "RN-25",
        title = "Rate limit por usuario nos endpoints do agente",
        phase = "SSE",
        summary =
                "Limita requisicoes POST /api/agent/orders* em janela fixa com buckets limitados e resposta 429 UTF-8.",
        codes = {RuleCode.RATE_LIMIT_EXCEEDED})
public class AgentRateLimitFilter extends OncePerRequestFilter {

    public static final String RULE_RATE_LIMIT_EXCEEDED = RuleCode.RATE_LIMIT_EXCEEDED.code();
    private static final int DEFAULT_MAX_BUCKETS = 10_000;

    private static final Set<String> PROTECTED_PATHS =
            Set.of("/api/agent/orders", "/api/agent/orders/stream", "/api/agent/orders/confirm");

    private static final Logger log = LoggerFactory.getLogger(AgentRateLimitFilter.class);

    private final boolean enabled;
    private final int maxRequests;
    private final long windowMillis;
    private final int maxBuckets;
    private final Clock clock;
    private final ObjectMapper objectMapper;

    private final ConcurrentHashMap<String, WindowState> buckets = new ConcurrentHashMap<>();
    private final AtomicLong lastSweepMillis = new AtomicLong(0L);
    private final AtomicBoolean sweeping = new AtomicBoolean(false);

    public AgentRateLimitFilter(
            boolean enabled, int maxRequests, Duration window, ObjectMapper objectMapper) {
        this(enabled, maxRequests, window, DEFAULT_MAX_BUCKETS, Clock.systemUTC(), objectMapper);
    }

    AgentRateLimitFilter(
            boolean enabled,
            int maxRequests,
            Duration window,
            int maxBuckets,
            Clock clock,
            ObjectMapper objectMapper) {
        this.enabled = enabled;
        this.maxRequests = Math.max(1, maxRequests);
        this.windowMillis = Math.max(1_000L, window != null ? window.toMillis() : 60_000L);
        this.maxBuckets = Math.max(1, maxBuckets);
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!enabled) {
            return true;
        }
        if (!HttpMethod.POST.matches(request.getMethod())) {
            return true;
        }
        String path = request.getServletPath();
        return path == null || !PROTECTED_PATHS.contains(path);
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        long nowMillis = clock.millis();
        String key = resolveClientKey(request);
        evictStaleBucketsIfNeeded(nowMillis, key);

        WindowState updated =
                buckets.compute(
                        key,
                        (ignored, current) -> {
                            if (current == null
                                    || nowMillis - current.windowStartMillis() >= windowMillis) {
                                return new WindowState(nowMillis, 1);
                            }
                            return new WindowState(
                                    current.windowStartMillis(), current.count() + 1);
                        });

        if (updated.count() > maxRequests) {
            long remainingMillis =
                    Math.max(0L, (updated.windowStartMillis() + windowMillis) - nowMillis);
            long retryAfterSeconds = Math.max(1L, (remainingMillis + 999L) / 1_000L);
            log.warn(
                    "Agent rate limit exceeded key={} path={} count={} limit={} retryAfter={}s",
                    key,
                    request.getServletPath(),
                    updated.count(),
                    maxRequests,
                    retryAfterSeconds);
            writeRateLimitProblem(response, request.getRequestURI(), retryAfterSeconds);
            return;
        }

        filterChain.doFilter(request, response);
    }

    int trackedBucketCount() {
        return buckets.size();
    }

    private void evictStaleBucketsIfNeeded(long nowMillis, String incomingKey) {
        long lastSweep = lastSweepMillis.get();
        boolean intervalElapsed = nowMillis - lastSweep >= windowMillis;
        boolean overCapacity = buckets.size() >= maxBuckets && !buckets.containsKey(incomingKey);
        if (!intervalElapsed && !overCapacity) {
            return;
        }
        if (!sweeping.compareAndSet(false, true)) {
            return;
        }
        try {
            if (intervalElapsed) {
                lastSweepMillis.set(nowMillis);
            }
            buckets.entrySet()
                    .removeIf(
                            entry ->
                                    nowMillis - entry.getValue().windowStartMillis()
                                            >= windowMillis);
            if (buckets.size() >= maxBuckets && !buckets.containsKey(incomingKey)) {
                // Hard bound against memory exhaustion: evict oldest windows in a single linear
                // pass without sorting the entire map.
                evictOldestBuckets(buckets.size() - maxBuckets + 1, incomingKey);
            }
        } finally {
            sweeping.set(false);
        }
    }

    void evictOldestBuckets(int toDrop, String incomingKey) {
        if (toDrop <= 0) {
            return;
        }
        if (toDrop == 1) {
            String oldestKey = null;
            WindowState oldestState = null;
            for (Map.Entry<String, WindowState> entry : buckets.entrySet()) {
                String key = entry.getKey();
                if (key.equals(incomingKey)) {
                    continue;
                }
                WindowState state = entry.getValue();
                if (oldestState == null
                        || state.windowStartMillis() < oldestState.windowStartMillis()) {
                    oldestKey = key;
                    oldestState = state;
                }
            }
            if (oldestKey != null) {
                buckets.remove(oldestKey, oldestState);
            }
            return;
        }

        // Keep a bounded max-heap of the `toDrop` oldest entries (newest of the oldest on top).
        PriorityQueue<EvictionCandidate> oldestHeap =
                new PriorityQueue<>(
                        toDrop,
                        (a, b) ->
                                Long.compare(
                                        b.state().windowStartMillis(),
                                        a.state().windowStartMillis()));
        for (Map.Entry<String, WindowState> entry : buckets.entrySet()) {
            String key = entry.getKey();
            if (key.equals(incomingKey)) {
                continue;
            }
            WindowState state = entry.getValue();
            if (oldestHeap.size() < toDrop) {
                oldestHeap.offer(new EvictionCandidate(key, state));
            } else {
                EvictionCandidate newestCandidate = oldestHeap.peek();
                if (newestCandidate != null
                        && state.windowStartMillis()
                                < newestCandidate.state().windowStartMillis()) {
                    oldestHeap.poll();
                    oldestHeap.offer(new EvictionCandidate(key, state));
                }
            }
        }
        for (EvictionCandidate candidate : oldestHeap) {
            buckets.remove(candidate.key(), candidate.state());
        }
    }

    private String resolveClientKey(HttpServletRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof JwtAuthenticationToken jwtAuth) {
            String sub = jwtAuth.getToken() != null ? jwtAuth.getToken().getSubject() : null;
            if (sub != null && !sub.isBlank()) {
                return "user:" + sub.trim().toLowerCase(Locale.ROOT);
            }
        }
        if (auth != null && auth.isAuthenticated()) {
            String name = auth.getName();
            if (name != null && !name.isBlank() && !"anonymousUser".equalsIgnoreCase(name)) {
                return "user:" + name.trim().toLowerCase(Locale.ROOT);
            }
        }
        String remoteAddr = request.getRemoteAddr();
        return "ip:"
                + (remoteAddr != null && !remoteAddr.isBlank() ? remoteAddr.trim() : "unknown");
    }

    private void writeRateLimitProblem(
            HttpServletResponse response, String instance, long retryAfterSeconds)
            throws IOException {
        if (response.isCommitted()) {
            return;
        }
        ProblemDetail problem =
                ProblemDetail.forStatusAndDetail(
                        HttpStatus.TOO_MANY_REQUESTS,
                        "Limite de requisicoes ao agente excedido. Tente novamente em "
                                + retryAfterSeconds
                                + "s.");
        problem.setTitle("Too Many Requests");
        problem.setProperty("ruleTriggered", RULE_RATE_LIMIT_EXCEEDED);
        try {
            problem.setInstance(
                    URI.create(instance != null && !instance.isBlank() ? instance : "/"));
        } catch (IllegalArgumentException ex) {
            problem.setInstance(URI.create("/"));
        }
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfterSeconds));
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        objectMapper.writeValue(response.getWriter(), problem);
    }

    private record WindowState(long windowStartMillis, int count) {}

    private record EvictionCandidate(String key, WindowState state) {}
}
