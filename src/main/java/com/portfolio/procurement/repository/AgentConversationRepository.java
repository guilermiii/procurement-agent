package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.AgentConversation;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AgentConversationRepository extends JpaRepository<AgentConversation, UUID> {

    @Query(
            "SELECT c FROM AgentConversation c "
                    + "WHERE LOWER(TRIM(c.ownerSub)) = LOWER(TRIM(:ownerSub)) "
                    + "ORDER BY c.updatedAt DESC")
    List<AgentConversation> findByOwnerSubNormalizedOrderByUpdatedAtDesc(
            @Param("ownerSub") String ownerSub, Pageable pageable);

    @Query(
            "SELECT c FROM AgentConversation c "
                    + "WHERE c.id = :id AND LOWER(TRIM(c.ownerSub)) = LOWER(TRIM(:ownerSub))")
    Optional<AgentConversation> findByIdAndOwnerSubNormalized(
            @Param("id") UUID id, @Param("ownerSub") String ownerSub);
}
