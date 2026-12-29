package com.portfolio.procurement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.portfolio.procurement.config.CatalogEmbeddingProperties;
import com.portfolio.procurement.model.BillingCycle;
import com.portfolio.procurement.model.CatalogItem;
import com.portfolio.procurement.model.DataClassification;
import com.portfolio.procurement.model.ItemCategory;
import com.portfolio.procurement.repository.CatalogItemRepository;
import java.lang.reflect.Field;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

@ExtendWith(MockitoExtension.class)
class CatalogEmbeddingIndexServiceTest {

    private static final Clock FIXED_CLOCK =
            Clock.fixed(Instant.parse("2026-12-29T01:00:00Z"), ZoneOffset.UTC);

    @Mock private CatalogEmbeddingProvider embeddingProvider;
    @Mock private CatalogItemRepository catalogItemRepository;
    @Mock private JdbcTemplate jdbcTemplate;

    @Test
    void noOpsWhenFeatureFlagDisabled() {
        CatalogEmbeddingIndexService service =
                new CatalogEmbeddingIndexService(
                        CatalogEmbeddingProperties.disabled(),
                        embeddingProvider,
                        catalogItemRepository,
                        jdbcTemplate,
                        FIXED_CLOCK);

        assertThat(service.isEnabled()).isFalse();
        assertThat(service.indexCatalogItem(1L)).isFalse();
        assertThat(service.reindexMissingEmbeddings()).isZero();
        service.indexCatalogItemSafely(1L);

        verifyNoInteractions(embeddingProvider, catalogItemRepository, jdbcTemplate);
    }

    @Test
    void indexesCatalogItemWithPgVectorLiteralWhenEnabled() throws Exception {
        CatalogEmbeddingProperties props = enabledProps(3, 10);
        CatalogEmbeddingIndexService service =
                new CatalogEmbeddingIndexService(
                        props, embeddingProvider, catalogItemRepository, jdbcTemplate, FIXED_CLOCK);

        CatalogItem item =
                withId(
                        new CatalogItem(
                                "Monitor 27 Polegadas",
                                ItemCategory.HARDWARE,
                                "hardware_monitor",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        42L);
        when(catalogItemRepository.findById(42L)).thenReturn(Optional.of(item));
        when(embeddingProvider.embed(anyString()))
                .thenReturn(Optional.of(new float[] {0.1f, -0.25f, 0.5f}));
        when(embeddingProvider.model()).thenReturn("stub-embed-v1");
        when(jdbcTemplate.update(
                        anyString(),
                        eq("[0.1,-0.25,0.5]"),
                        eq("stub-embed-v1"),
                        any(Timestamp.class),
                        eq(42L)))
                .thenReturn(1);

        assertThat(service.indexCatalogItem(42L)).isTrue();
    }

    @Test
    void rejectsMismatchedDimensionsAndNonFiniteValues() {
        assertThatThrownBy(
                        () -> CatalogEmbeddingIndexService.formatVectorLiteral(new float[] {1f}, 3))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("dimension mismatch");

        assertThatThrownBy(
                        () ->
                                CatalogEmbeddingIndexService.formatVectorLiteral(
                                        new float[] {0.1f, Float.NaN, 0.2f}, 3))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("non-finite");

        assertThatThrownBy(
                        () ->
                                CatalogEmbeddingIndexService.formatVectorLiteral(
                                        new float[] {0.1f, Float.POSITIVE_INFINITY, 0.2f}, 3))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("non-finite");
    }

    @Test
    void safelySwallowsProviderErrorsDuringWriteHook() throws Exception {
        CatalogEmbeddingProperties props = enabledProps(3, 10);
        CatalogEmbeddingIndexService service =
                new CatalogEmbeddingIndexService(
                        props, embeddingProvider, catalogItemRepository, jdbcTemplate, FIXED_CLOCK);
        CatalogItem item =
                withId(
                        new CatalogItem(
                                "Webcam HD",
                                ItemCategory.PERIPHERAL,
                                "peripheral_webcam",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        7L);
        when(catalogItemRepository.findById(7L)).thenReturn(Optional.of(item));
        when(embeddingProvider.embed(anyString())).thenThrow(new RuntimeException("upstream 503"));

        service.indexCatalogItemSafely(7L);

        verify(jdbcTemplate, never()).update(anyString(), any(), any(), any(), any());
    }

    @Test
    void reindexMissingEmbeddingsSkipsFailuresAndCountsSuccesses() throws Exception {
        CatalogEmbeddingProperties props = enabledProps(2, 5);
        CatalogEmbeddingIndexService service =
                new CatalogEmbeddingIndexService(
                        props, embeddingProvider, catalogItemRepository, jdbcTemplate, FIXED_CLOCK);
        CatalogItem okItem =
                withId(
                        new CatalogItem(
                                "Mouse Sem Fio",
                                ItemCategory.PERIPHERAL,
                                "peripheral_mouse",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        1L);
        CatalogItem failingItem =
                withId(
                        new CatalogItem(
                                "Teclado Mecanico",
                                ItemCategory.PERIPHERAL,
                                "peripheral_keyboard",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        2L);

        when(jdbcTemplate.queryForList(anyString(), eq(Long.class), eq(0L), eq(5)))
                .thenReturn(List.of(1L, 2L));
        when(catalogItemRepository.findById(1L)).thenReturn(Optional.of(okItem));
        when(catalogItemRepository.findById(2L)).thenReturn(Optional.of(failingItem));
        when(embeddingProvider.model()).thenReturn("stub-embed-v1");
        when(embeddingProvider.embed(anyString()))
                .thenReturn(Optional.of(new float[] {0.5f, -0.5f}))
                .thenThrow(new RuntimeException("temporary failure"));
        when(jdbcTemplate.update(
                        anyString(), anyString(), anyString(), any(Timestamp.class), eq(1L)))
                .thenReturn(1);

        assertThat(service.reindexMissingEmbeddings()).isEqualTo(1);
    }

    @Test
    void rejectsDimensionMismatchOnStartupWhenEnabled() {
        CatalogEmbeddingIndexService enabledMismatch =
                new CatalogEmbeddingIndexService(
                        enabledProps(512, 10),
                        embeddingProvider,
                        catalogItemRepository,
                        jdbcTemplate,
                        FIXED_CLOCK);

        assertThatThrownBy(enabledMismatch::afterPropertiesSet)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("1536");

        CatalogEmbeddingIndexService disabledMismatch =
                new CatalogEmbeddingIndexService(
                        new CatalogEmbeddingProperties(
                                false,
                                "stub-embed-v1",
                                512,
                                10,
                                "http://localhost:0",
                                "",
                                "/v1/embeddings",
                                Boolean.TRUE),
                        embeddingProvider,
                        catalogItemRepository,
                        jdbcTemplate,
                        FIXED_CLOCK);
        disabledMismatch.afterPropertiesSet();
    }

    @Test
    void advancesReindexCursorAndWrapsAroundToAvoidStarvation() throws Exception {
        CatalogEmbeddingProperties props = enabledProps(2, 2);
        CatalogEmbeddingIndexService service =
                new CatalogEmbeddingIndexService(
                        props, embeddingProvider, catalogItemRepository, jdbcTemplate, FIXED_CLOCK);
        CatalogItem failingItem =
                withId(
                        new CatalogItem(
                                "Item Falho",
                                ItemCategory.PERIPHERAL,
                                "peripheral_fail",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        1L);
        CatalogItem okItem =
                withId(
                        new CatalogItem(
                                "Item Novo",
                                ItemCategory.PERIPHERAL,
                                "peripheral_ok",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        5L);

        when(jdbcTemplate.queryForList(anyString(), eq(Long.class), eq(0L), eq(2)))
                .thenReturn(List.of(1L));
        when(jdbcTemplate.queryForList(anyString(), eq(Long.class), eq(1L), eq(2)))
                .thenReturn(List.of(5L));
        when(jdbcTemplate.queryForList(anyString(), eq(Long.class), eq(5L), eq(2)))
                .thenReturn(List.of());
        when(catalogItemRepository.findById(1L)).thenReturn(Optional.of(failingItem));
        when(catalogItemRepository.findById(5L)).thenReturn(Optional.of(okItem));
        when(embeddingProvider.model()).thenReturn("stub-embed-v1");
        when(embeddingProvider.embed(anyString()))
                .thenThrow(new RuntimeException("persistent error on id=1"))
                .thenReturn(Optional.of(new float[] {0.5f, -0.5f}));
        when(jdbcTemplate.update(
                        anyString(), anyString(), anyString(), any(Timestamp.class), eq(5L)))
                .thenReturn(1);

        assertThat(service.reindexMissingEmbeddings()).isZero();
        assertThat(service.reindexMissingEmbeddings()).isEqualTo(1);
        // Third call sees empty tail at cursor=5, wraps around to 0, retries id=1
        assertThat(service.reindexMissingEmbeddings()).isZero();
    }

    @Test
    void skipsConcurrentReindexWhenAnotherRunIsAlreadyInProgress() throws Exception {
        CatalogEmbeddingProperties props = enabledProps(2, 5);
        CatalogEmbeddingIndexService service =
                new CatalogEmbeddingIndexService(
                        props, embeddingProvider, catalogItemRepository, jdbcTemplate, FIXED_CLOCK);
        CatalogItem item =
                withId(
                        new CatalogItem(
                                "Monitor UltraWide",
                                ItemCategory.HARDWARE,
                                "hardware_monitor",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        10L);
        java.util.concurrent.CountDownLatch enteredEmbed =
                new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch releaseEmbed =
                new java.util.concurrent.CountDownLatch(1);

        when(jdbcTemplate.queryForList(anyString(), eq(Long.class), eq(0L), eq(5)))
                .thenReturn(List.of(10L));
        when(catalogItemRepository.findById(10L)).thenReturn(Optional.of(item));
        when(embeddingProvider.model()).thenReturn("stub-embed-v1");
        when(embeddingProvider.embed(anyString()))
                .thenAnswer(
                        inv -> {
                            enteredEmbed.countDown();
                            releaseEmbed.await(5, java.util.concurrent.TimeUnit.SECONDS);
                            return Optional.of(new float[] {0.5f, -0.5f});
                        });
        when(jdbcTemplate.update(
                        anyString(), anyString(), anyString(), any(Timestamp.class), eq(10L)))
                .thenReturn(1);

        try (java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newSingleThreadExecutor()) {
            java.util.concurrent.Future<Integer> first =
                    pool.submit(service::reindexMissingEmbeddings);
            assertThat(enteredEmbed.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

            assertThat(service.reindexMissingEmbeddings()).isZero();

            releaseEmbed.countDown();
            assertThat(first.get(5, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(1);
        }
    }

    @Test
    void noOpProviderReturnsEmptyAndConfiguredModel() {
        CatalogEmbeddingProperties props = CatalogEmbeddingProperties.disabled();
        NoOpCatalogEmbeddingProvider provider = new NoOpCatalogEmbeddingProvider(props);

        assertThat(provider.embed("monitor 27")).isEmpty();
        assertThat(provider.model()).isEqualTo(CatalogEmbeddingProperties.DEFAULT_MODEL);
    }

    private static CatalogEmbeddingProperties enabledProps(int dims, int batchSize) {
        return new CatalogEmbeddingProperties(
                true,
                "stub-embed-v1",
                dims,
                batchSize,
                "http://localhost:0",
                "dummy-key",
                "/v1/embeddings",
                Boolean.TRUE);
    }

    private static CatalogItem withId(CatalogItem item, Long id) throws Exception {
        Field idField = CatalogItem.class.getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(item, id);
        return item;
    }
}
