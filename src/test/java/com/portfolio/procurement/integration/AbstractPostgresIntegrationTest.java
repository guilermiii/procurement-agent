package com.portfolio.procurement.integration;

import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Base class for integration tests that share the singleton PostgreSQL 17 Testcontainer and the
 * unified {@code test} profile so Spring Boot can reuse contexts across test classes.
 */
@Testcontainers(disabledWithoutDocker = true)
@ActiveProfiles("test")
public abstract class AbstractPostgresIntegrationTest {

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        SharedPostgresContainer.registerProperties(registry);
    }
}
