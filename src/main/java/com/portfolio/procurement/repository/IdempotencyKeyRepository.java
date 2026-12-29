package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.IdempotencyKeyRecord;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKeyRecord, String> {

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
            value =
                    """
                    UPDATE idempotency_keys ik
                    SET response_payload = NULL
                    WHERE ik.response_payload IS NOT NULL
                      AND EXISTS (
                          SELECT 1 FROM agent_messages m
                          WHERE m.conversation_id = :conversationId
                            AND m.idempotency_key = ik.idempotency_key
                      )
                    """,
            nativeQuery = true)
    int clearResponsePayloadByConversationId(@Param("conversationId") UUID conversationId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
            value =
                    """
                    UPDATE idempotency_keys ik
                    SET response_payload = NULL
                    WHERE ik.response_payload IS NOT NULL
                      AND EXISTS (
                          SELECT 1 FROM agent_messages m
                          WHERE m.conversation_id IN (:conversationIds)
                            AND m.idempotency_key = ik.idempotency_key
                      )
                    """,
            nativeQuery = true)
    int clearResponsePayloadByConversationIds(
            @Param("conversationIds") Collection<UUID> conversationIds);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
            value =
                    """
                    UPDATE idempotency_keys
                    SET response_payload = :responsePayload
                    WHERE idempotency_key = :idempotencyKey
                      AND request_hash = :requestHash
                      AND response_payload IS NULL
                    """,
            nativeQuery = true)
    int fillResponsePayloadIfNull(
            @Param("idempotencyKey") String idempotencyKey,
            @Param("requestHash") String requestHash,
            @Param("responsePayload") String responsePayload);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
            value =
                    """
                    DELETE FROM idempotency_keys
                    WHERE idempotency_key IN (
                        SELECT idempotency_key FROM idempotency_keys
                        WHERE purchase_order_id IS NULL
                          AND created_at <= :cutoff
                        ORDER BY created_at ASC
                        LIMIT :limit
                    )
                    """,
            nativeQuery = true)
    int deleteExpiredWithoutOrder(
            @Param("cutoff") OffsetDateTime cutoff, @Param("limit") int limit);
}
