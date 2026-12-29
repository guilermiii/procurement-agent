package com.portfolio.procurement.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.portfolio.procurement.config.CatalogEmbeddingProperties;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * OpenAI-compatible HTTP embedding provider active when {@code
 * procurement.embeddings.enabled=true}. Uses {@link RestClient} directly to avoid coupling Spring
 * Boot autoconfiguration to a mandatory vector store bean in CI.
 */
@Component
@ConditionalOnProperty(name = "procurement.embeddings.enabled", havingValue = "true")
public class OpenAiCompatibleEmbeddingProvider implements CatalogEmbeddingProvider {

    private static final Logger log =
            LoggerFactory.getLogger(OpenAiCompatibleEmbeddingProvider.class);

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(5);

    private final CatalogEmbeddingProperties properties;
    private final RestClient restClient;

    public OpenAiCompatibleEmbeddingProvider(CatalogEmbeddingProperties properties) {
        this.properties = properties;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(CONNECT_TIMEOUT);
        requestFactory.setReadTimeout(READ_TIMEOUT);
        this.restClient =
                RestClient.builder()
                        .baseUrl(properties.baseUrl())
                        .requestFactory(requestFactory)
                        .build();
    }

    @Override
    public Optional<float[]> embed(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        if (properties.apiKey().isBlank()) {
            log.warn(
                    "Catalog embeddings are enabled but CATALOG_EMBEDDINGS_API_KEY is blank; skipping embedding request.");
            return Optional.empty();
        }

        EmbeddingRequest payload =
                new EmbeddingRequest(properties.model(), text, properties.dimensions());
        EmbeddingResponse response =
                restClient
                        .post()
                        .uri(properties.endpointPath())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.apiKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(payload)
                        .retrieve()
                        .body(EmbeddingResponse.class);

        if (response == null || response.data() == null || response.data().isEmpty()) {
            return Optional.empty();
        }
        List<Double> values = response.data().getFirst().embedding();
        if (values == null || values.isEmpty()) {
            return Optional.empty();
        }

        float[] vector = new float[values.size()];
        for (int i = 0; i < values.size(); i++) {
            Double v = values.get(i);
            vector[i] = v != null ? v.floatValue() : Float.NaN;
        }
        return Optional.of(vector);
    }

    @Override
    public String model() {
        return properties.model();
    }

    private record EmbeddingRequest(String model, String input, int dimensions) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record EmbeddingResponse(List<EmbeddingData> data) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record EmbeddingData(List<Double> embedding) {}
}
