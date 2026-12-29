package com.portfolio.procurement.service;

import com.portfolio.procurement.dto.AgentOrderConfirmRequest;
import com.portfolio.procurement.dto.CreateOrderRequest;
import com.portfolio.procurement.model.IdempotencyKeyRecord;
import com.portfolio.procurement.repository.IdempotencyKeyRepository;
import com.portfolio.procurement.rules.BusinessRule;
import com.portfolio.procurement.rules.RuleCode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@BusinessRule(
        id = "RN-15",
        title = "Idempotencia SHA-256 insert-only",
        phase = "GOVERNANCE",
        summary =
                "Valida Idempotency-Key em tempo constante (MessageDigest.isEqual); replay 200 OK, payload divergente 409 Conflict.",
        codes = {RuleCode.IDEMPOTENT_REPLAY})
public class IdempotencyService {

    private final IdempotencyKeyRepository idempotencyKeyRepository;
    private final Clock clock;

    public IdempotencyService(IdempotencyKeyRepository idempotencyKeyRepository) {
        this(idempotencyKeyRepository, Clock.systemUTC());
    }

    @Autowired
    public IdempotencyService(IdempotencyKeyRepository idempotencyKeyRepository, Clock clock) {
        this.idempotencyKeyRepository = idempotencyKeyRepository;
        this.clock = clock != null ? clock : Clock.systemUTC();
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
                        key,
                        requestHash,
                        purchaseOrderId,
                        responseStatus,
                        responsePayload,
                        OffsetDateTime.now(clock)));
    }

    @Transactional
    public boolean saveResponsePayloadIfAbsent(
            String key, String requestHash, String responsePayload) {
        return idempotencyKeyRepository.fillResponsePayloadIfNull(key, requestHash, responsePayload)
                == 1;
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
                        ? department.trim().toUpperCase(Locale.ROOT)
                        : PolicyService.ALLOWED_DEPARTMENT;
        String normalizedRequester = requester.trim().toLowerCase(Locale.ROOT);
        String trimmedMessage = message.trim();
        String canonical;
        if (conversationId == null && !requireConfirmationPreview) {
            canonical =
                    String.join("|", "AGENT", normalizedRequester, normalizedDept, trimmedMessage);
        } else {
            canonical =
                    String.join(
                            "|",
                            "AGENT_V2",
                            requireConfirmationPreview ? "P=1" : "P=0",
                            Objects.toString(conversationId, "NEW"),
                            normalizedRequester,
                            normalizedDept,
                            String.valueOf(trimmedMessage.length()),
                            trimmedMessage);
        }
        return sha256(canonical);
    }

    public String computeAgentConfirmHash(
            String requester, String department, AgentOrderConfirmRequest request) {
        String normalizedDept =
                department != null && !department.isBlank()
                        ? department.trim().toUpperCase(Locale.ROOT)
                        : PolicyService.ALLOWED_DEPARTMENT;
        String normalizedBeneficiary =
                request.beneficiaryTeam() != null
                        ? request.beneficiaryTeam().trim().toLowerCase(Locale.ROOT)
                        : "";
        String normalizedJustification =
                request.justification() != null ? request.justification().trim() : "";
        String canonical =
                String.join(
                        "|",
                        "AGENT_CONFIRM",
                        requester.trim().toLowerCase(Locale.ROOT),
                        normalizedDept,
                        Objects.toString(request.conversationId(), "NEW"),
                        request.itemName().trim().toLowerCase(Locale.ROOT),
                        String.valueOf(request.quantity()),
                        Objects.toString(request.supplierId(), "AUTO"),
                        Objects.toString(request.maxDeliveryDays(), "NONE"),
                        request.expectedUnitPrice().stripTrailingZeros().toPlainString(),
                        request.expectedTotalAmount().stripTrailingZeros().toPlainString(),
                        String.valueOf(normalizedBeneficiary.length()),
                        normalizedBeneficiary,
                        String.valueOf(normalizedJustification.length()),
                        normalizedJustification,
                        Objects.toString(request.expectedExpenseType(), "NONE"),
                        Objects.toString(request.expectedApproverRole(), "NONE"),
                        Objects.toString(request.expectedPredictedStatus(), "NONE"),
                        Objects.toString(request.expectedDeliveryDays(), "NONE"));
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
