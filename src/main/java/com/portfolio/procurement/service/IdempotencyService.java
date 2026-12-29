package com.portfolio.procurement.service;

import com.portfolio.procurement.dto.AgentOrderConfirmRequest;
import com.portfolio.procurement.dto.CreateOrderRequest;
import com.portfolio.procurement.model.IdempotencyKeyRecord;
import com.portfolio.procurement.repository.IdempotencyKeyRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class IdempotencyService {

    private final IdempotencyKeyRepository idempotencyKeyRepository;

    public IdempotencyService(IdempotencyKeyRepository idempotencyKeyRepository) {
        this.idempotencyKeyRepository = idempotencyKeyRepository;
    }

    public Optional<IdempotencyKeyRecord> findAndValidate(String key, String requestHash) {
        Optional<IdempotencyKeyRecord> existing = idempotencyKeyRepository.findById(key);
        if (existing.isPresent()) {
            String storedHash = existing.get().getRequestHash();
            if (storedHash == null
                    || requestHash == null
                    || !MessageDigest.isEqual(
                            storedHash.getBytes(StandardCharsets.UTF_8),
                            requestHash.getBytes(StandardCharsets.UTF_8))) {
                throw new ConflictException("Idempotency-Key ja utilizada com payload diferente");
            }
        }
        return existing;
    }

    public IdempotencyKeyRecord save(
            String key, String requestHash, Long purchaseOrderId, int responseStatus) {
        return save(key, requestHash, purchaseOrderId, responseStatus, null);
    }

    public IdempotencyKeyRecord save(
            String key,
            String requestHash,
            Long purchaseOrderId,
            int responseStatus,
            String responsePayload) {
        return idempotencyKeyRepository.saveAndFlush(
                new IdempotencyKeyRecord(
                        key, requestHash, purchaseOrderId, responseStatus, responsePayload));
    }

    public String computeHash(CreateOrderRequest request) {
        String canonical =
                String.join(
                        "|",
                        "ORDER",
                        request.requester().trim().toLowerCase(),
                        request.department().trim().toUpperCase(),
                        request.itemName().trim().toLowerCase(),
                        String.valueOf(request.quantity()),
                        Objects.toString(request.supplierId(), "AUTO"),
                        Objects.toString(request.maxDeliveryDays(), "NONE"));
        return sha256(canonical);
    }

    public String computeAgentHash(String requester, String message) {
        return computeAgentHash(requester, PolicyService.ALLOWED_DEPARTMENT, message, null);
    }

    public String computeAgentHash(String requester, String department, String message) {
        return computeAgentHash(requester, department, message, null);
    }

    public String computeAgentHash(
            String requester, String department, String message, UUID conversationId) {
        return computeAgentHash(requester, department, message, conversationId, false);
    }

    public String computeAgentHash(
            String requester,
            String department,
            String message,
            UUID conversationId,
            boolean requireConfirmationPreview) {
        String normalizedDept =
                department != null && !department.isBlank()
                        ? department.trim().toUpperCase()
                        : PolicyService.ALLOWED_DEPARTMENT;
        String canonical;
        if (conversationId == null) {
            canonical =
                    String.join(
                            "|",
                            "AGENT",
                            requester.trim().toLowerCase(),
                            normalizedDept,
                            message.trim());
        } else {
            canonical =
                    String.join(
                            "|",
                            "AGENT_CONV",
                            requester.trim().toLowerCase(),
                            normalizedDept,
                            conversationId.toString(),
                            message.trim());
        }
        if (requireConfirmationPreview) {
            canonical = canonical + "|PREVIEW";
        }
        return sha256(canonical);
    }

    public String computeAgentConfirmHash(
            String requester, String department, AgentOrderConfirmRequest request) {
        String normalizedDept =
                department != null && !department.isBlank()
                        ? department.trim().toUpperCase()
                        : PolicyService.ALLOWED_DEPARTMENT;
        String canonical =
                String.join(
                        "|",
                        "AGENT_CONFIRM",
                        requester.trim().toLowerCase(),
                        normalizedDept,
                        Objects.toString(request.conversationId(), "NEW"),
                        request.itemName().trim().toLowerCase(),
                        String.valueOf(request.quantity()),
                        Objects.toString(request.supplierId(), "AUTO"),
                        Objects.toString(request.maxDeliveryDays(), "NONE"),
                        request.expectedUnitPrice().stripTrailingZeros().toPlainString(),
                        request.expectedTotalAmount().stripTrailingZeros().toPlainString());
        return sha256(canonical);
    }

    private String sha256(String canonical) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 nao disponivel", e);
        }
    }
}
