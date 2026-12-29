package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.AgentConversation;
import jakarta.persistence.LockModeType;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AgentConversationRepository extends JpaRepository<AgentConversation, UUID> {

    @Query(
            "SELECT c FROM AgentConversation c "
                    + "WHERE LOWER(TRIM(c.ownerSub)) = LOWER(TRIM(:ownerSub)) "
                    + "ORDER BY c.updatedAt DESC, c.id DESC")
    List<AgentConversation> findByOwnerSubNormalizedOrderByUpdatedAtDesc(
            @Param("ownerSub") String ownerSub, Pageable pageable);

    @Query(
            "SELECT c FROM AgentConversation c "
                    + "WHERE c.id = :id AND LOWER(TRIM(c.ownerSub)) = LOWER(TRIM(:ownerSub))")
    Optional<AgentConversation> findByIdAndOwnerSubNormalized(
            @Param("id") UUID id, @Param("ownerSub") String ownerSub);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
            "SELECT c FROM AgentConversation c "
                    + "WHERE c.id = :id AND LOWER(TRIM(c.ownerSub)) = LOWER(TRIM(:ownerSub))")
    Optional<AgentConversation> findByIdAndOwnerSubNormalizedForUpdate(
            @Param("id") UUID id, @Param("ownerSub") String ownerSub);

    @Query(
            value =
                    """
                    SELECT * FROM agent_conversations
                    WHERE status <> 'EXPIRED'
                      AND expires_at <= :now
                    ORDER BY expires_at ASC
                    LIMIT :limit
                    FOR UPDATE SKIP LOCKED
                    """,
            nativeQuery = true)
    List<AgentConversation> findExpiredActiveForUpdateSkipLocked(
            @Param("now") OffsetDateTime now, @Param("limit") int limit);

    @Query(
            value =
                    """
                    SELECT c.* FROM agent_conversations c
                    WHERE c.status = 'EXPIRED'
                      AND c.expires_at <= :purgeCutoff
                      AND NOT EXISTS (
                          SELECT 1 FROM agent_messages m
                          INNER JOIN idempotency_keys ik ON ik.idempotency_key = m.idempotency_key
                          WHERE m.conversation_id = c.id
                      )
                    ORDER BY c.expires_at ASC
                    LIMIT :limit
                    FOR UPDATE SKIP LOCKED
                    """,
            nativeQuery = true)
    List<AgentConversation> findPurgeableExpiredForUpdateSkipLocked(
            @Param("purgeCutoff") OffsetDateTime purgeCutoff, @Param("limit") int limit);
}
