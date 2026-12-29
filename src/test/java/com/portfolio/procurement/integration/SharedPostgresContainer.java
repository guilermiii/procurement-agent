package com.portfolio.procurement.integration;

import java.util.Map;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * JVM-wide singleton PostgreSQL 17 (with pgvector) Testcontainer backed by tmpfs and tuned for
 * ephemeral test workloads so all integration tests reuse a single database container.
 */
public final class SharedPostgresContainer {

    private static final DockerImageName IMAGE =
            DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres");

    @SuppressWarnings("resource")
    public static final PostgreSQLContainer<?> INSTANCE =
            new PostgreSQLContainer<>(IMAGE)
                    .withTmpFs(Map.of("/var/lib/postgresql/data", "rw"))
                    .withCommand(
                            "postgres",
                            "-c",
                            "fsync=off",
                            "-c",
                            "synchronous_commit=off",
                            "-c",
                            "full_page_writes=off");

    static {
        INSTANCE.start();
    }

    private SharedPostgresContainer() {}

    public static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", INSTANCE::getJdbcUrl);
        registry.add("spring.datasource.username", INSTANCE::getUsername);
        registry.add("spring.datasource.password", INSTANCE::getPassword);
    }
}
