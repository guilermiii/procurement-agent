package com.portfolio.procurement.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.portfolio.procurement.config.CatalogEmbeddingProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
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
    private static final Duration DEFAULT_BATCH_READ_TIMEOUT = Duration.ofSeconds(15);

    private final CatalogEmbeddingProperties properties;
    private final RestClient restClient;
    private final RestClient batchRestClient;

    @Autowired
    public OpenAiCompatibleEmbeddingProvider(
            CatalogEmbeddingProperties properties,
            @Value("${procurement.embeddings.batch-read-timeout:15s}") Duration batchReadTimeout) {
        this(
                properties,
                RestClient.builder().requestFactory(createRequestFactory(READ_TIMEOUT)),
                RestClient.builder()
                        .requestFactory(
                                createRequestFactory(resolveBatchReadTimeout(batchReadTimeout))));
    }

    OpenAiCompatibleEmbeddingProvider(
            CatalogEmbeddingProperties properties, RestClient.Builder restClientBuilder) {
        this(properties, restClientBuilder, restClientBuilder);
    }

    OpenAiCompatibleEmbeddingProvider(
            CatalogEmbeddingProperties properties,
            RestClient.Builder restClientBuilder,
            RestClient.Builder batchRestClientBuilder) {
        this.properties = properties;
        this.restClient = restClientBuilder.baseUrl(properties.baseUrl()).build();
        this.batchRestClient = batchRestClientBuilder.baseUrl(properties.baseUrl()).build();
    }

    private static Duration resolveBatchReadTimeout(Duration configured) {
        if (configured == null || configured.isZero() || configured.isNegative()) {
            return DEFAULT_BATCH_READ_TIMEOUT;
        }
        return configured;
    }

    private static SimpleClientHttpRequestFactory createRequestFactory(Duration readTimeout) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(CONNECT_TIMEOUT);
        requestFactory.setReadTimeout(readTimeout);
        return requestFactory;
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

        Integer dimensions = properties.shouldSendDimensions() ? properties.dimensions() : null;
        EmbeddingRequest payload = new EmbeddingRequest(properties.model(), text, dimensions);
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
        EmbeddingData first = response.data().getFirst();
        return first == null ? Optional.empty() : toOptionalVector(first.embedding());
    }

    @Override
    public List<Optional<float[]>> embedBatch(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        List<Optional<float[]>> results =
                new ArrayList<>(Collections.nCopies(texts.size(), Optional.empty()));
        if (properties.apiKey().isBlank()) {
            log.warn(
                    "Catalog embeddings are enabled but CATALOG_EMBEDDINGS_API_KEY is blank; skipping batch embedding request.");
            return results;
        }

        List<String> requestTexts = new ArrayList<>(texts.size());
        List<Integer> originalIndices = new ArrayList<>(texts.size());
        for (int i = 0; i < texts.size(); i++) {
            String text = texts.get(i);
            if (text != null && !text.isBlank()) {
                requestTexts.add(text);
                originalIndices.add(i);
            }
        }
        if (requestTexts.isEmpty()) {
            return results;
        }

        Integer dimensions = properties.shouldSendDimensions() ? properties.dimensions() : null;
        BatchEmbeddingRequest payload =
                new BatchEmbeddingRequest(properties.model(), requestTexts, dimensions);

        List<Optional<float[]>> resolved;
        try {
            EmbeddingResponse response =
                    batchRestClient
                            .post()
                            .uri(properties.endpointPath())
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.apiKey())
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(payload)
                            .retrieve()
                            .body(EmbeddingResponse.class);

            Optional<List<Optional<float[]>>> parsed =
                    parseBatchResponse(response, requestTexts.size());
            if (parsed.isPresent()) {
                resolved = parsed.get();
            } else {
                log.warn(
                        "Invalid batch embedding response for {} item(s); falling back to sequential embedding calls.",
                        requestTexts.size());
                resolved = fallbackEmbedIndividually(requestTexts);
            }
        } catch (RuntimeException ex) {
            log.warn(
                    "Batch embedding request failed for {} item(s): {}; falling back to sequential embedding calls.",
                    requestTexts.size(),
                    ex.getMessage());
            resolved = fallbackEmbedIndividually(requestTexts);
        }

        for (int i = 0; i < originalIndices.size(); i++) {
            results.set(originalIndices.get(i), resolved.get(i));
        }
        return results;
    }

    private Optional<List<Optional<float[]>>> parseBatchResponse(
            EmbeddingResponse response, int expectedSize) {
        if (response == null || response.data() == null || response.data().size() != expectedSize) {
            return Optional.empty();
        }
        List<EmbeddingData> data = response.data();
        boolean anyNull = false;
        boolean anyNonNull = false;
        for (EmbeddingData item : data) {
            if (item == null) {
                return Optional.empty();
            }
            if (item.index() == null) {
                anyNull = true;
            } else {
                anyNonNull = true;
            }
        }
        if (anyNull && anyNonNull) {
            return Optional.empty();
        }

        List<Optional<float[]>> vectors = new ArrayList<>(Collections.nCopies(expectedSize, null));
        if (anyNull) {
            for (int i = 0; i < expectedSize; i++) {
                vectors.set(i, toOptionalVector(data.get(i).embedding()));
            }
            return Optional.of(vectors);
        }

        for (EmbeddingData item : data) {
            int idx = item.index();
            if (idx < 0 || idx >= expectedSize || vectors.get(idx) != null) {
                return Optional.empty();
            }
            vectors.set(idx, toOptionalVector(item.embedding()));
        }
        return Optional.of(vectors);
    }

    private List<Optional<float[]>> fallbackEmbedIndividually(List<String> texts) {
        List<Optional<float[]>> results = new ArrayList<>(texts.size());
        for (String text : texts) {
            try {
                results.add(embed(text));
            } catch (RuntimeException ex) {
                log.warn(
                        "Embedding fallback failed for item during batch recovery: {}",
                        ex.getMessage());
                results.add(Optional.empty());
            }
        }
        return results;
    }

    private static Optional<float[]> toOptionalVector(List<Double> values) {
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

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record EmbeddingRequest(String model, String input, Integer dimensions) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record BatchEmbeddingRequest(String model, List<String> input, Integer dimensions) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record EmbeddingResponse(List<EmbeddingData> data) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record EmbeddingData(Integer index, List<Double> embedding) {}
}
