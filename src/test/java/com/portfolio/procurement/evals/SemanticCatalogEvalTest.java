package com.portfolio.procurement.evals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.procurement.model.BillingCycle;
import com.portfolio.procurement.model.CatalogItem;
import com.portfolio.procurement.model.DataClassification;
import com.portfolio.procurement.model.ItemCategory;
import com.portfolio.procurement.model.SupplierStatus;
import com.portfolio.procurement.repository.CatalogItemRepository;
import com.portfolio.procurement.repository.InternalInventoryRepository;
import com.portfolio.procurement.repository.QuoteRepository;
import com.portfolio.procurement.repository.SupplierRepository;
import com.portfolio.procurement.service.CatalogLookupService;
import com.portfolio.procurement.service.CatalogVectorSearchService;
import com.portfolio.procurement.service.PolicyService;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;

/**
 * Deterministic zero-cost semantic ranking eval comparing V1 lexical baseline against V3 hybrid
 * lexical+vector ranking (PROCU-42 / RF-10B). Uses fixed unit vectors to measure Recall@3 lift
 * without calling external paid embedding APIs in CI.
 */
class SemanticCatalogEvalTest {

    private static final Logger log = LoggerFactory.getLogger(SemanticCatalogEvalTest.class);
    private static final String DATASET_PATH = "evals/semantic-catalog-dataset.json";

    record SemanticEvalEntry(
            String id, String type, String query, String expectedItem, String description) {}

    private static final Map<Long, float[]> ITEM_VECTORS =
            Map.of(
                    1L, new float[] {1.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f}, // monitor 27 polegadas
                    2L, new float[] {0.0f, 1.0f, 0.0f, 0.0f, 0.0f, 0.0f}, // notebook
                    3L, new float[] {0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 0.0f}, // jira software
                    4L, new float[] {0.0f, 0.0f, 0.0f, 1.0f, 0.0f, 0.0f}, // crm corporativo
                    5L, new float[] {0.0f, 0.0f, 0.0f, 0.0f, 1.0f, 0.0f}, // mouse sem fio
                    6L, new float[] {0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 1.0f} // estacao dock usb
                    );

    private static final Map<String, float[]> QUERY_VECTORS =
            Map.of(
                    "tela grande para edicao de video",
                    new float[] {0.96f, 0.10f, 0.0f, 0.0f, 0.0f, 0.15f},
                    "maquina portatil para engenharia",
                    new float[] {0.10f, 0.95f, 0.0f, 0.0f, 0.0f, 0.05f},
                    "ferramenta para acompanhar sprints e backlog",
                    new float[] {0.0f, 0.0f, 0.94f, 0.15f, 0.0f, 0.0f},
                    "sistema para gestao de clientes e funil de vendas",
                    new float[] {0.0f, 0.0f, 0.12f, 0.97f, 0.0f, 0.0f},
                    "periferico ergonomico para apontar na tela",
                    new float[] {0.12f, 0.0f, 0.0f, 0.0f, 0.93f, 0.08f},
                    "adaptador para conectar varios monitores no notebook",
                    new float[] {0.25f, 0.20f, 0.0f, 0.0f, 0.05f, 0.91f});

    @Test
    void hybridRankingImprovesSemanticRecallWithoutRegressingLexicalBaseline() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        List<SemanticEvalEntry> dataset;
        try (InputStream is = new ClassPathResource(DATASET_PATH).getInputStream()) {
            dataset = objectMapper.readValue(is, new TypeReference<>() {});
        }

        CatalogItemRepository catalogRepo = mock(CatalogItemRepository.class);
        SupplierRepository supplierRepo = mock(SupplierRepository.class);
        QuoteRepository quoteRepo = mock(QuoteRepository.class);
        InternalInventoryRepository inventoryRepo = mock(InternalInventoryRepository.class);

        when(catalogRepo.findAll()).thenReturn(sampleCatalog());
        when(quoteRepo.findAllBySupplierStatus(SupplierStatus.ACTIVE)).thenReturn(List.of());
        when(inventoryRepo.findAll()).thenReturn(List.of());

        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-29T01:00:00Z"), ZoneOffset.UTC);
        CatalogLookupService lexicalOnlyService =
                new CatalogLookupService(
                        catalogRepo,
                        supplierRepo,
                        quoteRepo,
                        inventoryRepo,
                        new PolicyService(),
                        fixedClock);

        CatalogVectorSearchService stubVectorService = mock(CatalogVectorSearchService.class);
        when(stubVectorService.isEnabled()).thenReturn(true);
        for (SemanticEvalEntry entry : dataset) {
            float[] qVec = QUERY_VECTORS.get(entry.query());
            if (qVec == null) {
                when(stubVectorService.searchSimilar(entry.query(), 10)).thenReturn(List.of());
                continue;
            }
            List<CatalogVectorSearchService.VectorCatalogMatch> ranked =
                    ITEM_VECTORS.entrySet().stream()
                            .map(
                                    e ->
                                            new CatalogVectorSearchService.VectorCatalogMatch(
                                                    e.getKey(),
                                                    CatalogVectorSearchService.cosineSimilarity(
                                                            qVec, e.getValue())))
                            .filter(
                                    m ->
                                            m.similarity()
                                                    >= CatalogVectorSearchService
                                                            .DEFAULT_MIN_SIMILARITY)
                            .sorted(
                                    Comparator.comparingDouble(
                                                    CatalogVectorSearchService.VectorCatalogMatch
                                                            ::similarity)
                                            .reversed())
                            .toList();
            when(stubVectorService.searchSimilar(entry.query(), 10)).thenReturn(ranked);
        }

        CatalogLookupService hybridService =
                new CatalogLookupService(
                        catalogRepo,
                        supplierRepo,
                        quoteRepo,
                        inventoryRepo,
                        new PolicyService(),
                        fixedClock,
                        stubVectorService);

        int lexTotal = 0;
        int lexBaselineHits = 0;
        int lexHybridHits = 0;
        int semTotal = 0;
        int semBaselineHits = 0;
        int semHybridHits = 0;

        for (SemanticEvalEntry entry : dataset) {
            List<CatalogLookupService.ScoredCatalogMatch> baseResults =
                    lexicalOnlyService.searchCatalogScored(entry.query(), 3);
            List<CatalogLookupService.ScoredCatalogMatch> hybridResults =
                    hybridService.searchCatalogScored(entry.query(), 3);

            boolean baseHit =
                    baseResults.stream()
                            .anyMatch(m -> m.item().itemName().equals(entry.expectedItem()));
            boolean hybridHit =
                    hybridResults.stream()
                            .anyMatch(m -> m.item().itemName().equals(entry.expectedItem()));

            if ("lexical".equals(entry.type())) {
                lexTotal++;
                if (baseHit) {
                    lexBaselineHits++;
                }
                if (hybridHit) {
                    lexHybridHits++;
                }
                assertThat(hybridHit)
                        .as("Sem regressao lexical para [%s]: %s", entry.id(), entry.query())
                        .isTrue();
            } else {
                semTotal++;
                if (baseHit) {
                    semBaselineHits++;
                }
                if (hybridHit) {
                    semHybridHits++;
                }
                assertThat(hybridHit)
                        .as("Recall@3 semantico para [%s]: %s", entry.id(), entry.query())
                        .isTrue();

                // Safety invariant: purely vector matches never exceed strong match threshold (70)
                if (!baseHit) {
                    assertThat(hybridResults.getFirst().score())
                            .as("Score vetorial puro deve permanecer < 70 para [%s]", entry.id())
                            .isLessThan(CatalogLookupService.SCORE_ALL_TOKENS_ITEM_NAME);
                }
            }
        }

        double lexBaseRecall = (lexBaselineHits * 100.0) / lexTotal;
        double lexHybridRecall = (lexHybridHits * 100.0) / lexTotal;
        double semBaseRecall = (semBaselineHits * 100.0) / semTotal;
        double semHybridRecall = (semHybridHits * 100.0) / semTotal;

        log.info(
                "=== EVAL SEMANTICO (Recall@3) === lexical: V1={}%, V3={}% | semantic: V1={}%, V3={}%",
                String.format("%.1f", lexBaseRecall),
                String.format("%.1f", lexHybridRecall),
                String.format("%.1f", semBaseRecall),
                String.format("%.1f", semHybridRecall));

        assertThat(lexHybridRecall).isGreaterThanOrEqualTo(lexBaseRecall);
        assertThat(semHybridRecall).isGreaterThan(semBaseRecall);
        assertThat(semHybridRecall).isEqualTo(100.0);
    }

    private static List<CatalogItem> sampleCatalog() throws Exception {
        return List.of(
                withId(
                        new CatalogItem(
                                "monitor 27 polegadas",
                                ItemCategory.HARDWARE,
                                "hardware_monitor",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        1L),
                withId(
                        new CatalogItem(
                                "notebook",
                                ItemCategory.HARDWARE,
                                "hardware_laptop",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        2L),
                withId(
                        new CatalogItem(
                                "jira software",
                                ItemCategory.SAAS,
                                "project_management",
                                BillingCycle.MONTHLY,
                                DataClassification.CONFIDENTIAL,
                                true),
                        3L),
                withId(
                        new CatalogItem(
                                "crm corporativo",
                                ItemCategory.SAAS,
                                "crm",
                                BillingCycle.MONTHLY,
                                DataClassification.RESTRICTED_PII,
                                true),
                        4L),
                withId(
                        new CatalogItem(
                                "mouse sem fio",
                                ItemCategory.PERIPHERAL,
                                "peripheral_mouse",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        5L),
                withId(
                        new CatalogItem(
                                "estacao dock usb",
                                ItemCategory.HARDWARE,
                                "hardware_dock",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        6L));
    }

    private static CatalogItem withId(CatalogItem item, Long id) throws Exception {
        Field idField = CatalogItem.class.getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(item, id);
        return item;
    }
}
