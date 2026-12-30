package com.portfolio.procurement.security;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.portfolio.procurement.model.FederatedUser;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import javax.crypto.SecretKey;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

public class JwtTokenService {

    public static final String FEDERATED_ISSUER = "https://procurement-agent.internal/federated";

    private final JwtEncoder jwtEncoder;
    private final Duration sessionTtl;

    public JwtTokenService(SecretKey signingKey, Duration sessionTtl) {
        this.jwtEncoder = new NimbusJwtEncoder(new ImmutableSecret<>(signingKey));
        this.sessionTtl =
                sessionTtl != null && !sessionTtl.isNegative() && !sessionTtl.isZero()
                        ? sessionTtl
                        : Duration.ofHours(1);
    }

    public MintedToken mintSessionToken(FederatedUser user, List<String> roles) {
        Instant now = Instant.now();
        Instant expiresAt = now.plus(sessionTtl);

        JwtClaimsSet.Builder claims =
                JwtClaimsSet.builder()
                        .issuer(FEDERATED_ISSUER)
                        .subject(user.getAppSubject())
                        .issuedAt(now)
                        .expiresAt(expiresAt)
                        .claim(JwtClaimExtractor.CLAIM_DEPARTMENT_ID, user.getDepartmentId())
                        .claim(JwtClaimExtractor.CLAIM_ROLES, roles)
                        .claim("provider", user.getProvider())
                        .claim("name", user.getDisplayName());
        if (user.getEmail() != null && !user.getEmail().isBlank()) {
            claims.claim("email", user.getEmail());
        }

        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        String tokenValue =
                jwtEncoder
                        .encode(JwtEncoderParameters.from(header, claims.build()))
                        .getTokenValue();
        return new MintedToken(tokenValue, expiresAt, sessionTtl);
    }

    public record MintedToken(String token, Instant expiresAt, Duration maxAge) {}
}
