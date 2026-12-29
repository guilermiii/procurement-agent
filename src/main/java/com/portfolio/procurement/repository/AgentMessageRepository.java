package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.AgentMessage;
import com.portfolio.procurement.model.AgentMessageRole;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AgentMessageRepository extends JpaRepository<AgentMessage, Long> {

    List<AgentMessage> findByConversationIdOrderByCreatedAtDescIdDesc(
            UUID conversationId, Pageable pageable);

    List<AgentMessage> findByConversationIdOrderByCreatedAtAscIdAsc(UUID conversationId);

    Optional<AgentMessage> findFirstByIdempotencyKeyAndRole(
            String idempotencyKey, AgentMessageRole role);
}
