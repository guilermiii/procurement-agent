package com.portfolio.procurement.integration;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

public final class TestJwtHelper {

    public static final String TEST_SECRET = "test-secret-key-for-hs256-signing-minimum-32-bytes!";

    private static final JwtEncoder ENCODER =
            new NimbusJwtEncoder(
                    new ImmutableSecret<>(
                            new SecretKeySpec(
                                    TEST_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256")));

    private TestJwtHelper() {}

    public static String token(String subject, String departmentId, List<String> roles) {
        return token(subject, departmentId, roles, Instant.now().plusSeconds(600));
    }

    public static String expiredToken(String subject, String departmentId, List<String> roles) {
        return token(subject, departmentId, roles, Instant.now().minusSeconds(60));
    }

    public static String token(
            String subject, String departmentId, List<String> roles, Instant expiresAt) {
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        JwtClaimsSet claims =
                JwtClaimsSet.builder()
                        .subject(subject)
                        .issuedAt(expiresAt.minusSeconds(300))
                        .expiresAt(expiresAt)
                        .claim("department_id", departmentId)
                        .claim("roles", roles)
                        .build();
        return ENCODER.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }
}
