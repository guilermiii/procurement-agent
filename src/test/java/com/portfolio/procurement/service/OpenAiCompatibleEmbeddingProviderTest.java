package com.portfolio.procurement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.portfolio.procurement.config.CatalogEmbeddingProperties;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

class OpenAiCompatibleEmbeddingProviderTest {

    @Test
    void returnsEmptyWithoutHttpCallWhenTextOrApiKeyBlank() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        OpenAiCompatibleEmbeddingProvider noKeyProvider =
                new OpenAiCompatibleEmbeddingProvider(props("", true), builder);

        assertThat(noKeyProvider.embed("monitor 27")).isEmpty();
        assertThat(noKeyProvider.embed("   ")).isEmpty();
        assertThat(noKeyProvider.embed(null)).isEmpty();
        server.verify();
    }

    @Test
    void sendsDimensionsWhenConfiguredAndParsesEmbeddingVector() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://embed.local/v1/embeddings"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer test-api-key"))
                .andExpect(
                        content()
                                .json(
                                        """
                                        {
                                          "model": "text-embedding-3-small",
                                          "input": "monitor 27",
                                          "dimensions": 1536
                                        }
                                        """))
                .andRespond(
                        withSuccess(
                                """
                                {"data":[{"embedding":[0.25,-0.5,null,1.0]}]}
                                """,
                                MediaType.APPLICATION_JSON));

        OpenAiCompatibleEmbeddingProvider provider =
                new OpenAiCompatibleEmbeddingProvider(props("test-api-key", true), builder);

        Optional<float[]> result = provider.embed("monitor 27");
        server.verify();

        assertThat(result).isPresent();
        assertThat(result.get()).hasSize(4);
        assertThat(result.get()[0]).isEqualTo(0.25f);
        assertThat(result.get()[1]).isEqualTo(-0.5f);
        assertThat(Float.isNaN(result.get()[2])).isTrue();
        assertThat(result.get()[3]).isEqualTo(1.0f);
        assertThat(provider.model()).isEqualTo("text-embedding-3-small");
    }

    @Test
    void omitsDimensionsFieldWhenSendDimensionsIsFalse() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://embed.local/v1/embeddings"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(
                        content()
                                .json(
                                        """
                                        {
                                          "model": "text-embedding-3-small",
                                          "input": "notebook"
                                        }
                                        """,
                                        JsonCompareMode.STRICT))
                .andRespond(
                        withSuccess(
                                """
                                {"data":[{"embedding":[0.1,0.2]}]}
                                """,
                                MediaType.APPLICATION_JSON));

        OpenAiCompatibleEmbeddingProvider provider =
                new OpenAiCompatibleEmbeddingProvider(props("test-api-key", false), builder);

        assertThat(provider.embed("notebook")).contains(new float[] {0.1f, 0.2f});
        server.verify();
    }

    @Test
    void returnsEmptyWhenResponseDataIsEmpty() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://embed.local/v1/embeddings"))
                .andRespond(withSuccess("{\"data\":[]}", MediaType.APPLICATION_JSON));

        OpenAiCompatibleEmbeddingProvider provider =
                new OpenAiCompatibleEmbeddingProvider(props("test-api-key", true), builder);

        assertThat(provider.embed("mouse")).isEmpty();
        server.verify();
    }

    @Test
    void propagatesHttpServerErrorsSoCallersCanFallback() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://embed.local/v1/embeddings")).andRespond(withServerError());

        OpenAiCompatibleEmbeddingProvider provider =
                new OpenAiCompatibleEmbeddingProvider(props("test-api-key", true), builder);

        assertThatThrownBy(() -> provider.embed("headset")).isInstanceOf(RestClientException.class);
        server.verify();
    }

    @Test
    void embedBatchReturnsEmptyWithoutHttpCallWhenBlankApiKeyOrTexts() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        OpenAiCompatibleEmbeddingProvider noKeyProvider =
                new OpenAiCompatibleEmbeddingProvider(props("", true), builder);

        assertThat(noKeyProvider.embedBatch(List.of("a", "b")))
                .containsExactly(Optional.empty(), Optional.empty());
        assertThat(noKeyProvider.embedBatch(List.of())).isEmpty();
        assertThat(noKeyProvider.embedBatch(null)).isEmpty();

        OpenAiCompatibleEmbeddingProvider validProvider =
                new OpenAiCompatibleEmbeddingProvider(props("test-api-key", true), builder);
        assertThat(validProvider.embedBatch(List.of("   ", "")))
                .containsExactly(Optional.empty(), Optional.empty());
        server.verify();
    }

    @Test
    void embedBatchSendsSinglePostAndReordersOutOfOrderResponseByIntegerIndex() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://embed.local/v1/embeddings"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer test-api-key"))
                .andExpect(
                        content()
                                .json(
                                        """
                                        {
                                          "model": "text-embedding-3-small",
                                          "input": ["monitor", "mouse", "teclado"],
                                          "dimensions": 1536
                                        }
                                        """))
                .andRespond(
                        withSuccess(
                                """
                                {
                                  "data": [
                                    {"index": 2, "embedding": [0.3, 0.3]},
                                    {"index": 0, "embedding": [0.1, 0.1]},
                                    {"index": 1, "embedding": [0.2, 0.2]}
                                  ]
                                }
                                """,
                                MediaType.APPLICATION_JSON));

        OpenAiCompatibleEmbeddingProvider provider =
                new OpenAiCompatibleEmbeddingProvider(props("test-api-key", true), builder);

        List<Optional<float[]>> result =
                provider.embedBatch(List.of("monitor", "mouse", "teclado"));
        server.verify();

        assertThat(result).hasSize(3);
        assertThat(result.get(0)).contains(new float[] {0.1f, 0.1f});
        assertThat(result.get(1)).contains(new float[] {0.2f, 0.2f});
        assertThat(result.get(2)).contains(new float[] {0.3f, 0.3f});
    }

    @Test
    void embedBatchAcceptsSequentialOrderWhenAllIndicesAreNull() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://embed.local/v1/embeddings"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(
                        withSuccess(
                                """
                                {
                                  "data": [
                                    {"embedding": [0.1, 0.2]},
                                    {"embedding": [0.3, 0.4]}
                                  ]
                                }
                                """,
                                MediaType.APPLICATION_JSON));

        OpenAiCompatibleEmbeddingProvider provider =
                new OpenAiCompatibleEmbeddingProvider(props("test-api-key", true), builder);

        List<Optional<float[]>> result = provider.embedBatch(List.of("first", "second"));
        server.verify();

        assertThat(result).hasSize(2);
        assertThat(result.get(0)).contains(new float[] {0.1f, 0.2f});
        assertThat(result.get(1)).contains(new float[] {0.3f, 0.4f});
    }

    @Test
    void embedBatchFallsBackIndividuallyWhenIndicesAreMixedDuplicateOutOfBoundsOrShort() {
        assertFallbackTriggeredWithResponse(
                """
                {"data":[{"index":0,"embedding":[0.1]},{"embedding":[0.2]}]}
                """);
        assertFallbackTriggeredWithResponse(
                """
                {"data":[{"index":0,"embedding":[0.1]},{"index":0,"embedding":[0.2]}]}
                """);
        assertFallbackTriggeredWithResponse(
                """
                {"data":[{"index":0,"embedding":[0.1]},{"index":2,"embedding":[0.2]}]}
                """);
        assertFallbackTriggeredWithResponse(
                """
                {"data":[{"index":-1,"embedding":[0.1]},{"index":1,"embedding":[0.2]}]}
                """);
        assertFallbackTriggeredWithResponse(
                """
                {"data":[{"index":0,"embedding":[0.1]}]}
                """);
    }

    @Test
    void embedBatchFallsBackIndividuallyOnHttpErrorAndIsolatesPerItemFailure() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        // Batch POST fails with 500
        server.expect(requestTo("https://embed.local/v1/embeddings")).andRespond(withServerError());
        // Fallback item 0 fails with 500
        server.expect(requestTo("https://embed.local/v1/embeddings")).andRespond(withServerError());
        // Fallback item 1 succeeds
        server.expect(requestTo("https://embed.local/v1/embeddings"))
                .andRespond(
                        withSuccess(
                                """
                                {"data":[{"embedding":[0.9,0.8]}]}
                                """,
                                MediaType.APPLICATION_JSON));

        OpenAiCompatibleEmbeddingProvider provider =
                new OpenAiCompatibleEmbeddingProvider(props("test-api-key", true), builder);

        List<Optional<float[]>> result = provider.embedBatch(List.of("bad-item", "good-item"));
        server.verify();

        assertThat(result).hasSize(2);
        assertThat(result.get(0)).isEmpty();
        assertThat(result.get(1)).contains(new float[] {0.9f, 0.8f});
    }

    @Test
    void embedBatchSkipsBlankEntriesWithoutSendingThemInPayload() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://embed.local/v1/embeddings"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(
                        content()
                                .json(
                                        """
                                        {
                                          "model": "text-embedding-3-small",
                                          "input": ["alpha", "gamma"],
                                          "dimensions": 1536
                                        }
                                        """))
                .andRespond(
                        withSuccess(
                                """
                                {
                                  "data": [
                                    {"index": 1, "embedding": [0.3, 0.4]},
                                    {"index": 0, "embedding": [0.1, 0.2]}
                                  ]
                                }
                                """,
                                MediaType.APPLICATION_JSON));

        OpenAiCompatibleEmbeddingProvider provider =
                new OpenAiCompatibleEmbeddingProvider(props("test-api-key", true), builder);

        List<Optional<float[]>> result = provider.embedBatch(List.of("alpha", "   ", "gamma"));
        server.verify();

        assertThat(result).hasSize(3);
        assertThat(result.get(0)).contains(new float[] {0.1f, 0.2f});
        assertThat(result.get(1)).isEmpty();
        assertThat(result.get(2)).contains(new float[] {0.3f, 0.4f});
    }

    private void assertFallbackTriggeredWithResponse(String invalidBatchJson) {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://embed.local/v1/embeddings"))
                .andRespond(withSuccess(invalidBatchJson, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://embed.local/v1/embeddings"))
                .andRespond(
                        withSuccess(
                                "{\"data\":[{\"embedding\":[1.0,2.0]}]}",
                                MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://embed.local/v1/embeddings"))
                .andRespond(
                        withSuccess(
                                "{\"data\":[{\"embedding\":[3.0,4.0]}]}",
                                MediaType.APPLICATION_JSON));

        OpenAiCompatibleEmbeddingProvider provider =
                new OpenAiCompatibleEmbeddingProvider(props("test-api-key", true), builder);

        List<Optional<float[]>> result = provider.embedBatch(List.of("item-a", "item-b"));
        server.verify();

        assertThat(result).hasSize(2);
        assertThat(result.get(0)).contains(new float[] {1.0f, 2.0f});
        assertThat(result.get(1)).contains(new float[] {3.0f, 4.0f});
    }

    private static CatalogEmbeddingProperties props(String apiKey, boolean sendDimensions) {
        return new CatalogEmbeddingProperties(
                true,
                "text-embedding-3-small",
                1536,
                50,
                "https://embed.local",
                apiKey,
                "/v1/embeddings",
                sendDimensions);
    }
}
