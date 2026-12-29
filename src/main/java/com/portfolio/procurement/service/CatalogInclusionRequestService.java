package com.portfolio.procurement.service;

import com.portfolio.procurement.dto.CatalogInclusionRequestResponse;
import com.portfolio.procurement.dto.CatalogLookupResponse;
import com.portfolio.procurement.dto.CreateCatalogInclusionRequest;
import com.portfolio.procurement.dto.CreateCatalogItemRequest;
import com.portfolio.procurement.dto.TriageCatalogInclusionRequest;
import com.portfolio.procurement.model.CatalogInclusionRequest;
import com.portfolio.procurement.model.CatalogInclusionStatus;
import com.portfolio.procurement.repository.AgentConversationRepository;
import com.portfolio.procurement.repository.CatalogInclusionRequestRepository;
import com.portfolio.procurement.repository.CatalogItemRepository;
import com.portfolio.procurement.rules.BusinessRule;
import com.portfolio.procurement.rules.RuleCode;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@BusinessRule(
        id = "RN-26",
        title = "Solicitacao, deduplicacao e triagem de inclusao no catalogo",
        phase = "CATALOG_INCLUSION",
        summary =
                "Deduplica PENDING_TRIAGE por item normalizado (409), exige FOR UPDATE na triagem e sanctioned=true explicito ao aprovar.",
        codes = {
            RuleCode.CATALOG_INCLUSION_REQUESTED,
            RuleCode.CATALOG_INCLUSION_APPROVED,
            RuleCode.CATALOG_INCLUSION_REJECTED,
            RuleCode.CATALOG_ITEM_ALREADY_EXISTS,
            RuleCode.CATALOG_INCLUSION_ALREADY_PENDING,
            RuleCode.INVALID_TRIAGE_DECISION,
            RuleCode.INVALID_HOMOLOGATION_DATA
        })
public class CatalogInclusionRequestService {

    private static final Logger log = LoggerFactory.getLogger(CatalogInclusionRequestService.class);

    public static final String RULE_CATALOG_INCLUSION_REQUESTED =
            RuleCode.CATALOG_INCLUSION_REQUESTED.code();
    public static final String RULE_CATALOG_INCLUSION_APPROVED =
            RuleCode.CATALOG_INCLUSION_APPROVED.code();
    public static final String RULE_CATALOG_INCLUSION_REJECTED =
            RuleCode.CATALOG_INCLUSION_REJECTED.code();
    public static final String RULE_CATALOG_ITEM_ALREADY_EXISTS =
            RuleCode.CATALOG_ITEM_ALREADY_EXISTS.code();
    public static final String RULE_CATALOG_INCLUSION_ALREADY_PENDING =
            RuleCode.CATALOG_INCLUSION_ALREADY_PENDING.code();
    public static final String RULE_INVALID_TRIAGE_DECISION =
            RuleCode.INVALID_TRIAGE_DECISION.code();
    public static final String RULE_INVALID_HOMOLOGATION_DATA =
            RuleCode.INVALID_HOMOLOGATION_DATA.code();

    private final CatalogInclusionRequestRepository requestRepository;
    private final CatalogItemRepository catalogItemRepository;
    private final AgentConversationRepository conversationRepository;
    private final MasterDataAdminService masterDataAdminService;
    private final AuditService auditService;
    private final Clock clock;

    public CatalogInclusionRequestService(
            CatalogInclusionRequestRepository requestRepository,
            CatalogItemRepository catalogItemRepository,
            AgentConversationRepository conversationRepository,
            MasterDataAdminService masterDataAdminService,
            AuditService auditService,
            Clock clock) {
        this.requestRepository = requestRepository;
        this.catalogItemRepository = catalogItemRepository;
        this.conversationRepository = conversationRepository;
        this.masterDataAdminService = masterDataAdminService;
        this.auditService = auditService;
        this.clock = clock;
    }

    @Transactional
    public CatalogInclusionRequestResponse createRequest(
            CreateCatalogInclusionRequest request, String requesterSub, String department) {
        String cleanName = request.itemName().trim();
        catalogItemRepository
                .findByNormalizedItemName(cleanName)
                .ifPresent(
                        existing -> {
                            throw new UnprocessableEntityException(
                                    RULE_CATALOG_ITEM_ALREADY_EXISTS,
                                    "O item '"
                                            + existing.getItemName()
                                            + "' ja existe no catalogo homologado.");
                        });

        if (requestRepository.existsPendingTriageByNormalizedItemName(cleanName)) {
            throw new ConflictException(
                    "Ja existe uma solicitacao pendente de triagem para o item '"
                            + cleanName
                            + "'.",
                    RULE_CATALOG_INCLUSION_ALREADY_PENDING);
        }

        String cleanEdition = trimToNull(request.editionOrVersion());
        String cleanTeam = trimToNull(request.beneficiaryTeam());
        String cleanJustification = request.justification().trim();
        String safeRequester =
                requesterSub != null && !requesterSub.isBlank() ? requesterSub.trim() : "unknown";
        String safeDepartment =
                department != null && !department.isBlank() ? department.trim() : "TI";

        if (request.conversationId() != null) {
            boolean ownsConversation =
                    conversationRepository
                            .findById(request.conversationId())
                            .map(
                                    c ->
                                            c.getOwnerSub() != null
                                                    && c.getOwnerSub()
                                                            .trim()
                                                            .equalsIgnoreCase(safeRequester))
                            .orElse(false);
            if (!ownsConversation) {
                throw new ResourceNotFoundException(
                        "Conversa nao encontrada: " + request.conversationId());
            }
        }

        CatalogInclusionRequest saved =
                requestRepository.save(
                        new CatalogInclusionRequest(
                                cleanName,
                                cleanEdition,
                                request.estimatedQuantity(),
                                cleanJustification,
                                cleanTeam,
                                safeRequester,
                                safeDepartment,
                                request.conversationId(),
                                Instant.now(clock)));

        auditService.record(
                null,
                safeRequester,
                null,
                CatalogInclusionStatus.PENDING_TRIAGE.name(),
                RULE_CATALOG_INCLUSION_REQUESTED,
                "Solicitacao #"
                        + saved.getId()
                        + " de inclusao no catalogo para '"
                        + saved.getItemName()
                        + "' (qtd estimada: "
                        + saved.getEstimatedQuantity()
                        + "). Compra depende de homologacao e 3 cotacoes ACTIVE.",
                0,
                0,
                BigDecimal.ZERO);

        log.info(
                "Catalog inclusion request created id={} item={} requester={} department={}",
                saved.getId(),
                sanitizeForLog(saved.getItemName()),
                sanitizeForLog(safeRequester),
                sanitizeForLog(safeDepartment));
        return toResponse(saved);
    }

    @Transactional(readOnly = true)
    public List<CatalogInclusionRequestResponse> listRequests(
            CatalogInclusionStatus status, String requesterSub, boolean isAdmin) {
        return listRequests(status, requesterSub, isAdmin, PaginationSupport.DEFAULT_LIST_LIMIT, 0);
    }

    @Transactional(readOnly = true)
    public List<CatalogInclusionRequestResponse> listRequests(
            CatalogInclusionStatus status,
            String requesterSub,
            boolean isAdmin,
            int limit,
            int page) {
        var pageable = PaginationSupport.toPageable(limit, page);
        List<CatalogInclusionRequest> rows;
        if (isAdmin) {
            rows =
                    status != null
                            ? requestRepository.findByStatusOrderByCreatedAtDescIdDesc(
                                    status, pageable)
                            : requestRepository.findAllByOrderByCreatedAtDescIdDesc(pageable);
        } else {
            String safeRequester =
                    requesterSub != null ? requesterSub.trim().toLowerCase(Locale.ROOT) : "";
            rows =
                    status != null
                            ? requestRepository
                                    .findByRequesterSubIgnoreCaseAndStatusOrderByCreatedAtDescIdDesc(
                                            safeRequester, status, pageable)
                            : requestRepository
                                    .findByRequesterSubIgnoreCaseOrderByCreatedAtDescIdDesc(
                                            safeRequester, pageable);
        }
        return rows.stream().map(CatalogInclusionRequestService::toResponse).toList();
    }

    @Transactional
    public CatalogInclusionRequestResponse triageRequest(
            Long requestId, TriageCatalogInclusionRequest request, String actorSub) {
        CatalogInclusionRequest entity =
                requestRepository
                        .findByIdForUpdate(requestId)
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                "Solicitacao de inclusao nao encontrada: "
                                                        + requestId));

        if (entity.getStatus() != CatalogInclusionStatus.PENDING_TRIAGE) {
            throw new ConflictException(
                    "Solicitacao de inclusao #"
                            + requestId
                            + " ja foi triada com status "
                            + entity.getStatus());
        }

        if (request.decision() == CatalogInclusionStatus.PENDING_TRIAGE) {
            throw new UnprocessableEntityException(
                    RULE_INVALID_TRIAGE_DECISION,
                    "A decisao de triagem deve ser APPROVED ou REJECTED.");
        }

        String safeActor = actorSub != null && !actorSub.isBlank() ? actorSub.trim() : "unknown";
        String cleanNotes = trimToNull(request.triageNotes());
        Instant now = Instant.now(clock);

        if (request.decision() == CatalogInclusionStatus.REJECTED) {
            entity.reject(safeActor, cleanNotes, now);
            CatalogInclusionRequest saved = requestRepository.save(entity);
            auditService.record(
                    null,
                    safeActor,
                    null,
                    CatalogInclusionStatus.REJECTED.name(),
                    RULE_CATALOG_INCLUSION_REJECTED,
                    "Solicitacao #"
                            + saved.getId()
                            + " ('"
                            + saved.getItemName()
                            + "') rejeitada na triagem."
                            + (cleanNotes != null ? " Observacoes: " + cleanNotes : ""),
                    0,
                    0,
                    BigDecimal.ZERO);
            log.info(
                    "Catalog inclusion request rejected id={} actor={}",
                    saved.getId(),
                    sanitizeForLog(safeActor));
            return toResponse(saved);
        }

        // APPROVED: homologate into catalog_items with 0 quotes (3 ACTIVE quotes still enforced
        // before purchase)
        if (request.category() == null
                || request.capabilityKey() == null
                || request.capabilityKey().isBlank()
                || request.billingCycle() == null
                || request.dataClassification() == null) {
            throw new UnprocessableEntityException(
                    RULE_INVALID_HOMOLOGATION_DATA,
                    "Para homologar o item no catalogo, informe categoria, capabilityKey, ciclo de cobranca e classificacao de dados.");
        }

        if (!Boolean.TRUE.equals(request.sanctioned())) {
            throw new UnprocessableEntityException(
                    RULE_INVALID_HOMOLOGATION_DATA,
                    "Para homologar o item na triagem, informe explicitamente sanctioned=true.");
        }

        CatalogLookupResponse createdItem =
                masterDataAdminService.createCatalogItem(
                        new CreateCatalogItemRequest(
                                entity.getItemName(),
                                request.category(),
                                request.capabilityKey().trim(),
                                request.billingCycle(),
                                request.dataClassification(),
                                true),
                        safeActor);

        entity.approve(safeActor, cleanNotes, createdItem.id(), now);
        CatalogInclusionRequest saved = requestRepository.save(entity);

        auditService.record(
                null,
                safeActor,
                null,
                CatalogInclusionStatus.APPROVED.name(),
                RULE_CATALOG_INCLUSION_APPROVED,
                "Solicitacao #"
                        + saved.getId()
                        + " homologada como item de catalogo #"
                        + createdItem.id()
                        + " ('"
                        + createdItem.itemName()
                        + "'). Requer 3 cotacoes de fornecedores ACTIVE antes de habilitar compra.",
                0,
                0,
                BigDecimal.ZERO);

        log.info(
                "Catalog inclusion request approved id={} catalogItemId={} actor={}",
                saved.getId(),
                createdItem.id(),
                sanitizeForLog(safeActor));
        return toResponse(saved);
    }

    private static CatalogInclusionRequestResponse toResponse(CatalogInclusionRequest entity) {
        return new CatalogInclusionRequestResponse(
                entity.getId(),
                entity.getItemName(),
                entity.getEditionOrVersion(),
                entity.getEstimatedQuantity(),
                entity.getJustification(),
                entity.getBeneficiaryTeam(),
                entity.getRequesterSub(),
                entity.getDepartment(),
                entity.getConversationId(),
                entity.getStatus(),
                entity.getTriageNotes(),
                entity.getDecidedBy(),
                entity.getDecidedAt(),
                entity.getCreatedCatalogItemId(),
                entity.getCreatedAt(),
                entity.getUpdatedAt());
    }

    private static String trimToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private static String sanitizeForLog(String value) {
        return value == null ? "-" : value.replace('\r', '_').replace('\n', '_');
    }
}
