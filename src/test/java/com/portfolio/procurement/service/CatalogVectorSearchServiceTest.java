package com.portfolio.procurement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.portfolio.procurement.config.CatalogEmbeddingProperties;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

@ExtendWith(MockitoExtension.class)
class CatalogVectorSearchServiceTest {

    @Mock private CatalogEmbeddingProvider embeddingProvider;
    @Mock private JdbcTemplate jdbcTemplate;

    @Test
    void returnsEmptyWithoutCallingProviderOrDbWhenDisabled() {
        CatalogVectorSearchService service =
                new CatalogVectorSearchService(
                        CatalogEmbeddingProperties.disabled(), embeddingProvider, jdbcTemplate);

        assertThat(service.isEnabled()).isFalse();
        assertThat(service.searchSimilar("tela grande para edicao", 5)).isEmpty();
        verifyNoInteractions(embeddingProvider, jdbcTemplate);
    }

    @Test
    void returnsEmptyForBlankQueryOrNonPositiveLimit() {
        CatalogVectorSearchService service =
                new CatalogVectorSearchService(enabledProps(3), embeddingProvider, jdbcTemplate);

        assertThat(service.searchSimilar("   ", 5)).isEmpty();
        assertThat(service.searchSimilar(null, 5)).isEmpty();
        assertThat(service.searchSimilar("monitor", 0)).isEmpty();
        verifyNoInteractions(embeddingProvider, jdbcTemplate);
    }

    @Test
    void fallsBackToEmptyWhenProviderReturnsEmptyOrThrows() {
        CatalogVectorSearchService service =
                new CatalogVectorSearchService(enabledProps(3), embeddingProvider, jdbcTemplate);

        when(embeddingProvider.embed("tela grande")).thenReturn(Optional.empty());
        assertThat(service.searchSimilar("tela grande", 5)).isEmpty();

        when(embeddingProvider.embed("tela grande"))
                .thenThrow(new RuntimeException("embedding upstream timeout"));
        assertThat(service.searchSimilar("tela grande", 5)).isEmpty();

        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void fallsBackToEmptyWhenDatabaseQueryFails() {
        CatalogVectorSearchService service =
                new CatalogVectorSearchService(enabledProps(3), embeddingProvider, jdbcTemplate);

        when(embeddingProvider.embed("tela grande"))
                .thenReturn(Optional.of(new float[] {0.1f, 0.2f, 0.3f}));
        when(jdbcTemplate.query(
                        anyString(), any(RowMapper.class), anyString(), anyDouble(), anyInt()))
                .thenThrow(new DataAccessResourceFailureException("pgvector unavailable"));

        assertThat(service.searchSimilar("tela grande", 5)).isEmpty();
    }

    @Test
    void filtersOutMatchesBelowMinimumSimilarityAndBindsVectorOnceViaCte() {
        CatalogVectorSearchService service =
                new CatalogVectorSearchService(enabledProps(3), embeddingProvider, jdbcTemplate);

        when(embeddingProvider.embed("tela grande para edicao"))
                .thenReturn(Optional.of(new float[] {0.5f, 0.5f, 0.0f}));
        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        when(jdbcTemplate.query(
                        sqlCaptor.capture(),
                        any(RowMapper.class),
                        eq("[0.5,0.5,0.0]"),
                        eq(1.0 - CatalogVectorSearchService.DEFAULT_MIN_SIMILARITY),
                        eq(5)))
                .thenReturn(
                        List.of(
                                new CatalogVectorSearchService.VectorCatalogMatch(10L, 0.91),
                                new CatalogVectorSearchService.VectorCatalogMatch(20L, 0.42),
                                new CatalogVectorSearchService.VectorCatalogMatch(30L, 0.20)));

        List<CatalogVectorSearchService.VectorCatalogMatch> matches =
                service.searchSimilar("tela grande para edicao", 5);

        assertThat(matches)
                .extracting(CatalogVectorSearchService.VectorCatalogMatch::catalogItemId)
                .containsExactly(10L, 20L);
        String sql = sqlCaptor.getValue();
        assertThat(sql).startsWith("WITH q AS (SELECT ?::vector AS vec)");
        assertThat(sql.split("\\?::vector", -1)).hasSize(2);
    }

    @Test
    void computesCosineSimilarityAccurately() {
        assertThat(
                        CatalogVectorSearchService.cosineSimilarity(
                                new float[] {1f, 0f, 0f}, new float[] {1f, 0f, 0f}))
                .isEqualTo(1.0);
        assertThat(
                        CatalogVectorSearchService.cosineSimilarity(
                                new float[] {1f, 0f, 0f}, new float[] {0f, 1f, 0f}))
                .isZero();
        assertThat(
                        CatalogVectorSearchService.cosineSimilarity(
                                new float[] {0f, 0f}, new float[] {1f, 0f}))
                .isZero();
    }

    private static CatalogEmbeddingProperties enabledProps(int dims) {
        return new CatalogEmbeddingProperties(
                true,
                "stub-embed-v1",
                dims,
                10,
                "http://localhost:0",
                "dummy-key",
                "/v1/embeddings",
                Boolean.TRUE);
    }
}
