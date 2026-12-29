package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.AgentMessage;
import com.portfolio.procurement.model.AgentMessageRole;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AgentMessageRepository extends JpaRepository<AgentMessage, Long> {

    List<AgentMessage> findByConversationIdOrderByCreatedAtDescIdDesc(
            UUID conversationId, Pageable pageable);

    List<AgentMessage> findByConversationIdOrderByCreatedAtAscIdAsc(UUID conversationId);

    Optional<AgentMessage> findFirstByConversationIdAndRoleOrderByCreatedAtDescIdDesc(
            UUID conversationId, AgentMessageRole role);

    Optional<AgentMessage> findFirstByIdempotencyKeyAndRole(
            String idempotencyKey, AgentMessageRole role);

    @Query(
            value =
                    """
                    SELECT COALESCE(
                        NULLIF(BTRIM(m.structured_payload->>'beneficiaryTeam'), ''),
                        NULLIF(BTRIM(m.structured_payload->'confirmationPreview'->>'beneficiaryTeam'), '')
                    )
                    FROM agent_messages m
                    WHERE m.conversation_id = :conversationId
                      AND m.role = 'ASSISTANT'
                      AND m.structured_payload IS NOT NULL
                      AND (
                          NULLIF(BTRIM(m.structured_payload->>'beneficiaryTeam'), '') IS NOT NULL
                          OR NULLIF(BTRIM(m.structured_payload->'confirmationPreview'->>'beneficiaryTeam'), '') IS NOT NULL
                      )
                    ORDER BY m.created_at DESC, m.id DESC
                    LIMIT 1
                    """,
            nativeQuery = true)
    Optional<String> findLatestBeneficiaryTeamByConversationId(
            @Param("conversationId") UUID conversationId);
}
