package com.portfolio.procurement.service;

import com.portfolio.procurement.model.AuditLog;
import com.portfolio.procurement.repository.AuditLogRepository;
import com.portfolio.procurement.rules.BusinessRule;
import java.math.BigDecimal;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

@Service
@BusinessRule(
        id = "RN-16",
        title = "Registro imutavel de auditoria e custo LLM",
        phase = "GOVERNANCE",
        summary =
                "Persiste decisao, ruleTriggered, justificativa, tokens e custo USD em audit_logs.")
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);

    private final AuditLogRepository auditLogRepository;

    public AuditService(AuditLogRepository auditLogRepository) {
        this.auditLogRepository = auditLogRepository;
    }

    public AuditLog record(
            Long purchaseOrderId,
            String requester,
            Long supplierId,
            String decision,
            String ruleTriggered,
            String agentJustification,
            int promptTokens,
            int completionTokens,
            BigDecimal estimatedCostUsd) {
        AuditLog entry =
                new AuditLog(
                        purchaseOrderId,
                        requester,
                        supplierId,
                        decision,
                        ruleTriggered,
                        agentJustification,
                        promptTokens,
                        completionTokens,
                        estimatedCostUsd);
        AuditLog saved = auditLogRepository.save(entry);
        log.info(
                "Audit recorded orderId={} decision={} rule={} tokens={}/{} cost={}",
                purchaseOrderId,
                decision,
                ruleTriggered,
                promptTokens,
                completionTokens,
                saved.getEstimatedCostUsd());
        return saved;
    }

    public List<AuditLog> findByOrderId(Long purchaseOrderId) {
        return auditLogRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(purchaseOrderId);
    }

    public List<AuditLog> findAll() {
        return auditLogRepository.findAll(Sort.by(Sort.Direction.DESC, "createdAt", "id"));
    }

    public List<AuditLog> findAll(int limit, int page) {
        return auditLogRepository.findAllByOrderByCreatedAtDescIdDesc(
                PaginationSupport.toPageable(limit, page));
    }

    public List<AuditLog> findByRequester(String requester) {
        return auditLogRepository.findByRequesterNormalizedOrderByCreatedAtDescIdDesc(requester);
    }

    public List<AuditLog> findByRequester(String requester, int limit, int page) {
        return auditLogRepository.findByRequesterNormalizedOrderByCreatedAtDescIdDesc(
                requester, PaginationSupport.toPageable(limit, page));
    }
}
