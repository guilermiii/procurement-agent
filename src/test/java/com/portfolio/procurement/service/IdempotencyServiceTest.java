package com.portfolio.procurement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.portfolio.procurement.dto.AgentOrderConfirmRequest;
import com.portfolio.procurement.dto.CreateOrderRequest;
import com.portfolio.procurement.model.ApproverRole;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.IdempotencyKeyRecord;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.repository.IdempotencyKeyRepository;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class IdempotencyServiceTest {

    @Mock private IdempotencyKeyRepository idempotencyKeyRepository;

    @InjectMocks private IdempotencyService idempotencyService;

    @Test
    void shouldProduceSameHashRegardlessOfFormattingOrCase() {
        CreateOrderRequest req1 =
                new CreateOrderRequest(
                        "gui", "ti", "Mouse Sem Fio", 2, 1L, 5, "a", 0, 0, BigDecimal.ZERO);
        CreateOrderRequest req2 =
                new CreateOrderRequest(
                        " GUI ", "TI", " mouse sem fio ", 2, 1L, 5, "b", 10, 5, BigDecimal.ONE);

        assertThat(idempotencyService.computeHash(req1))
                .isEqualTo(idempotencyService.computeHash(req2))
                .hasSize(64);
    }

    @Test
    void shouldProduceDifferentHashWhenMaxDeliveryDaysDiffers() {
        CreateOrderRequest req1 =
                new CreateOrderRequest(
                        "gui", "TI", "mouse sem fio", 1, null, 3, "a", 0, 0, BigDecimal.ZERO);
        CreateOrderRequest req2 =
                new CreateOrderRequest(
                        "gui", "TI", "mouse sem fio", 1, null, 5, "a", 0, 0, BigDecimal.ZERO);

        assertThat(idempotencyService.computeHash(req1))
                .isNotEqualTo(idempotencyService.computeHash(req2));
    }

    @Test
    void shouldReturnExistingRecordWhenHashMatches() {
        IdempotencyKeyRecord record = new IdempotencyKeyRecord("key-1", "abc123", 10L, 201);
        when(idempotencyKeyRepository.findById("key-1")).thenReturn(Optional.of(record));

        assertThat(idempotencyService.findAndValidate("key-1", "abc123")).contains(record);
    }

    @Test
    void shouldThrowConflictWhenHashDiffers() {
        IdempotencyKeyRecord record = new IdempotencyKeyRecord("key-1", "abc123", 10L, 201);
        when(idempotencyKeyRepository.findById("key-1")).thenReturn(Optional.of(record));

        assertThatThrownBy(() -> idempotencyService.findAndValidate("key-1", "different"))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("payload diferente");
    }

    @Test
    void shouldThrowConflictWhenStoredOrIncomingHashIsNull() {
        IdempotencyKeyRecord record = new IdempotencyKeyRecord("key-1", "abc123", 10L, 201);
        when(idempotencyKeyRepository.findById("key-1")).thenReturn(Optional.of(record));

        assertThatThrownBy(() -> idempotencyService.findAndValidate("key-1", null))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("payload diferente");

        IdempotencyKeyRecord nullStored = new IdempotencyKeyRecord("key-2", null, 11L, 201);
        when(idempotencyKeyRepository.findById("key-2")).thenReturn(Optional.of(nullStored));

        assertThatThrownBy(() -> idempotencyService.findAndValidate("key-2", "abc123"))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("payload diferente");
    }

    @Test
    void shouldProduceDifferentAgentHashWhenDepartmentDiffers() {
        String tiHash = idempotencyService.computeAgentHash("gui", "TI", "1 monitor");
        String rhHash = idempotencyService.computeAgentHash("gui", "RH", "1 monitor");

        assertThat(tiHash)
                .isEqualTo(idempotencyService.computeAgentHash("gui", "1 monitor"))
                .isNotEqualTo(rhHash);
    }

    @Test
    void shouldPreserveLegacyHashWhenConversationIdIsNullAndDifferWhenPresent() {
        UUID conv1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID conv2 = UUID.fromString("00000000-0000-0000-0000-000000000002");

        String legacyHash = idempotencyService.computeAgentHash("gui", "TI", "1 monitor");
        String nullConvHash = idempotencyService.computeAgentHash("gui", "TI", "1 monitor", null);
        String conv1Hash = idempotencyService.computeAgentHash("gui", "TI", "1 monitor", conv1);
        String conv2Hash = idempotencyService.computeAgentHash("gui", "TI", "1 monitor", conv2);

        assertThat(nullConvHash).isEqualTo(legacyHash).hasSize(64);
        assertThat(conv1Hash).hasSize(64).isNotEqualTo(legacyHash).isNotEqualTo(conv2Hash);
    }

    @Test
    void shouldNotCollideAgentHashWhenMessageEndsWithPreviewSuffix() {
        String nonPreviewWithSuffix =
                idempotencyService.computeAgentHash("gui", "TI", "foo|PREVIEW", null, false);
        String previewWithoutSuffix =
                idempotencyService.computeAgentHash("gui", "TI", "foo", null, true);

        assertThat(nonPreviewWithSuffix).isNotEqualTo(previewWithoutSuffix);
        assertThat(nonPreviewWithSuffix)
                .isEqualTo(idempotencyService.computeAgentHash("gui", "TI", "foo|PREVIEW"));

        UUID convId = UUID.fromString("00000000-0000-0000-0000-000000000009");
        String convNonPreview =
                idempotencyService.computeAgentHash("gui", "TI", "foo|PREVIEW", convId, false);
        String convPreview = idempotencyService.computeAgentHash("gui", "TI", "foo", convId, true);
        assertThat(convNonPreview).isNotEqualTo(convPreview);
    }

    @Test
    void shouldIncludeBeneficiaryTeamJustificationAndPreviewFieldsInConfirmHash() {
        AgentOrderConfirmRequest base =
                new AgentOrderConfirmRequest(
                        null,
                        "monitor 27 polegadas",
                        1,
                        10L,
                        5,
                        new BigDecimal("1800.00"),
                        new BigDecimal("1800.00"),
                        "engenharia",
                        "dev setup");
        AgentOrderConfirmRequest diffTeam =
                new AgentOrderConfirmRequest(
                        null,
                        "monitor 27 polegadas",
                        1,
                        10L,
                        5,
                        new BigDecimal("1800.00"),
                        new BigDecimal("1800.00"),
                        "plataforma",
                        "dev setup");
        AgentOrderConfirmRequest diffJust =
                new AgentOrderConfirmRequest(
                        null,
                        "monitor 27 polegadas",
                        1,
                        10L,
                        5,
                        new BigDecimal("1800.00"),
                        new BigDecimal("1800.00"),
                        "engenharia",
                        "outra justificativa");
        AgentOrderConfirmRequest diffBinding =
                new AgentOrderConfirmRequest(
                        null,
                        "monitor 27 polegadas",
                        1,
                        10L,
                        5,
                        new BigDecimal("1800.00"),
                        new BigDecimal("1800.00"),
                        "engenharia",
                        "dev setup",
                        ExpenseType.CAPEX,
                        ApproverRole.IT_MANAGER,
                        OrderStatus.PENDING_APPROVAL,
                        3);

        String baseHash = idempotencyService.computeAgentConfirmHash("gui", "TI", base);
        assertThat(baseHash)
                .isNotEqualTo(idempotencyService.computeAgentConfirmHash("gui", "TI", diffTeam))
                .isNotEqualTo(idempotencyService.computeAgentConfirmHash("gui", "TI", diffJust))
                .isNotEqualTo(idempotencyService.computeAgentConfirmHash("gui", "TI", diffBinding));
    }

    @Test
    void shouldReturnWhetherResponsePayloadWasFilledConditionally() {
        when(idempotencyKeyRepository.fillResponsePayloadIfNull("k1", "h1", "{\"ok\":true}"))
                .thenReturn(1);
        when(idempotencyKeyRepository.fillResponsePayloadIfNull("k2", "h2", "{\"ok\":true}"))
                .thenReturn(0);

        assertThat(idempotencyService.saveResponsePayloadIfAbsent("k1", "h1", "{\"ok\":true}"))
                .isTrue();
        assertThat(idempotencyService.saveResponsePayloadIfAbsent("k2", "h2", "{\"ok\":true}"))
                .isFalse();
    }
}
