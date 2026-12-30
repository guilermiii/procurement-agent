package com.portfolio.procurement.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

/**
 * Routes JWT validation strictly by the issuer claim: tokens declaring the internal federated
 * issuer are validated exclusively by the HS256 federated decoder (with issuer validator), while
 * all other tokens are delegated to the configured external JWK Set / Issuer decoder.
 */
public class FederatedAwareJwtDecoder implements JwtDecoder {

    private final JwtDecoder federatedDecoder;
    private final JwtDecoder externalDecoder;
    private final ObjectMapper objectMapper;

    public FederatedAwareJwtDecoder(
            JwtDecoder federatedDecoder, JwtDecoder externalDecoder, ObjectMapper objectMapper) {
        this.federatedDecoder = federatedDecoder;
        this.externalDecoder = externalDecoder;
        this.objectMapper = objectMapper;
    }

    @Override
    public Jwt decode(String token) throws JwtException {
        if (hasFederatedIssuer(token)) {
            return federatedDecoder.decode(token);
        }
        return externalDecoder.decode(token);
    }

    private boolean hasFederatedIssuer(String token) {
        if (token == null) {
            return false;
        }
        int firstDot = token.indexOf('.');
        if (firstDot <= 0) {
            return false;
        }
        int secondDot = token.indexOf('.', firstDot + 1);
        if (secondDot <= firstDot + 1) {
            return false;
        }
        String payloadSegment = token.substring(firstDot + 1, secondDot);
        try {
            byte[] decoded =
                    Base64.getUrlDecoder().decode(payloadSegment.getBytes(StandardCharsets.UTF_8));
            JsonNode claims = objectMapper.readTree(decoded);
            JsonNode iss = claims.get("iss");
            return iss != null
                    && iss.isTextual()
                    && JwtTokenService.FEDERATED_ISSUER.equals(iss.asText());
        } catch (IOException | IllegalArgumentException ex) {
            return false;
        }
    }
}
