package com.portfolio.procurement.service;

import com.portfolio.procurement.dto.CreateOrderRequest;
import com.portfolio.procurement.model.IdempotencyKeyRecord;
import com.portfolio.procurement.repository.IdempotencyKeyRepository;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;

@Service
public class IdempotencyService {

    private final IdempotencyKeyRepository idempotencyKeyRepository;

    public IdempotencyService(IdempotencyKeyRepository idempotencyKeyRepository) {
        this.idempotencyKeyRepository = idempotencyKeyRepository;
    }

    public Optional<IdempotencyKeyRecord> findAndValidate(String key, String requestHash) {
        Optional<IdempotencyKeyRecord> existing = idempotencyKeyRepository.findById(key);
        if (existing.isPresent() && !existing.get().getRequestHash().equals(requestHash)) {
            throw new ConflictException("Idempotency-Key ja utilizada com payload diferente");
        }
        return existing;
    }

    public IdempotencyKeyRecord save(String key, String requestHash, Long purchaseOrderId, int responseStatus) {
        return idempotencyKeyRepository.save(
                new IdempotencyKeyRecord(key, requestHash, purchaseOrderId, responseStatus));
    }

    public String computeHash(CreateOrderRequest request) {
        String canonical = String.join("|",
                request.requester().trim(),
                request.department().trim().toUpperCase(),
                request.itemName().trim().toLowerCase(),
                String.valueOf(request.quantity()),
                String.valueOf(request.supplierId()),
                request.totalAmount().stripTrailingZeros().toPlainString());
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 nao disponivel", e);
        }
    }
}
