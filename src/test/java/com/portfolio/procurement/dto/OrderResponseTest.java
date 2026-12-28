package com.portfolio.procurement.dto;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.PurchaseOrder;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class OrderResponseTest {

    private final ObjectMapper objectMapper =
            new ObjectMapper()
                    .registerModule(new JavaTimeModule())
                    .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    @Test
    void shouldSerializeHoldExpiresAtWhenPresent() throws Exception {
        OffsetDateTime now = OffsetDateTime.of(2026, 12, 28, 12, 0, 0, 0, ZoneOffset.UTC);
        OffsetDateTime expiresAt = now.plusHours(48);

        PurchaseOrder order =
                new PurchaseOrder(
                        "idem-1",
                        "joao",
                        "TI",
                        1L,
                        "Notebook",
                        1,
                        5,
                        10L,
                        new BigDecimal("4500.00"),
                        new BigDecimal("4500.00"),
                        ExpenseType.CAPEX,
                        OrderStatus.PENDING_APPROVAL,
                        "MANAGER_APPROVAL_UP_TO_5000",
                        null,
                        now);
        order.setHoldExpiresAt(expiresAt);

        OrderResponse response = OrderResponse.from(order);
        String json = objectMapper.writeValueAsString(response);
        JsonNode root = objectMapper.readTree(json);

        assertThat(response.holdExpiresAt()).isEqualTo(expiresAt);
        assertThat(root.has("holdExpiresAt")).isTrue();
        assertThat(root.get("holdExpiresAt").isTextual()).isTrue();
        assertThat(OffsetDateTime.parse(root.get("holdExpiresAt").asText())).isEqualTo(expiresAt);
    }

    @Test
    void shouldSerializeHoldExpiresAtAsNullWhenAbsent() throws Exception {
        OffsetDateTime now = OffsetDateTime.of(2026, 12, 28, 12, 0, 0, 0, ZoneOffset.UTC);

        PurchaseOrder order =
                new PurchaseOrder(
                        "idem-2",
                        "maria",
                        "TI",
                        1L,
                        "Mouse",
                        1,
                        5,
                        10L,
                        new BigDecimal("150.00"),
                        new BigDecimal("150.00"),
                        ExpenseType.OPEX,
                        OrderStatus.APPROVED,
                        "AUTO_APPROVAL_UP_TO_500",
                        null,
                        now);

        OrderResponse response = OrderResponse.from(order);
        String json = objectMapper.writeValueAsString(response);
        JsonNode root = objectMapper.readTree(json);

        assertThat(response.holdExpiresAt()).isNull();
        assertThat(root.has("holdExpiresAt")).isTrue();
        assertThat(root.get("holdExpiresAt").isNull()).isTrue();
    }
}
