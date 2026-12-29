package com.portfolio.procurement.service;

import com.portfolio.procurement.model.AgentConversation;
import com.portfolio.procurement.model.AgentConversationStatus;
import com.portfolio.procurement.repository.AgentConversationRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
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

    private static final Logger log = LoggerFactory.getLogger(ConversationExpirationJob.class);

    private final AgentConversationRepository conversationRepository;
    private final Clock clock;
    private final boolean enabled;
    private final Duration purgeGracePeriod;
    private final int batchSize;

    @Autowired
    public ConversationExpirationJob(
            AgentConversationRepository conversationRepository,
            Clock clock,
            @Value("${procurement.conversation.enabled:true}") boolean enabled,
            @Value("${procurement.conversation.purge-grace-period:P7D}") Duration purgeGracePeriod,
            @Value("${procurement.conversation.batch-size:100}") int batchSize) {
        this.conversationRepository = conversationRepository;
        this.clock = clock;
        this.enabled = enabled;
        this.purgeGracePeriod = purgeGracePeriod != null ? purgeGracePeriod : Duration.ofDays(7);
        this.batchSize = batchSize > 0 ? batchSize : 100;
    }

    @Scheduled(fixedDelayString = "${procurement.conversation.sweep-interval:PT1H}")
    @Transactional
    public int expireAndPurgeConversations() {
        if (!enabled) {
            return 0;
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        int expiredCount = expireDueConversations(now);
        int purgedCount = purgeExpiredConversations(now);
        return expiredCount + purgedCount;
    }

    private int expireDueConversations(OffsetDateTime now) {
        List<AgentConversation> due =
                conversationRepository.findExpiredActiveForUpdateSkipLocked(now, batchSize);
        if (due.isEmpty()) {
            return 0;
        }
        for (AgentConversation conversation : due) {
            conversation.markStatus(AgentConversationStatus.EXPIRED, now);
        }
        conversationRepository.saveAll(due);
        log.info("Marked {} overdue agent conversation(s) as EXPIRED", due.size());
        return due.size();
    }

    private int purgeExpiredConversations(OffsetDateTime now) {
        OffsetDateTime purgeCutoff = now.minus(purgeGracePeriod);
        List<AgentConversation> purgeable =
                conversationRepository.findPurgeableExpiredForUpdateSkipLocked(
                        purgeCutoff, batchSize);
        if (purgeable.isEmpty()) {
            return 0;
        }
        conversationRepository.deleteAll(purgeable);
        log.info(
                "Purged {} expired agent conversation(s) older than {} without active idempotency keys",
                purgeable.size(),
                purgeCutoff);
        return purgeable.size();
    }
}
