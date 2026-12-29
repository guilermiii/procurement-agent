package com.portfolio.procurement.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.portfolio.procurement.config.CatalogEmbeddingProperties;
import com.portfolio.procurement.service.CatalogEmbeddingIndexService;
import com.portfolio.procurement.service.CatalogEmbeddingProvider;
import com.portfolio.procurement.service.CatalogLookupService;
import com.portfolio.procurement.service.NoOpCatalogEmbeddingProvider;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

class CatalogEmbeddingIntegrationTest {

    @Nested
    @SpringBootTest
    @AutoConfigureMockMvc
    @ActiveProfiles("test")
    class EmbeddingsDisabledTest extends AbstractPostgresIntegrationTest {

        @Autowired private MockMvc mockMvc;
        @Autowired private JdbcTemplate jdbcTemplate;
        @Autowired private CatalogEmbeddingProvider embeddingProvider;
        @Autowired private CatalogEmbeddingIndexService embeddingIndexService;

        @Test
        void pgVectorSchemaAndHnswIndexAreInstalledWithZeroCostNoOpProvider() throws Exception {
            Integer extCount =
                    jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM pg_extension WHERE extname = 'vector'",
                            Integer.class);
            assertThat(extCount).isEqualTo(1);

            Integer idxCount =
                    jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM pg_indexes WHERE tablename = 'catalog_items' AND indexname = 'idx_catalog_items_embedding_hnsw'",
                            Integer.class);
            assertThat(idxCount).isEqualTo(1);

            assertThat(embeddingProvider).isInstanceOf(NoOpCatalogEmbeddingProvider.class);
            assertThat(embeddingIndexService.isEnabled()).isFalse();

            String itemName = "Headset Disabled " + UUID.randomUUID();
            mockMvc.perform(
                            post("/api/catalog")
                                    .header(
                                            "Authorization",
                                            "Bearer "
                                                    + TestJwtHelper.token(
                                                            "admin-pgvec", "TI", List.of("ADMIN")))
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(
                                            """
                                            {
                                              "itemName": "%s",
                                              "category": "PERIPHERAL",
                                              "capabilityKey": "peripheral_headset",
                                              "billingCycle": "ONE_TIME",
                                              "dataClassification": "INTERNAL",
                                              "sanctioned": true
                                            }
                                            """
                                                    .formatted(itemName)))
                    .andExpect(status().isCreated());

            Integer nonNullEmbeddings =
                    jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM catalog_items WHERE item_name = ? AND embedding IS NOT NULL",
                            Integer.class,
                            itemName);
            assertThat(nonNullEmbeddings).isZero();
            assertThat(embeddingIndexService.reindexMissingEmbeddings()).isZero();

            // Admin/Director can trigger manual reindex endpoint; regular employees get 403
            mockMvc.perform(
                            post("/api/catalog/embeddings/reindex")
                                    .header(
                                            "Authorization",
                                            "Bearer "
                                                    + TestJwtHelper.token(
                                                            "emp-pgvec",
                                                            "TI",
                                                            List.of("EMPLOYEE"))))
                    .andExpect(status().isForbidden());

            mockMvc.perform(
                            post("/api/catalog/embeddings/reindex")
                                    .header(
                                            "Authorization",
                                            "Bearer "
                                                    + TestJwtHelper.token(
                                                            "admin-pgvec", "TI", List.of("ADMIN"))))
                    .andExpect(status().isOk());
        }
    }

    @Nested
    @SpringBootTest
    @AutoConfigureMockMvc
    @ActiveProfiles("test")
    @TestPropertySource(
            properties = {
                "procurement.embeddings.enabled=true",
                "procurement.embeddings.model=stub-local-1536",
                "procurement.embeddings.dimensions=1536",
                "procurement.embeddings.batch-size=200",
                "procurement.embeddings.reindex-initial-delay=PT24H",
                "procurement.embeddings.reindex-interval=PT24H"
            })
    class EmbeddingsEnabledWithLocalStubTest extends AbstractPostgresIntegrationTest {

        @Autowired private MockMvc mockMvc;
        @Autowired private JdbcTemplate jdbcTemplate;
        @Autowired private CatalogEmbeddingIndexService embeddingIndexService;
        @Autowired private CatalogLookupService catalogLookupService;

        @TestConfiguration
        static class StubEmbeddingConfig {
            @Bean
            @Primary
            CatalogEmbeddingProvider stubCatalogEmbeddingProvider() {
                return new CatalogEmbeddingProvider() {
                    @Override
                    public Optional<float[]> embed(String text) {
                        float[] vector = new float[CatalogEmbeddingProperties.DEFAULT_DIMENSIONS];
                        String lower = text == null ? "" : text.toLowerCase();
                        if (lower.contains("panoramica") || lower.contains("ultrawide")) {
                            vector[0] = 0.95f;
                            vector[1] = 0.15f;
                        } else if (lower.contains("webcam") || lower.contains("camera")) {
                            vector[2] = 0.95f;
                            vector[3] = 0.10f;
                        } else {
                            vector[0] = 0.25f;
                            vector[1] = 0.5f;
                            vector[2] = 0.75f;
                        }
                        return Optional.of(vector);
                    }

                    @Override
                    public String model() {
                        return "stub-local-1536";
                    }
                };
            }
        }

        @Test
        void indexesCatalogItemOnCreateAndReindexesMissingRowsIdempotently() throws Exception {
            assertThat(embeddingIndexService.isEnabled()).isTrue();

            String itemName = "Headset Enabled " + UUID.randomUUID();
            mockMvc.perform(
                            post("/api/catalog")
                                    .header(
                                            "Authorization",
                                            "Bearer "
                                                    + TestJwtHelper.token(
                                                            "admin-pgvec-on",
                                                            "TI",
                                                            List.of("ADMIN")))
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(
                                            """
                                            {
                                              "itemName": "%s",
                                              "category": "PERIPHERAL",
                                              "capabilityKey": "peripheral_headset",
                                              "billingCycle": "ONE_TIME",
                                              "dataClassification": "INTERNAL",
                                              "sanctioned": true
                                            }
                                            """
                                                    .formatted(itemName)))
                    .andExpect(status().isCreated());

            Integer indexedCount = awaitIndexedCount(itemName, 1, 5000);
            assertThat(indexedCount).isEqualTo(1);

            Integer vectorDims =
                    jdbcTemplate.queryForObject(
                            "SELECT vector_dims(embedding) FROM catalog_items WHERE item_name = ?",
                            Integer.class,
                            itemName);
            assertThat(vectorDims).isEqualTo(1536);

            jdbcTemplate.update(
                    "UPDATE catalog_items SET embedding = NULL, embedding_model = NULL, embedding_updated_at = NULL WHERE item_name = ?",
                    itemName);

            int firstRun = embeddingIndexService.reindexMissingEmbeddings();
            assertThat(firstRun).isGreaterThanOrEqualTo(1);

            Integer remainingNull =
                    jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM catalog_items WHERE embedding IS NULL",
                            Integer.class);
            assertThat(remainingNull).isZero();

            assertThat(embeddingIndexService.reindexMissingEmbeddings()).isZero();
        }

        @Test
        void hybridSearchFindsConceptualMatchViaPgVectorBelowStrongMatchThreshold()
                throws Exception {
            String monitorName = "Monitor UltraWide Test " + UUID.randomUUID();
            String webcamName = "Webcam Studio Test " + UUID.randomUUID();
            String token = TestJwtHelper.token("admin-pgvec-hybrid", "TI", List.of("ADMIN"));

            mockMvc.perform(
                            post("/api/catalog")
                                    .header("Authorization", "Bearer " + token)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(
                                            """
                                            {
                                              "itemName": "%s",
                                              "category": "HARDWARE",
                                              "capabilityKey": "hardware_monitor",
                                              "billingCycle": "ONE_TIME",
                                              "dataClassification": "INTERNAL",
                                              "sanctioned": true
                                            }
                                            """
                                                    .formatted(monitorName)))
                    .andExpect(status().isCreated());

            mockMvc.perform(
                            post("/api/catalog")
                                    .header("Authorization", "Bearer " + token)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(
                                            """
                                            {
                                              "itemName": "%s",
                                              "category": "PERIPHERAL",
                                              "capabilityKey": "peripheral_webcam",
                                              "billingCycle": "ONE_TIME",
                                              "dataClassification": "INTERNAL",
                                              "sanctioned": true
                                            }
                                            """
                                                    .formatted(webcamName)))
                    .andExpect(status().isCreated());

            assertThat(awaitIndexedCount(monitorName, 1, 5000)).isEqualTo(1);
            assertThat(awaitIndexedCount(webcamName, 1, 5000)).isEqualTo(1);

            List<CatalogLookupService.ScoredCatalogMatch> matches =
                    catalogLookupService.searchCatalogScored(
                            "tela panoramica para edicao de video", 5);

            assertThat(matches).isNotEmpty();
            assertThat(matches.getFirst().item().itemName()).isEqualTo(monitorName);
            assertThat(matches.getFirst().score())
                    .isBetween(1, CatalogLookupService.SCORE_PARTIAL_ITEM_NAME - 1);
            assertThat(matches).extracting(m -> m.item().itemName()).doesNotContain(webcamName);
        }

        private Integer awaitIndexedCount(String itemName, int expected, long timeoutMs)
                throws InterruptedException {
            long deadline = System.currentTimeMillis() + timeoutMs;
            Integer count = 0;
            while (System.currentTimeMillis() < deadline) {
                count =
                        jdbcTemplate.queryForObject(
                                "SELECT COUNT(*) FROM catalog_items WHERE item_name = ? AND embedding IS NOT NULL AND embedding_model = 'stub-local-1536' AND embedding_updated_at IS NOT NULL",
                                Integer.class,
                                itemName);
                if (count != null && count == expected) {
                    return count;
                }
                Thread.sleep(25);
            }
            return count;
        }
    }
}
