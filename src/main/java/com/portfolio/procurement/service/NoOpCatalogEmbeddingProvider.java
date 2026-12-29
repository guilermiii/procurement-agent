package com.portfolio.procurement.service;

import com.portfolio.procurement.config.CatalogEmbeddingProperties;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Zero-cost embedding provider active when {@code procurement.embeddings.enabled=false}. */
@Component
@ConditionalOnProperty(
        name = "procurement.embeddings.enabled",
        havingValue = "false",
        matchIfMissing = true)
public class NoOpCatalogEmbeddingProvider implements CatalogEmbeddingProvider {

    private final CatalogEmbeddingProperties properties;

    public NoOpCatalogEmbeddingProvider(CatalogEmbeddingProperties properties) {
        this.properties = properties;
    }

    @Override
    public Optional<float[]> embed(String text) {
        return Optional.empty();
    }

    @Override
    public String model() {
        return properties.model();
    }
}
