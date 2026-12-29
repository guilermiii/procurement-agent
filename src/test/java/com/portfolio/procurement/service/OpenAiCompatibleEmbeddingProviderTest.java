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
