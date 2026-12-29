package com.portfolio.procurement.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.data.domain.Persistable;

@Entity
@Table(name = "idempotency_keys")
public class IdempotencyKeyRecord implements Persistable<String> {

    @Id
    @Column(name = "idempotency_key", nullable = false, length = 100)
    private String idempotencyKey;

    @Column(name = "request_hash", nullable = false, length = 64)
    private String requestHash;

    @Column(name = "purchase_order_id")
    private Long purchaseOrderId;

    @Column(name = "response_status", nullable = false)
    private Integer responseStatus;

    @Column(name = "response_payload", columnDefinition = "TEXT")
    private String responsePayload;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt = OffsetDateTime.now(ZoneOffset.UTC);

    @Transient private boolean isNew = true;

    protected IdempotencyKeyRecord() {}

    public IdempotencyKeyRecord(
            String idempotencyKey,
            String requestHash,
            Long purchaseOrderId,
            Integer responseStatus) {
        this(
                idempotencyKey,
                requestHash,
                purchaseOrderId,
                responseStatus,
                null,
                OffsetDateTime.now(ZoneOffset.UTC));
    }

    public IdempotencyKeyRecord(
            String idempotencyKey,
            String requestHash,
            Long purchaseOrderId,
            Integer responseStatus,
            String responsePayload) {
        this(
                idempotencyKey,
                requestHash,
                purchaseOrderId,
                responseStatus,
                responsePayload,
                OffsetDateTime.now(ZoneOffset.UTC));
    }

    public IdempotencyKeyRecord(
            String idempotencyKey,
            String requestHash,
            Long purchaseOrderId,
            Integer responseStatus,
            String responsePayload,
            OffsetDateTime createdAt) {
        this.idempotencyKey = idempotencyKey;
        this.requestHash = requestHash;
        this.purchaseOrderId = purchaseOrderId;
        this.responseStatus = responseStatus;
        this.responsePayload = responsePayload;
        this.createdAt = createdAt != null ? createdAt : OffsetDateTime.now(ZoneOffset.UTC);
        this.isNew = true;
    }

    @Override
    public String getId() {
        return idempotencyKey;
    }

    @Override
    public boolean isNew() {
        return isNew;
    }

    @PostLoad
    @PostPersist
    void markNotNew() {
        this.isNew = false;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public String getRequestHash() {
        return requestHash;
    }

    public Long getPurchaseOrderId() {
        return purchaseOrderId;
    }

    public Integer getResponseStatus() {
        return responseStatus;
    }

    public String getResponsePayload() {
        return responsePayload;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }
}
