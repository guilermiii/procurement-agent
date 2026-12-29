package com.portfolio.procurement.service;

import com.portfolio.procurement.model.AgentConversation;
import com.portfolio.procurement.repository.AgentConversationRepository;
import com.portfolio.procurement.repository.IdempotencyKeyRepository;
import com.portfolio.procurement.rules.BusinessRule;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class ConversationExpirationJob {

    public static final String SYSTEM_JOB = "system:conversation-expiration";
    static final int MAX_DRAIN_BATCHES = 10;

    private static final Logger log = LoggerFactory.getLogger(ConversationExpirationJob.class);

    private final AgentConversationRepository conversationRepository;
    private final IdempotencyKeyRepository idempotencyKeyRepository;
    private final Clock clock;
    private final boolean enabled;
    private final Duration purgeGracePeriod;
    private final Duration idempotencyTtl;
    private final int batchSize;

    public ConversationExpirationJob(
            AgentConversationRepository conversationRepository,
            Clock clock,
            boolean enabled,
            Duration purgeGracePeriod,
            int batchSize) {
        this(
                conversationRepository,
                null,
                clock,
                enabled,
                purgeGracePeriod,
                Duration.ofDays(37),
                batchSize);
    }

    @Autowired
    public ConversationExpirationJob(
            AgentConversationRepository conversationRepository,
            IdempotencyKeyRepository idempotencyKeyRepository,
            Clock clock,
            @Value("${procurement.conversation.enabled:true}") boolean enabled,
            @Value("${procurement.conversation.purge-grace-period:P7D}") Duration purgeGracePeriod,
            @Value("${procurement.idempotency.ttl:P37D}") Duration idempotencyTtl,
            @Value("${procurement.conversation.batch-size:100}") int batchSize) {
        this.conversationRepository = conversationRepository;
        this.idempotencyKeyRepository = idempotencyKeyRepository;
        this.clock = clock;
        this.enabled = enabled;
        this.purgeGracePeriod = purgeGracePeriod != null ? purgeGracePeriod : Duration.ofDays(7);
        this.idempotencyTtl = idempotencyTtl != null ? idempotencyTtl : Duration.ofDays(37);
        this.batchSize = batchSize > 0 ? batchSize : 100;
    }

    @Scheduled(fixedDelayString = "${procurement.conversation.sweep-interval:PT1H}")
    @Transactional
    @BusinessRule(
            id = "RN-27",
            title = "Retencao e expurgo LGPD automatico em 3 estagios",
            phase = "LGPD",
            summary =
                    "Expira conversas ACTIVE vencidas (P30D), purga EXPIRED apos P7D preservando POs/audit_logs e remove chaves idempotentes sem PO apos P37D.")
    public int expireAndPurgeConversations() {
        if (!enabled) {
            return 0;
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        int expiredCount = expireDueConversations(now);
        int purgedCount = purgeExpiredConversations(now);
        purgeExpiredNonOrderIdempotencyKeys(now);
        return expiredCount + purgedCount;
    }

    private int expireDueConversations(OffsetDateTime now) {
        int totalExpired = 0;
        for (int batch = 0; batch < MAX_DRAIN_BATCHES; batch++) {
            List<AgentConversation> due =
                    conversationRepository.findExpiredActiveForUpdateSkipLocked(now, batchSize);
            if (due.isEmpty()) {
                break;
            }
            List<UUID> dueIds = due.stream().map(AgentConversation::getId).toList();
            totalExpired += conversationRepository.markExpiredByIds(dueIds, now);
            if (due.size() < batchSize) {
                break;
            }
        }
        if (totalExpired > 0) {
            log.info("Marked {} overdue agent conversation(s) as EXPIRED", totalExpired);
        }
        return totalExpired;
    }

    private int purgeExpiredConversations(OffsetDateTime now) {
        OffsetDateTime purgeCutoff = now.minus(purgeGracePeriod);
        List<AgentConversation> purgeable =
                conversationRepository.findPurgeableExpiredForUpdateSkipLocked(
                        purgeCutoff, batchSize);
        if (purgeable.isEmpty()) {
            return 0;
        }
        List<UUID> purgeableIds = purgeable.stream().map(AgentConversation::getId).toList();
        int scrubbedPayloads = 0;
        if (idempotencyKeyRepository != null && !purgeableIds.isEmpty()) {
            scrubbedPayloads =
                    idempotencyKeyRepository.clearResponsePayloadByConversationIds(purgeableIds);
        }
        conversationRepository.deleteAllById(purgeableIds);
        log.info(
                "Purged {} expired agent conversation(s) with updated_at <= {} (scrubbed {} idempotency payload(s))",
                purgeableIds.size(),
                purgeCutoff,
                scrubbedPayloads);
        return purgeableIds.size();
    }

    private void purgeExpiredNonOrderIdempotencyKeys(OffsetDateTime now) {
        if (idempotencyKeyRepository == null) {
            return;
        }
        OffsetDateTime cutoff = now.minus(idempotencyTtl);
        int deletedKeys = idempotencyKeyRepository.deleteExpiredWithoutOrder(cutoff, batchSize);
        if (deletedKeys > 0) {
            log.info(
                    "Purged {} expired non-order idempotency key(s) older than {}",
                    deletedKeys,
                    cutoff);
        }
    }
}
