package com.portfolio.procurement.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI 3 API-only contract metadata (no Swagger UI bundled to preserve strict CSP headers).
 * {@code GET /v3/api-docs} remains authenticated behind JWT in {@code SecurityConfig}.
 */
@Configuration
public class OpenApiConfig {

    public static final String BEARER_AUTH_SCHEME = "bearerAuth";

    @Bean
    public OpenAPI procurementOpenApi() {
        return new OpenAPI()
                .info(
                        new Info()
                                .title("IT Procurement Agent API")
                                .version("v1")
                                .description(
                                        "API deterministica e conversacional de compras corporativas de TI (regras RN-00..RN-27, RBAC JWT, idempotencia SHA-256, HITL/SoD, TTL e retencao LGPD)."))
                .addSecurityItem(new SecurityRequirement().addList(BEARER_AUTH_SCHEME))
                .components(
                        new Components()
                                .addSecuritySchemes(
                                        BEARER_AUTH_SCHEME,
                                        new SecurityScheme()
                                                .name(BEARER_AUTH_SCHEME)
                                                .type(SecurityScheme.Type.HTTP)
                                                .scheme("bearer")
                                                .bearerFormat("JWT")
                                                .description(
                                                        "Token JWT OAuth2 (claims sub, department_id e roles/scope/scp).")));
    }
}
