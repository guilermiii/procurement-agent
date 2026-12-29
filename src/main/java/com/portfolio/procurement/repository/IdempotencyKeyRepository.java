package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.IdempotencyKeyRecord;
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
}
