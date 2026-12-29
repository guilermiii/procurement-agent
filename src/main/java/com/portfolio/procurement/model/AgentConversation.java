package com.portfolio.procurement.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "agent_conversations")
public class AgentConversation {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "owner_sub", nullable = false, length = 120)
    private String ownerSub;

    @Column(name = "department", nullable = false, length = 50)
    private String department;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private AgentConversationStatus status;

    @Column(name = "expires_at", nullable = false)
    private OffsetDateTime expiresAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    protected AgentConversation() {}

    public AgentConversation(
            UUID id,
            String ownerSub,
            String department,
            AgentConversationStatus status,
            OffsetDateTime expiresAt,
            OffsetDateTime now) {
        this.id = id;
        this.ownerSub = ownerSub;
        this.department = department;
        this.status = status;
        this.expiresAt = expiresAt;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public UUID getId() {
        return id;
    }

    public String getOwnerSub() {
        return ownerSub;
    }

    public String getDepartment() {
        return department;
    }

    public AgentConversationStatus getStatus() {
        return status;
    }

    public OffsetDateTime getExpiresAt() {
        return expiresAt;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public OffsetDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void touch(OffsetDateTime now) {
        this.updatedAt = now;
    }

    public void markStatus(AgentConversationStatus newStatus, OffsetDateTime now) {
        this.status = newStatus;
        this.updatedAt = now;
    }
}
