package com.portfolio.procurement.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties for feature-flagged pgvector catalog embeddings (PROCU-37 / RF-10A).
 * Disabled by default so CI and local development run with zero external embedding cost.
 */
@ConfigurationProperties(prefix = "procurement.embeddings")
public record CatalogEmbeddingProperties(
        boolean enabled,
        String model,
        int dimensions,
        int batchSize,
        String baseUrl,
        String apiKey,
        String endpointPath,
        Boolean sendDimensions) {

    public static final String DEFAULT_MODEL = "text-embedding-3-small";
    public static final int DEFAULT_DIMENSIONS = 1536;
    public static final int DEFAULT_BATCH_SIZE = 50;
    public static final String DEFAULT_BASE_URL = "https://api.openai.com";
    public static final String DEFAULT_ENDPOINT_PATH = "/v1/embeddings";

    public CatalogEmbeddingProperties {
        if (model == null || model.isBlank()) {
            model = DEFAULT_MODEL;
        }
        if (dimensions <= 0) {
            dimensions = DEFAULT_DIMENSIONS;
        }
        if (batchSize <= 0) {
            batchSize = DEFAULT_BATCH_SIZE;
        }
        if (baseUrl == null || baseUrl.isBlank()) {
            baseUrl = DEFAULT_BASE_URL;
        }
        if (apiKey == null) {
            apiKey = "";
        }
        if (endpointPath == null || endpointPath.isBlank()) {
            endpointPath = DEFAULT_ENDPOINT_PATH;
        }
        if (sendDimensions == null) {
            sendDimensions = Boolean.TRUE;
        }
    }

    public boolean shouldSendDimensions() {
        return Boolean.TRUE.equals(sendDimensions);
    }

    public static CatalogEmbeddingProperties disabled() {
        return new CatalogEmbeddingProperties(
                false,
                DEFAULT_MODEL,
                DEFAULT_DIMENSIONS,
                DEFAULT_BATCH_SIZE,
                DEFAULT_BASE_URL,
                "",
                DEFAULT_ENDPOINT_PATH,
                Boolean.TRUE);
    }

    @Override
    public String toString() {
        return "CatalogEmbeddingProperties[enabled="
                + enabled
                + ", model="
                + model
                + ", dimensions="
                + dimensions
                + ", batchSize="
                + batchSize
                + ", baseUrl="
                + baseUrl
                + ", apiKey="
                + (apiKey.isBlank() ? "<empty>" : "<redacted>")
                + ", endpointPath="
                + endpointPath
                + ", sendDimensions="
                + sendDimensions
                + "]";
    }
}
