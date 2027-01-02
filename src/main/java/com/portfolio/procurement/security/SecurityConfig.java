package com.portfolio.procurement.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.procurement.model.FederatedUser;
import com.portfolio.procurement.rules.BusinessRule;
import com.portfolio.procurement.service.FederatedUserService;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer.CacheControlConfig;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoders;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.header.HeaderWriter;
import org.springframework.security.web.header.writers.DelegatingRequestMatcherHeaderWriter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.security.web.util.matcher.NegatedRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@BusinessRule(
        id = "RN-00",
        title = "Autenticacao OAuth2/JWT stateless e RBAC",
        phase = "SECURITY",
        summary =
                "Exige JWT valido em /api/**, aplica RBAC para aprovacoes, cadastros e Prometheus, e mantem CSP restritiva.")
@BusinessRule(
        id = "RN-28",
        title = "Bloqueio estrito de endpoints gerenciais para perfil operacional",
        phase = "SECURITY",
        summary =
                "Restringe GET /api/budgets/**, /api/inventory/**, /api/suppliers/** e /api/audit/** a papeis privilegiados (403 para operacional).")
public class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final JwtClaimExtractor jwtClaimExtractor;
    private final ObjectMapper objectMapper;

    public SecurityConfig(JwtClaimExtractor jwtClaimExtractor, ObjectMapper objectMapper) {
        this.jwtClaimExtractor = jwtClaimExtractor;
        this.objectMapper = objectMapper;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            AuthenticationEntryPoint authenticationEntryPoint,
            AccessDeniedHandler accessDeniedHandler,
            FederatedAuthProperties federatedAuthProperties,
            FederatedUserService federatedUserService,
            JwtTokenService jwtTokenService,
            SecretKey jwtSigningKey,
            @Value("${procurement.agent.rate-limit.enabled:true}") boolean rateLimitEnabled,
            @Value("${procurement.agent.rate-limit.max-requests:30}") int rateLimitMaxRequests,
            @Value("${procurement.agent.rate-limit.window:PT1M}") Duration rateLimitWindow)
            throws Exception {
        AgentRateLimitFilter agentRateLimitFilter =
                new AgentRateLimitFilter(
                        rateLimitEnabled, rateLimitMaxRequests, rateLimitWindow, objectMapper);
        CsrfOriginFilter csrfOriginFilter = new CsrfOriginFilter(objectMapper);
        CookieBearerTokenResolver cookieBearerTokenResolver = new CookieBearerTokenResolver();
        HttpCookieOAuth2AuthorizationRequestRepository authRequestRepository =
                new HttpCookieOAuth2AuthorizationRequestRepository(
                        objectMapper, jwtSigningKey, federatedAuthProperties.cookieSecure());
        NoOpOAuth2AuthorizedClientRepository noOpAuthorizedClientRepository =
                new NoOpOAuth2AuthorizedClientRepository();
        FederatedOAuthSuccessHandler oauthSuccessHandler =
                new FederatedOAuthSuccessHandler(
                        federatedUserService,
                        jwtTokenService,
                        authRequestRepository,
                        federatedAuthProperties.cookieSecure());
        RequestMatcher publicStaticAssetsMatcher =
                new OrRequestMatcher(
                        new AntPathRequestMatcher("/styles/**", HttpMethod.GET.name()),
                        new AntPathRequestMatcher("/styles/**", HttpMethod.HEAD.name()),
                        new AntPathRequestMatcher("/js/**", HttpMethod.GET.name()),
                        new AntPathRequestMatcher("/js/**", HttpMethod.HEAD.name()));
        RequestMatcher noStoreRoutesMatcher = new NegatedRequestMatcher(publicStaticAssetsMatcher);
        // Spring Security's CacheControlHeadersWriter backs off if ResourceHttpRequestHandler
        // already wrote a Cache-Control header (e.g. for / and /index.html via
        // spring.web.resources.cache.cachecontrol.*). Overwrite explicitly for non-static routes.
        HeaderWriter noStoreHeaderWriter =
                (request, response) -> {
                    response.setHeader(
                            HttpHeaders.CACHE_CONTROL,
                            "no-cache, no-store, max-age=0, must-revalidate");
                    response.setHeader(HttpHeaders.PRAGMA, "no-cache");
                    response.setHeader(HttpHeaders.EXPIRES, "0");
                };
        http.csrf(AbstractHttpConfigurer::disable)
                .headers(
                        headers ->
                                headers.cacheControl(CacheControlConfig::disable)
                                        .addHeaderWriter(
                                                new DelegatingRequestMatcherHeaderWriter(
                                                        noStoreRoutesMatcher, noStoreHeaderWriter))
                                        .contentSecurityPolicy(
                                                csp ->
                                                        csp.policyDirectives(
                                                                "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; font-src 'self'; frame-ancestors 'none'; base-uri 'self'; form-action 'self'"))
                                        .referrerPolicy(
                                                referrer ->
                                                        referrer.policy(
                                                                ReferrerPolicyHeaderWriter
                                                                        .ReferrerPolicy
                                                                        .NO_REFERRER))
                                        .permissionsPolicyHeader(
                                                permissions ->
                                                        permissions.policy(
                                                                "camera=(), microphone=(), geolocation=()")))
                .sessionManagement(
                        session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(
                        auth ->
                                auth.dispatcherTypeMatchers(
                                                DispatcherType.ERROR, DispatcherType.ASYNC)
                                        .permitAll()
                                        .requestMatchers(
                                                "/",
                                                "/index.html",
                                                "/styles/**",
                                                "/js/**",
                                                "/api/auth/providers",
                                                "/api/auth/logout",
                                                "/oauth2/**",
                                                "/login/oauth2/**",
                                                "/actuator/health",
                                                "/actuator/health/liveness",
                                                "/actuator/health/readiness")
                                        .permitAll()
                                        .requestMatchers("/actuator/prometheus", "/actuator/info")
                                        .hasAnyRole("OPS", "ADMIN")
                                        .requestMatchers("/api/approvals/**")
                                        .hasAnyRole("IT_COORDINATOR", "IT_MANAGER", "IT_DIRECTOR")
                                        .requestMatchers(
                                                HttpMethod.POST,
                                                "/api/catalog/inclusion-requests/*/triage")
                                        .hasAnyRole("IT_DIRECTOR", "ADMIN")
                                        .requestMatchers(
                                                HttpMethod.POST, "/api/catalog/inclusion-requests")
                                        .authenticated()
                                        .requestMatchers(
                                                HttpMethod.GET, "/api/catalog/inclusion-requests")
                                        .authenticated()
                                        .requestMatchers(
                                                HttpMethod.POST,
                                                "/api/suppliers/**",
                                                "/api/catalog/**")
                                        .hasAnyRole("IT_DIRECTOR", "ADMIN")
                                        .requestMatchers(
                                                HttpMethod.PATCH,
                                                "/api/suppliers/**",
                                                "/api/catalog/**")
                                        .hasAnyRole("IT_DIRECTOR", "ADMIN")
                                        .requestMatchers(
                                                HttpMethod.GET,
                                                "/api/budgets/**",
                                                "/api/inventory/**",
                                                "/api/suppliers/**",
                                                "/api/audit/**")
                                        .hasAnyRole(
                                                "IT_COORDINATOR",
                                                "IT_MANAGER",
                                                "IT_DIRECTOR",
                                                "ADMIN",
                                                "OPS")
                                        .requestMatchers("/api/**")
                                        .authenticated()
                                        .anyRequest()
                                        .authenticated())
                .oauth2ResourceServer(
                        oauth2 ->
                                oauth2.bearerTokenResolver(cookieBearerTokenResolver)
                                        .jwt(
                                                jwt ->
                                                        jwt.jwtAuthenticationConverter(
                                                                jwtAuthenticationConverter(
                                                                        federatedUserService)))
                                        .authenticationEntryPoint(authenticationEntryPoint)
                                        .accessDeniedHandler(accessDeniedHandler))
                .addFilterBefore(csrfOriginFilter, BearerTokenAuthenticationFilter.class)
                .addFilterAfter(agentRateLimitFilter, BearerTokenAuthenticationFilter.class)
                .exceptionHandling(
                        ex ->
                                ex.authenticationEntryPoint(authenticationEntryPoint)
                                        .accessDeniedHandler(accessDeniedHandler));
        if (federatedAuthProperties.githubEnabled() || federatedAuthProperties.googleEnabled()) {
            http.oauth2Login(
                    oauth2 ->
                            oauth2.authorizedClientRepository(noOpAuthorizedClientRepository)
                                    .authorizationEndpoint(
                                            endpoint ->
                                                    endpoint.authorizationRequestRepository(
                                                            authRequestRepository))
                                    .successHandler(oauthSuccessHandler)
                                    .failureHandler(
                                            (request, response, exception) -> {
                                                log.warn(
                                                        "Falha no login federado OAuth2: {}",
                                                        exception.getMessage());
                                                authRequestRepository.clearCookies(response);
                                                response.sendRedirect("/#login?error=oauth_failed");
                                            }));
        }
        return http.build();
    }

    private Converter<Jwt, AbstractAuthenticationToken> jwtAuthenticationConverter(
            FederatedUserService federatedUserService) {
        return new Converter<>() {
            @Override
            public AbstractAuthenticationToken convert(Jwt jwt) {
                String provider = jwt.getClaimAsString("provider");
                if ("GITHUB".equalsIgnoreCase(provider) || "GOOGLE".equalsIgnoreCase(provider)) {
                    Optional<FederatedUser> userOpt =
                            federatedUserService.findByAppSubject(jwt.getSubject());
                    if (userOpt.isEmpty() || !userOpt.get().isActive()) {
                        throw new DisabledException("Conta federada desativada ou removida");
                    }
                    FederatedUser user = userOpt.get();
                    List<GrantedAuthority> freshAuthorities =
                            federatedUserService.parseRoles(user.getRolesCsv()).stream()
                                    .<GrantedAuthority>map(SimpleGrantedAuthority::new)
                                    .toList();
                    return new JwtAuthenticationToken(jwt, freshAuthorities, user.getAppSubject());
                }
                Collection<GrantedAuthority> authorities =
                        jwtClaimExtractor.extractAuthorities(jwt);
                return new JwtAuthenticationToken(jwt, authorities, jwt.getSubject());
            }
        };
    }

    @Bean
    public AuthenticationEntryPoint authenticationEntryPoint(
            FederatedAuthProperties federatedAuthProperties) {
        return (request, response, authException) -> {
            String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
            if ((authHeader == null || authHeader.isBlank())
                    && !CookieBearerTokenResolver.shouldSkipCookieResolution(
                            request.getRequestURI())
                    && AuthCookieSupport.readCookie(request, AuthCookieSupport.SESSION_COOKIE_NAME)
                            .isPresent()) {
                response.addHeader(
                        HttpHeaders.SET_COOKIE,
                        AuthCookieSupport.clearSessionCookie(federatedAuthProperties.cookieSecure())
                                .toString());
            }
            writeProblemDetail(
                    response,
                    HttpStatus.UNAUTHORIZED,
                    "Unauthorized",
                    authException.getMessage() != null
                            ? authException.getMessage()
                            : "Autenticacao JWT obrigatoria",
                    request.getRequestURI());
        };
    }

    @Bean
    public AccessDeniedHandler accessDeniedHandler() {
        return (request, response, accessDeniedException) ->
                writeProblemDetail(
                        response,
                        HttpStatus.FORBIDDEN,
                        "Forbidden",
                        accessDeniedException.getMessage() != null
                                ? accessDeniedException.getMessage()
                                : "Permissao insuficiente",
                        request.getRequestURI());
    }

    @Bean
    public SecretKey jwtSigningKey(
            FederatedAuthProperties federatedAuthProperties,
            @Value("${procurement.security.jwt.secret:}") String secret) {
        boolean ssoEnabled =
                federatedAuthProperties.githubEnabled() || federatedAuthProperties.googleEnabled();
        if (secret != null && !secret.isBlank()) {
            byte[] keyBytes = secret.getBytes(StandardCharsets.UTF_8);
            if (keyBytes.length < 32) {
                throw new IllegalStateException(
                        "JWT_SECRET deve ter pelo menos 32 bytes (256 bits) para HS256");
            }
            if (ssoEnabled && !federatedAuthProperties.cookieSecure()) {
                log.warn(
                        "SSO federado ativo com AUTH_COOKIE_SECURE=false (aceitavel apenas em dev local HTTP)");
            }
            return new SecretKeySpec(keyBytes, "HmacSHA256");
        }
        if (ssoEnabled) {
            log.warn(
                    "SSO federado ativo sem JWT_SECRET persistente; usando chave HS256 efemera (sessoes serao perdidas em restart/replicas)");
        } else {
            log.warn(
                    "Nenhuma chave JWT_SECRET definida; gerando chave HS256 efemera compartilhada para este processo");
        }
        byte[] randomKey = new byte[32];
        SECURE_RANDOM.nextBytes(randomKey);
        return new SecretKeySpec(randomKey, "HmacSHA256");
    }

    @Bean
    public JwtTokenService jwtTokenService(
            SecretKey jwtSigningKey, FederatedAuthProperties federatedAuthProperties) {
        return new JwtTokenService(jwtSigningKey, federatedAuthProperties.sessionTtl());
    }

    @Bean
    @ConditionalOnMissingBean(JwtDecoder.class)
    public JwtDecoder jwtDecoder(
            SecretKey jwtSigningKey,
            FederatedAuthProperties federatedAuthProperties,
            @Value("${procurement.security.jwt.jwk-set-uri:}") String jwkSetUri,
            @Value("${procurement.security.jwt.issuer-uri:}") String issuerUri,
            @Value("${procurement.security.jwt.secret:}") String secret) {
        NimbusJwtDecoder localDecoder =
                NimbusJwtDecoder.withSecretKey(jwtSigningKey)
                        .macAlgorithm(MacAlgorithm.HS256)
                        .build();
        boolean ssoEnabled =
                federatedAuthProperties.githubEnabled() || federatedAuthProperties.googleEnabled();

        JwtDecoder externalDecoder = null;
        if (jwkSetUri != null && !jwkSetUri.isBlank()) {
            log.info("Configurando JwtDecoder externo via JWK Set URI");
            externalDecoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri.trim()).build();
        } else if (issuerUri != null && !issuerUri.isBlank()) {
            log.info("Configurando JwtDecoder externo via Issuer URI");
            externalDecoder = JwtDecoders.fromIssuerLocation(issuerUri.trim());
        }

        if (externalDecoder != null) {
            if (ssoEnabled) {
                log.info(
                        "Roteando JWTs federados (iss={}) para HS256 e demais tokens para IdP externo",
                        JwtTokenService.FEDERATED_ISSUER);
                localDecoder.setJwtValidator(
                        JwtValidators.createDefaultWithIssuer(JwtTokenService.FEDERATED_ISSUER));
                return new FederatedAwareJwtDecoder(localDecoder, externalDecoder, objectMapper);
            }
            return externalDecoder;
        }
        if (secret != null && !secret.isBlank()) {
            log.info("Configurando JwtDecoder via HS256 secret");
        }
        return localDecoder;
    }

    private void writeProblemDetail(
            HttpServletResponse response,
            HttpStatus status,
            String title,
            String detail,
            String instance)
            throws IOException {
        if (response.isCommitted()) {
            log.debug(
                    "Skipping ProblemDetail write because response is already committed status={}",
                    status.value());
            return;
        }
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        try {
            problem.setInstance(
                    URI.create(instance != null && !instance.isBlank() ? instance : "/"));
        } catch (IllegalArgumentException ex) {
            log.debug("Invalid request URI for ProblemDetail instance; falling back to '/'");
            problem.setInstance(URI.create("/"));
        }
        response.setStatus(status.value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        objectMapper.writeValue(response.getWriter(), problem);
    }
}
