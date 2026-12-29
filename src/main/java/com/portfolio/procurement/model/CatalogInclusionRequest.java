package com.portfolio.procurement.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "catalog_inclusion_requests")
public class CatalogInclusionRequest {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "item_name", nullable = false, length = 200)
    private String itemName;

    @Column(name = "edition_or_version", length = 120)
    private String editionOrVersion;

    @Column(name = "estimated_quantity", nullable = false)
    private Integer estimatedQuantity;

    @Column(name = "justification", nullable = false, columnDefinition = "TEXT")
    private String justification;

    @Column(name = "beneficiary_team", length = 100)
    private String beneficiaryTeam;

    @Column(name = "requester_sub", nullable = false, length = 120)
    private String requesterSub;

    @Column(name = "department", nullable = false, length = 50)
    private String department;

    @Column(name = "conversation_id")
    private UUID conversationId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    private CatalogInclusionStatus status = CatalogInclusionStatus.PENDING_TRIAGE;

    @Column(name = "triage_notes", columnDefinition = "TEXT")
    private String triageNotes;

    @Column(name = "decided_by", length = 120)
    private String decidedBy;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "created_catalog_item_id")
    private Long createdCatalogItemId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected CatalogInclusionRequest() {}

    public CatalogInclusionRequest(
            String itemName,
            String editionOrVersion,
            Integer estimatedQuantity,
            String justification,
            String beneficiaryTeam,
            String requesterSub,
            String department,
            UUID conversationId) {
        this(
                itemName,
                editionOrVersion,
                estimatedQuantity,
                justification,
                beneficiaryTeam,
                requesterSub,
                department,
                conversationId,
                null);
    }

    public CatalogInclusionRequest(
            String itemName,
            String editionOrVersion,
            Integer estimatedQuantity,
            String justification,
            String beneficiaryTeam,
            String requesterSub,
            String department,
            UUID conversationId,
            Instant createdAt) {
        this.itemName = itemName;
        this.editionOrVersion = editionOrVersion;
        this.estimatedQuantity = estimatedQuantity;
        this.justification = justification;
        this.beneficiaryTeam = beneficiaryTeam;
        this.requesterSub = requesterSub;
        this.department = department;
        this.conversationId = conversationId;
        this.status = CatalogInclusionStatus.PENDING_TRIAGE;
        if (createdAt != null) {
            this.createdAt = createdAt;
            this.updatedAt = createdAt;
        }
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (this.createdAt == null) {
            this.createdAt = now;
        }
        if (this.updatedAt == null) {
            this.updatedAt = this.createdAt;
        }
    }

    @PreUpdate
    void onUpdate() {
        if (this.updatedAt == null) {
            this.updatedAt = Instant.now();
        }
    }

    public void approve(String actorSub, String notes, Long catalogItemId, Instant decidedAt) {
        this.status = CatalogInclusionStatus.APPROVED;
        this.decidedBy = actorSub;
        this.triageNotes = notes;
        this.createdCatalogItemId = catalogItemId;
        this.decidedAt = decidedAt;
        if (decidedAt != null) {
            this.updatedAt = decidedAt;
        }
    }

    public void reject(String actorSub, String notes, Instant decidedAt) {
        this.status = CatalogInclusionStatus.REJECTED;
        this.decidedBy = actorSub;
        this.triageNotes = notes;
        this.decidedAt = decidedAt;
        if (decidedAt != null) {
            this.updatedAt = decidedAt;
        }
    }

    public Long getId() {
        return id;
    }

    public String getItemName() {
        return itemName;
    }

    public String getEditionOrVersion() {
        return editionOrVersion;
    }

    public Integer getEstimatedQuantity() {
        return estimatedQuantity;
    }

    public String getJustification() {
        return justification;
    }

    public String getBeneficiaryTeam() {
        return beneficiaryTeam;
    }

    public String getRequesterSub() {
        return requesterSub;
    }

    public String getDepartment() {
        return department;
    }

    public UUID getConversationId() {
        return conversationId;
    }

    public CatalogInclusionStatus getStatus() {
        return status;
    }

    public String getTriageNotes() {
        return triageNotes;
    }

    public String getDecidedBy() {
        return decidedBy;
    }

    public Instant getDecidedAt() {
        return decidedAt;
    }

    public Long getCreatedCatalogItemId() {
        return createdCatalogItemId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
