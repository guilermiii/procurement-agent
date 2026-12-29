package com.portfolio.procurement.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.portfolio.procurement.dto.CatalogInclusionRequestResponse;
import com.portfolio.procurement.dto.CatalogLookupResponse;
import com.portfolio.procurement.dto.CreateCatalogInclusionRequest;
import com.portfolio.procurement.dto.CreateCatalogItemRequest;
import com.portfolio.procurement.dto.TriageCatalogInclusionRequest;
import com.portfolio.procurement.model.BillingCycle;
import com.portfolio.procurement.model.CatalogInclusionRequest;
import com.portfolio.procurement.model.CatalogInclusionStatus;
import com.portfolio.procurement.model.CatalogItem;
import com.portfolio.procurement.model.DataClassification;
import com.portfolio.procurement.model.ItemCategory;
import com.portfolio.procurement.repository.AgentConversationRepository;
import com.portfolio.procurement.repository.CatalogInclusionRequestRepository;
import com.portfolio.procurement.repository.CatalogItemRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

@ExtendWith(MockitoExtension.class)
class CatalogInclusionRequestServiceTest {

    @Mock private CatalogInclusionRequestRepository requestRepository;
    @Mock private CatalogItemRepository catalogItemRepository;
    @Mock private AgentConversationRepository conversationRepository;
    @Mock private MasterDataAdminService masterDataAdminService;
    @Mock private AuditService auditService;

    private Clock clock;
    private CatalogInclusionRequestService service;

    @BeforeEach
    void setUp() {
        clock = Clock.fixed(Instant.parse("2026-12-28T21:00:00Z"), ZoneOffset.UTC);
        service =
                new CatalogInclusionRequestService(
                        requestRepository,
                        catalogItemRepository,
                        conversationRepository,
                        masterDataAdminService,
                        auditService,
                        clock);
    }

    @Test
    void createRequestPersistsAndRecordsAudit() {
        UUID convId = UUID.randomUUID();
        when(catalogItemRepository.findByNormalizedItemName("windows-server"))
                .thenReturn(Optional.empty());
        com.portfolio.procurement.model.AgentConversation conv =
                new com.portfolio.procurement.model.AgentConversation(
                        convId,
                        "alice",
                        "TI",
                        com.portfolio.procurement.model.AgentConversationStatus.ACTIVE,
                        java.time.OffsetDateTime.parse("2026-12-29T21:00:00Z"),
                        java.time.OffsetDateTime.parse("2026-12-28T21:00:00Z"));
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conv));
        when(requestRepository.save(any(CatalogInclusionRequest.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        CatalogInclusionRequestResponse response =
                service.createRequest(
                        new CreateCatalogInclusionRequest(
                                "windows-server",
                                "2022 Standard",
                                4,
                                "Servidor de homologacao",
                                "engenharia",
                                convId),
                        "alice",
                        "TI");

        assertEquals("windows-server", response.itemName());
        assertEquals("2022 Standard", response.editionOrVersion());
        assertEquals(4, response.estimatedQuantity());
        assertEquals("engenharia", response.beneficiaryTeam());
        assertEquals("alice", response.requesterSub());
        assertEquals("TI", response.department());
        assertEquals(convId, response.conversationId());
        assertEquals(CatalogInclusionStatus.PENDING_TRIAGE, response.status());
        verify(auditService)
                .record(
                        isNull(),
                        eq("alice"),
                        isNull(),
                        eq("PENDING_TRIAGE"),
                        eq(CatalogInclusionRequestService.RULE_CATALOG_INCLUSION_REQUESTED),
                        anyString(),
                        eq(0),
                        eq(0),
                        eq(BigDecimal.ZERO));
    }

    @Test
    void createRequestRejectsWhenDuplicatePendingTriageExists() {
        when(catalogItemRepository.findByNormalizedItemName("windows-server"))
                .thenReturn(Optional.empty());
        when(requestRepository.existsPendingTriageByNormalizedItemName("windows-server"))
                .thenReturn(true);

        ConflictException ex =
                assertThrows(
                        ConflictException.class,
                        () ->
                                service.createRequest(
                                        new CreateCatalogInclusionRequest(
                                                "windows-server",
                                                null,
                                                1,
                                                "preciso de 1",
                                                null,
                                                null),
                                        "alice",
                                        "TI"));

        assertEquals(
                CatalogInclusionRequestService.RULE_CATALOG_INCLUSION_ALREADY_PENDING,
                ex.getRuleTriggered());
        verify(requestRepository, never()).save(any());
    }

    @Test
    void createRequestRejectsWhenItemAlreadyInCatalog() {
        CatalogItem existing =
                new CatalogItem(
                        "notebook",
                        ItemCategory.HARDWARE,
                        "hardware_laptop",
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true);
        when(catalogItemRepository.findByNormalizedItemName("notebook"))
                .thenReturn(Optional.of(existing));

        UnprocessableEntityException ex =
                assertThrows(
                        UnprocessableEntityException.class,
                        () ->
                                service.createRequest(
                                        new CreateCatalogInclusionRequest(
                                                "notebook", null, 1, "preciso de 1", null, null),
                                        "alice",
                                        "TI"));

        assertEquals(
                CatalogInclusionRequestService.RULE_CATALOG_ITEM_ALREADY_EXISTS,
                ex.getRuleTriggered());
        verify(requestRepository, never()).save(any());
    }

    @Test
    void listRequestsIsolatesRegularUserAndShowsAllForAdmin() {
        CatalogInclusionRequest row =
                new CatalogInclusionRequest(
                        "windows-server", "2022", 2, "lab", "infra", "alice", "TI", null);
        Pageable defaultPage = PageRequest.of(0, PaginationSupport.DEFAULT_LIST_LIMIT);
        when(requestRepository.findAllByOrderByCreatedAtDescIdDesc(defaultPage))
                .thenReturn(List.of(row));
        when(requestRepository.findByRequesterSubIgnoreCaseOrderByCreatedAtDescIdDesc(
                        "alice", defaultPage))
                .thenReturn(List.of(row));

        assertEquals(1, service.listRequests(null, "director", true).size());
        assertEquals(1, service.listRequests(null, "alice", false).size());
        verify(requestRepository).findAllByOrderByCreatedAtDescIdDesc(defaultPage);
        verify(requestRepository)
                .findByRequesterSubIgnoreCaseOrderByCreatedAtDescIdDesc("alice", defaultPage);
    }

    @Test
    void triageApproveCreatesCatalogItemWithZeroQuotesAndAudits() {
        CatalogInclusionRequest entity =
                new CatalogInclusionRequest(
                        "windows-server",
                        "2022 Standard",
                        2,
                        "Servidor interno",
                        "engenharia",
                        "alice",
                        "TI",
                        null);
        when(requestRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(entity));
        when(requestRepository.save(any(CatalogInclusionRequest.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        when(masterDataAdminService.createCatalogItem(
                        any(CreateCatalogItemRequest.class), eq("dir")))
                .thenReturn(
                        new CatalogLookupResponse(
                                99L,
                                "windows-server",
                                ItemCategory.SAAS,
                                "os_windows_server",
                                BillingCycle.ANNUAL,
                                DataClassification.INTERNAL,
                                true,
                                null,
                                null,
                                0,
                                0L));

        CatalogInclusionRequestResponse response =
                service.triageRequest(
                        10L,
                        new TriageCatalogInclusionRequest(
                                CatalogInclusionStatus.APPROVED,
                                "Aprovado para cotacao",
                                ItemCategory.SAAS,
                                "os_windows_server",
                                BillingCycle.ANNUAL,
                                DataClassification.INTERNAL,
                                true),
                        "dir");

        assertEquals(CatalogInclusionStatus.APPROVED, response.status());
        assertEquals(99L, response.createdCatalogItemId());
        assertEquals("dir", response.decidedBy());
        assertNotNull(response.decidedAt());
        verify(auditService)
                .record(
                        isNull(),
                        eq("dir"),
                        isNull(),
                        eq("APPROVED"),
                        eq(CatalogInclusionRequestService.RULE_CATALOG_INCLUSION_APPROVED),
                        anyString(),
                        anyInt(),
                        anyInt(),
                        eq(BigDecimal.ZERO));
    }

    @Test
    void triageRejectUpdatesStatusAndAuditsWithoutCreatingCatalogItem() {
        CatalogInclusionRequest entity =
                new CatalogInclusionRequest(
                        "windows-server", null, 1, "teste", null, "alice", "TI", null);
        when(requestRepository.findByIdForUpdate(11L)).thenReturn(Optional.of(entity));
        when(requestRepository.save(any(CatalogInclusionRequest.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        CatalogInclusionRequestResponse response =
                service.triageRequest(
                        11L,
                        new TriageCatalogInclusionRequest(
                                CatalogInclusionStatus.REJECTED,
                                "Fora do roadmap",
                                null,
                                null,
                                null,
                                null,
                                null),
                        "dir");

        assertEquals(CatalogInclusionStatus.REJECTED, response.status());
        assertNull(response.createdCatalogItemId());
        verify(masterDataAdminService, never()).createCatalogItem(any(), any());
        verify(auditService)
                .record(
                        isNull(),
                        eq("dir"),
                        isNull(),
                        eq("REJECTED"),
                        eq(CatalogInclusionRequestService.RULE_CATALOG_INCLUSION_REJECTED),
                        anyString(),
                        eq(0),
                        eq(0),
                        eq(BigDecimal.ZERO));
    }

    @Test
    void triageThrowsConflictWhenAlreadyDecided() {
        CatalogInclusionRequest entity =
                new CatalogInclusionRequest(
                        "windows-server", null, 1, "teste", null, "alice", "TI", null);
        entity.reject("dir", "ja decidido", Instant.now(clock));
        when(requestRepository.findByIdForUpdate(12L)).thenReturn(Optional.of(entity));

        assertThrows(
                ConflictException.class,
                () ->
                        service.triageRequest(
                                12L,
                                new TriageCatalogInclusionRequest(
                                        CatalogInclusionStatus.REJECTED,
                                        "duplicado",
                                        null,
                                        null,
                                        null,
                                        null,
                                        null),
                                "dir"));
    }

    @Test
    void triageApproveRequiresHomologationFields() {
        CatalogInclusionRequest entity =
                new CatalogInclusionRequest(
                        "windows-server", null, 1, "teste", null, "alice", "TI", null);
        when(requestRepository.findByIdForUpdate(13L)).thenReturn(Optional.of(entity));

        UnprocessableEntityException ex =
                assertThrows(
                        UnprocessableEntityException.class,
                        () ->
                                service.triageRequest(
                                        13L,
                                        new TriageCatalogInclusionRequest(
                                                CatalogInclusionStatus.APPROVED,
                                                "ok",
                                                null,
                                                "",
                                                null,
                                                null,
                                                null),
                                        "dir"));

        assertEquals(
                CatalogInclusionRequestService.RULE_INVALID_HOMOLOGATION_DATA,
                ex.getRuleTriggered());
    }

    @Test
    void triageRejectsPendingDecision() {
        CatalogInclusionRequest entity =
                new CatalogInclusionRequest(
                        "windows-server", null, 1, "teste", null, "alice", "TI", null);
        when(requestRepository.findByIdForUpdate(14L)).thenReturn(Optional.of(entity));

        UnprocessableEntityException ex =
                assertThrows(
                        UnprocessableEntityException.class,
                        () ->
                                service.triageRequest(
                                        14L,
                                        new TriageCatalogInclusionRequest(
                                                CatalogInclusionStatus.PENDING_TRIAGE,
                                                "nao pode",
                                                null,
                                                null,
                                                null,
                                                null,
                                                null),
                                        "dir"));

        assertEquals(
                CatalogInclusionRequestService.RULE_INVALID_TRIAGE_DECISION, ex.getRuleTriggered());
    }

    @Test
    void createRequestRejectsForeignOrMissingConversationId() {
        UUID foreignConvId = UUID.randomUUID();
        when(catalogItemRepository.findByNormalizedItemName("windows-server"))
                .thenReturn(Optional.empty());
        com.portfolio.procurement.model.AgentConversation foreignConv =
                new com.portfolio.procurement.model.AgentConversation(
                        foreignConvId,
                        "bob",
                        "TI",
                        com.portfolio.procurement.model.AgentConversationStatus.ACTIVE,
                        java.time.OffsetDateTime.parse("2026-12-29T21:00:00Z"),
                        java.time.OffsetDateTime.parse("2026-12-28T21:00:00Z"));
        when(conversationRepository.findById(foreignConvId)).thenReturn(Optional.of(foreignConv));

        assertThrows(
                ResourceNotFoundException.class,
                () ->
                        service.createRequest(
                                new CreateCatalogInclusionRequest(
                                        "windows-server", null, 1, "teste", null, foreignConvId),
                                "alice",
                                "TI"));
    }

    @Test
    void triageApproveRejectsSanctionedFalse() {
        CatalogInclusionRequest entity =
                new CatalogInclusionRequest(
                        "windows-server", null, 1, "teste", null, "alice", "TI", null);
        when(requestRepository.findByIdForUpdate(15L)).thenReturn(Optional.of(entity));

        UnprocessableEntityException ex =
                assertThrows(
                        UnprocessableEntityException.class,
                        () ->
                                service.triageRequest(
                                        15L,
                                        new TriageCatalogInclusionRequest(
                                                CatalogInclusionStatus.APPROVED,
                                                "ok",
                                                ItemCategory.SAAS,
                                                "os_windows_server",
                                                BillingCycle.ANNUAL,
                                                DataClassification.INTERNAL,
                                                false),
                                        "dir"));

        assertEquals(
                CatalogInclusionRequestService.RULE_INVALID_HOMOLOGATION_DATA,
                ex.getRuleTriggered());
    }

    @Test
    void triageApproveRejectsSanctionedNull() {
        CatalogInclusionRequest entity =
                new CatalogInclusionRequest(
                        "windows-server", null, 1, "teste", null, "alice", "TI", null);
        when(requestRepository.findByIdForUpdate(16L)).thenReturn(Optional.of(entity));

        UnprocessableEntityException ex =
                assertThrows(
                        UnprocessableEntityException.class,
                        () ->
                                service.triageRequest(
                                        16L,
                                        new TriageCatalogInclusionRequest(
                                                CatalogInclusionStatus.APPROVED,
                                                "ok",
                                                ItemCategory.SAAS,
                                                "os_windows_server",
                                                BillingCycle.ANNUAL,
                                                DataClassification.INTERNAL,
                                                null),
                                        "dir"));

        assertEquals(
                CatalogInclusionRequestService.RULE_INVALID_HOMOLOGATION_DATA,
                ex.getRuleTriggered());
    }
}
