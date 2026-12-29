package com.portfolio.procurement.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class StaticAssetHttpCachingIntegrationTest extends AbstractPostgresIntegrationTest {

    private static final String EXPECTED_NO_STORE =
            "no-cache, no-store, max-age=0, must-revalidate";
    private static final String EXPECTED_CSP =
            "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; font-src 'self'; frame-ancestors 'none'; base-uri 'self'; form-action 'self'";
    private static final int MAX_COMPRESSED_ASSET_BYTES = 45 * 1024;
    private static final String[] PUBLIC_REVALIDATED_ASSETS = {
        "/styles/tokens.css",
        "/styles/layout.css",
        "/styles/components.css",
        "/styles/views.css",
        "/js/ui/dom.js",
        "/js/ui/feedback.js",
        "/js/ui/manual-order-modal.js",
        "/js/views/assistant.js",
        "/js/views/orders.js",
        "/js/views/approvals.js",
        "/js/views/resources.js",
        "/js/views/suppliers.js",
        "/js/views/audit.js"
    };

    @LocalServerPort private int port;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    @Test
    void compressesAndRevalidatesPublicStaticAssetsSafely() throws Exception {
        for (String assetPath : PUBLIC_REVALIDATED_ASSETS) {
            HttpRequest request =
                    HttpRequest.newBuilder(uri(assetPath))
                            .header("Accept-Encoding", "gzip")
                            .GET()
                            .build();

            HttpResponse<byte[]> response =
                    httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());

            assertThat(response.statusCode()).as("HTTP status for %s", assetPath).isEqualTo(200);
            assertThat(response.headers().firstValue("Content-Encoding"))
                    .as("Content-Encoding for %s", assetPath)
                    .contains("gzip");
            assertThat(response.body().length)
                    .as("Compressed %s payload size in bytes", assetPath)
                    .isLessThanOrEqualTo(MAX_COMPRESSED_ASSET_BYTES);

            String cacheControl = response.headers().firstValue("Cache-Control").orElse("");
            assertThat(cacheControl)
                    .as("Cache-Control for %s", assetPath)
                    .contains("max-age=0")
                    .contains("must-revalidate")
                    .contains("public")
                    .doesNotContain("no-store")
                    .doesNotContain("stale-while-revalidate");
            assertThat(response.headers().firstValue("Pragma"))
                    .as("Pragma for %s", assetPath)
                    .isEmpty();

            String lastModified = response.headers().firstValue("Last-Modified").orElse("");
            String etag = response.headers().firstValue("ETag").orElse("");
            assertThat(lastModified.isEmpty() && etag.isEmpty())
                    .as(
                            "Expected Last-Modified or ETag header for conditional revalidation on %s",
                            assetPath)
                    .isFalse();

            HttpRequest.Builder revalidateBuilder =
                    HttpRequest.newBuilder(uri(assetPath)).header("Accept-Encoding", "gzip").GET();
            if (!etag.isEmpty()) {
                revalidateBuilder.header("If-None-Match", etag);
            } else {
                revalidateBuilder.header("If-Modified-Since", lastModified);
            }

            HttpResponse<Void> notModified =
                    httpClient.send(
                            revalidateBuilder.build(), HttpResponse.BodyHandlers.discarding());
            assertThat(notModified.statusCode())
                    .as("304 revalidation status for %s", assetPath)
                    .isEqualTo(304);
        }
    }

    @Test
    void preservesNoStoreAndSecurityHeadersOnDynamicAndEntrypointRoutes() throws Exception {
        for (String path : new String[] {"/", "/index.html", "/api/orders", "/actuator/health"}) {
            HttpRequest request = HttpRequest.newBuilder(uri(path)).GET().build();
            HttpResponse<Void> response =
                    httpClient.send(request, HttpResponse.BodyHandlers.discarding());

            assertThat(response.headers().firstValue("Cache-Control"))
                    .as("Cache-Control for %s", path)
                    .contains(EXPECTED_NO_STORE);
            assertThat(response.headers().firstValue("Pragma"))
                    .as("Pragma for %s", path)
                    .contains("no-cache");
        }

        HttpRequest indexReq = HttpRequest.newBuilder(uri("/index.html")).GET().build();
        HttpResponse<Void> indexResp =
                httpClient.send(indexReq, HttpResponse.BodyHandlers.discarding());
        assertThat(indexResp.statusCode()).isEqualTo(200);
        assertThat(indexResp.headers().firstValue("Content-Security-Policy"))
                .contains(EXPECTED_CSP);
        assertThat(indexResp.headers().firstValue("Referrer-Policy")).contains("no-referrer");
        assertThat(indexResp.headers().firstValue("Permissions-Policy"))
                .contains("camera=(), microphone=(), geolocation=()");
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
