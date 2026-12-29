package com.portfolio.procurement.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.procurement.model.CatalogItem;
import com.portfolio.procurement.model.Quote;
import com.portfolio.procurement.repository.CatalogItemRepository;
import com.portfolio.procurement.repository.PurchaseOrderRepository;
import com.portfolio.procurement.repository.QuoteRepository;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class AgentConfirmationPreviewIntegrationTest extends AbstractPostgresIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private CatalogItemRepository catalogItemRepository;
    @Autowired private QuoteRepository quoteRepository;
    @Autowired private PurchaseOrderRepository orderRepository;

    @Test
    void confirmCreatesOrderDeterministicallyAndIsIdempotent() throws Exception {
        String requester = "confirm-user-" + UUID.randomUUID().toString().substring(0, 8);
        String bearer = "Bearer " + TestJwtHelper.token(requester, "TI", List.of("EMPLOYEE"));

        CatalogItem monitor =
                catalogItemRepository
                        .findByNormalizedItemName("monitor 27 polegadas")
                        .orElseThrow();
        Quote cheapestQuote =
                quoteRepository
                        .findByCatalogItemIdAndSupplierStatus(
                                monitor.getId(),
                                com.portfolio.procurement.model.SupplierStatus.ACTIVE)
                        .stream()
                        .min(java.util.Comparator.comparing(Quote::getUnitPrice))
                        .orElseThrow();

        String idempKey = "confirm-ok-" + UUID.randomUUID();
        String body =
                objectMapper.writeValueAsString(
                        java.util.Map.of(
                                "itemName",
                                "monitor 27 polegadas",
                                "quantity",
                                1,
                                "supplierId",
                                cheapestQuote.getSupplier().getId(),
                                "expectedUnitPrice",
                                cheapestQuote.getUnitPrice(),
                                "expectedTotalAmount",
                                cheapestQuote.getUnitPrice(),
                                "beneficiaryTeam",
                                "engenharia",
                                "justification",
                                "Monitor para dev"));

        String firstResp =
                mockMvc.perform(
                                post("/api/agent/orders/confirm")
                                        .header("Authorization", bearer)
                                        .header("Idempotency-Key", idempKey)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(body))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.responseMode").value("TRANSACTION"))
                        .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                        .andExpect(jsonPath("$.requiredApproverRole").value("IT_MANAGER"))
                        .andExpect(jsonPath("$.beneficiaryTeam").value("engenharia"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        JsonNode firstJson = objectMapper.readTree(firstResp);
        long poId = firstJson.get("purchaseOrderId").asLong();
        assertNotNull(firstJson.get("conversationId").asText());

        // Idempotent replay returns exact same PO with zero tokens and zero duplicate rows
        String replayResp =
                mockMvc.perform(
                                post("/api/agent/orders/confirm")
                                        .header("Authorization", bearer)
                                        .header("Idempotency-Key", idempKey)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(body))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.purchaseOrderId").value(poId))
                        .andExpect(jsonPath("$.promptTokens").value(0))
                        .andExpect(jsonPath("$.completionTokens").value(0))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        assertEquals(poId, objectMapper.readTree(replayResp).get("purchaseOrderId").asLong());
        assertEquals(1, orderRepository.findByIdempotencyKey(idempKey).stream().count());
    }

    @Test
    void confirmRejectsWith409WhenPriceDivergesFromPreview() throws Exception {
        String requester = "price-drift-" + UUID.randomUUID().toString().substring(0, 8);
        String bearer = "Bearer " + TestJwtHelper.token(requester, "TI", List.of("EMPLOYEE"));

        CatalogItem monitor =
                catalogItemRepository
                        .findByNormalizedItemName("monitor 27 polegadas")
                        .orElseThrow();
        Quote cheapestQuote =
                quoteRepository
                        .findByCatalogItemIdAndSupplierStatus(
                                monitor.getId(),
                                com.portfolio.procurement.model.SupplierStatus.ACTIVE)
                        .stream()
                        .min(java.util.Comparator.comparing(Quote::getUnitPrice))
                        .orElseThrow();

        BigDecimal stalePrice = cheapestQuote.getUnitPrice().subtract(new BigDecimal("100.00"));
        String idempKey = "confirm-drift-" + UUID.randomUUID();
        String body =
                objectMapper.writeValueAsString(
                        java.util.Map.of(
                                "itemName",
                                "monitor 27 polegadas",
                                "quantity",
                                1,
                                "supplierId",
                                cheapestQuote.getSupplier().getId(),
                                "expectedUnitPrice",
                                stalePrice,
                                "expectedTotalAmount",
                                stalePrice));

        mockMvc.perform(
                        post("/api/agent/orders/confirm")
                                .header("Authorization", bearer)
                                .header("Idempotency-Key", idempKey)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.ruleTriggered").value("PREVIEW_PRICE_CHANGED"));

        assertEquals(0, orderRepository.findByIdempotencyKey(idempKey).stream().count());
    }

    @Test
    void confirmRejectsWith422WhenItemIsUncatalogedOrStockAvailable() throws Exception {
        String requester = "stock-check-" + UUID.randomUUID().toString().substring(0, 8);
        String bearer = "Bearer " + TestJwtHelper.token(requester, "TI", List.of("EMPLOYEE"));

        String idempKey = "confirm-stock-" + UUID.randomUUID();
        String body =
                objectMapper.writeValueAsString(
                        java.util.Map.of(
                                "itemName",
                                "cabo hdmi",
                                "quantity",
                                1,
                                "expectedUnitPrice",
                                new BigDecimal("50.00"),
                                "expectedTotalAmount",
                                new BigDecimal("50.00")));

        mockMvc.perform(
                        post("/api/agent/orders/confirm")
                                .header("Authorization", bearer)
                                .header("Idempotency-Key", idempKey)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(
                        jsonPath("$.ruleTriggered").value("INTERNAL_STOCK_OR_LICENSE_AVAILABLE"));

        assertEquals(0, orderRepository.findByIdempotencyKey(idempKey).stream().count());
    }

    @Test
    void confirmRejectsWith404BeforePersistingOrderWhenConversationNotOwnedOrMissing()
            throws Exception {
        String requester = "conv-check-" + UUID.randomUUID().toString().substring(0, 8);
        String bearer = "Bearer " + TestJwtHelper.token(requester, "TI", List.of("EMPLOYEE"));
        String idempKey = "confirm-badconv-" + UUID.randomUUID();
        String body =
                objectMapper.writeValueAsString(
                        java.util.Map.of(
                                "conversationId",
                                UUID.randomUUID().toString(),
                                "itemName",
                                "monitor 27 polegadas",
                                "quantity",
                                1,
                                "expectedUnitPrice",
                                new BigDecimal("1800.00"),
                                "expectedTotalAmount",
                                new BigDecimal("1800.00")));

        mockMvc.perform(
                        post("/api/agent/orders/confirm")
                                .header("Authorization", bearer)
                                .header("Idempotency-Key", idempKey)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                .andExpect(status().isNotFound());

        assertEquals(0, orderRepository.findByIdempotencyKey(idempKey).stream().count());
    }

    @Test
    void confirmRejectsNegativeExpectedPriceWith400() throws Exception {
        String requester = "neg-price-" + UUID.randomUUID().toString().substring(0, 8);
        String bearer = "Bearer " + TestJwtHelper.token(requester, "TI", List.of("EMPLOYEE"));
        String body =
                objectMapper.writeValueAsString(
                        java.util.Map.of(
                                "itemName",
                                "monitor 27 polegadas",
                                "quantity",
                                1,
                                "expectedUnitPrice",
                                new BigDecimal("-10.00"),
                                "expectedTotalAmount",
                                new BigDecimal("-10.00")));

        mockMvc.perform(
                        post("/api/agent/orders/confirm")
                                .header("Authorization", bearer)
                                .header("Idempotency-Key", "neg-" + UUID.randomUUID())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                .andExpect(status().isBadRequest());
    }

    @Test
    void confirmRequiresAuthentication() throws Exception {
        mockMvc.perform(
                        post("/api/agent/orders/confirm")
                                .header("Idempotency-Key", "unauth-" + UUID.randomUUID())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"itemName\":\"monitor 27 polegadas\",\"quantity\":1,\"expectedUnitPrice\":1800,\"expectedTotalAmount\":1800}"))
                .andExpect(status().isUnauthorized());
    }
}
