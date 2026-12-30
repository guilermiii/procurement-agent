package com.portfolio.procurement.security;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.oauth2.client.CommonOAuth2Provider;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;

@Configuration
public class FederatedOAuthConfig {

    private static final Logger log = LoggerFactory.getLogger(FederatedOAuthConfig.class);

    @Bean
    public FederatedAuthProperties federatedAuthProperties(
            @Value("${procurement.security.auth.cookie-secure:false}") boolean cookieSecure,
            @Value("${procurement.security.auth.session-ttl:PT1H}") Duration sessionTtl,
            @Value("${procurement.security.auth.github.client-id:}") String githubClientId,
            @Value("${procurement.security.auth.github.client-secret:}") String githubClientSecret,
            @Value("${procurement.security.auth.google.client-id:}") String googleClientId,
            @Value("${procurement.security.auth.google.client-secret:}")
                    String googleClientSecret) {
        boolean githubEnabled = isConfigured(githubClientId, githubClientSecret);
        boolean googleEnabled = isConfigured(googleClientId, googleClientSecret);
        log.info(
                "Provedores federados OAuth2: github={}, google={}, cookieSecure={}",
                githubEnabled,
                googleEnabled,
                cookieSecure);
        return new FederatedAuthProperties(githubEnabled, googleEnabled, cookieSecure, sessionTtl);
    }

    @Bean
    public ClientRegistrationRepository clientRegistrationRepository(
            @Value("${procurement.security.auth.github.client-id:}") String githubClientId,
            @Value("${procurement.security.auth.github.client-secret:}") String githubClientSecret,
            @Value("${procurement.security.auth.google.client-id:}") String googleClientId,
            @Value("${procurement.security.auth.google.client-secret:}")
                    String googleClientSecret) {
        List<ClientRegistration> registrations = new ArrayList<>();
        if (isConfigured(githubClientId, githubClientSecret)) {
            registrations.add(
                    CommonOAuth2Provider.GITHUB
                            .getBuilder("github")
                            .clientId(githubClientId.trim())
                            .clientSecret(githubClientSecret.trim())
                            .scope("read:user", "user:email")
                            .build());
        }
        if (isConfigured(googleClientId, googleClientSecret)) {
            registrations.add(
                    CommonOAuth2Provider.GOOGLE
                            .getBuilder("google")
                            .clientId(googleClientId.trim())
                            .clientSecret(googleClientSecret.trim())
                            .scope("openid", "profile", "email")
                            .build());
        }
        if (registrations.isEmpty()) {
            // Returning a repository that resolves nothing prevents Spring Boot from failing
            // startup
            // when neither provider is configured in local/CI environments.
            return registrationId -> null;
        }
        return new InMemoryClientRegistrationRepository(registrations);
    }

    private static boolean isConfigured(String clientId, String clientSecret) {
        return clientId != null
                && !clientId.isBlank()
                && clientSecret != null
                && !clientSecret.isBlank();
    }
}
