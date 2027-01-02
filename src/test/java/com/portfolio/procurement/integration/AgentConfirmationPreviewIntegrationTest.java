package com.portfolio.procurement.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.procurement.model.AgentConversation;
import com.portfolio.procurement.model.AgentConversationStatus;
import com.portfolio.procurement.model.AgentMessage;
import com.portfolio.procurement.model.AgentMessageRole;
import com.portfolio.procurement.model.AgentResponseMode;
import com.portfolio.procurement.model.CatalogItem;
import com.portfolio.procurement.model.Quote;
import com.portfolio.procurement.repository.AgentConversationRepository;
import com.portfolio.procurement.repository.AgentMessageRepository;
import com.portfolio.procurement.repository.CatalogItemRepository;
import com.portfolio.procurement.repository.PurchaseOrderRepository;
import com.portfolio.procurement.repository.QuoteRepository;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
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
    @Autowired private AgentConversationRepository conversationRepository;
    @Autowired private AgentMessageRepository messageRepository;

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
                        .andExpect(jsonPath("$.requiredApproverRole").value("IT_COORDINATOR"))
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

    @Test
    void confirmAcceptsLatestMatchingPreviewAndRejectsSupersededPreviewWith409() throws Exception {
        String requester = "stale-prev-" + UUID.randomUUID().toString().substring(0, 8);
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

        UUID convId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        conversationRepository.saveAndFlush(
                new AgentConversation(
                        convId,
                        requester,
                        "TI",
                        AgentConversationStatus.ACTIVE,
                        now.plusDays(10),
                        now));
        String previewJson =
                objectMapper.writeValueAsString(
                        Map.of(
                                "status",
                                "NEEDS_CLARIFICATION",
                                "ruleTriggered",
                                "CONFIRMATION_REQUIRED",
                                "beneficiaryTeam",
                                "engenharia",
                                "confirmationPreview",
                                Map.of(
                                        "itemName",
                                        "monitor 27 polegadas",
                                        "quantity",
                                        1,
                                        "supplierId",
                                        cheapestQuote.getSupplier().getId(),
                                        "unitPrice",
                                        cheapestQuote.getUnitPrice(),
                                        "totalAmount",
                                        cheapestQuote.getUnitPrice(),
                                        "beneficiaryTeam",
                                        "engenharia",
                                        "multiTurn",
                                        true)));
        messageRepository.saveAndFlush(
                new AgentMessage(
                        convId,
                        "prev-ok-" + UUID.randomUUID(),
                        AgentMessageRole.ASSISTANT,
                        "Revise os dados",
                        AgentResponseMode.CLARIFICATION,
                        null,
                        previewJson,
                        0,
                        0,
                        BigDecimal.ZERO,
                        now));

        String body =
                objectMapper.writeValueAsString(
                        Map.of(
                                "conversationId",
                                convId.toString(),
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

        // Older preview superseded by newer QUERY message -> 409 STALE_CONFIRMATION_PREVIEW
        UUID staleConvId = UUID.randomUUID();
        conversationRepository.saveAndFlush(
                new AgentConversation(
                        staleConvId,
                        requester,
                        "TI",
                        AgentConversationStatus.ACTIVE,
                        now.plusDays(10),
                        now));
        messageRepository.saveAndFlush(
                new AgentMessage(
                        staleConvId,
                        "prev-stale-" + UUID.randomUUID(),
                        AgentMessageRole.ASSISTANT,
                        "Revise os dados",
                        AgentResponseMode.CLARIFICATION,
                        null,
                        previewJson,
                        0,
                        0,
                        BigDecimal.ZERO,
                        now));
        messageRepository.saveAndFlush(
                new AgentMessage(
                        staleConvId,
                        "query-after-" + UUID.randomUUID(),
                        AgentMessageRole.ASSISTANT,
                        "Seu saldo e R$ 10.000,00.",
                        AgentResponseMode.QUERY,
                        null,
                        "{\"ruleTriggered\":\"READ_ONLY_QUERY\"}",
                        0,
                        0,
                        BigDecimal.ZERO,
                        now.plusSeconds(1)));

        String staleBody =
                objectMapper.writeValueAsString(
                        Map.of(
                                "conversationId",
                                staleConvId.toString(),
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
        String staleKey = "confirm-stale-" + UUID.randomUUID();
        mockMvc.perform(
                        post("/api/agent/orders/confirm")
                                .header("Authorization", bearer)
                                .header("Idempotency-Key", staleKey)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(staleBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.ruleTriggered").value("STALE_CONFIRMATION_PREVIEW"));
        assertEquals(0, orderRepository.findByIdempotencyKey(staleKey).stream().count());

        // Latest matching preview succeeds -> 200 OK
        String okKey = "confirm-latest-" + UUID.randomUUID();
        mockMvc.perform(
                        post("/api/agent/orders/confirm")
                                .header("Authorization", bearer)
                                .header("Idempotency-Key", okKey)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));

        // Re-confirming with a fresh key after PO was committed fails with 409
        // STALE_CONFIRMATION_PREVIEW
        String secondKey = "confirm-after-po-" + UUID.randomUUID();
        mockMvc.perform(
                        post("/api/agent/orders/confirm")
                                .header("Authorization", bearer)
                                .header("Idempotency-Key", secondKey)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.ruleTriggered").value("STALE_CONFIRMATION_PREVIEW"));
        assertEquals(0, orderRepository.findByIdempotencyKey(secondKey).stream().count());

        // Full-conversation beneficiaryTeam lookup survives beyond sliding window (>10 filler msgs)
        for (int i = 0; i < 12; i++) {
            messageRepository.saveAndFlush(
                    new AgentMessage(
                            staleConvId,
                            "filler-" + i + "-" + UUID.randomUUID(),
                            AgentMessageRole.ASSISTANT,
                            "Consulta " + i,
                            AgentResponseMode.QUERY,
                            null,
                            "{\"ruleTriggered\":\"READ_ONLY_QUERY\"}",
                            0,
                            0,
                            BigDecimal.ZERO,
                            now.plusSeconds(10 + i)));
        }
        assertEquals(
                "engenharia",
                messageRepository
                        .findLatestBeneficiaryTeamByConversationId(staleConvId)
                        .orElse(null));
    }

    @Test
    void confirmValidationErrorDoesNotLeakJavaMethodSignature() throws Exception {
        String requester = "val-err-" + UUID.randomUUID().toString().substring(0, 8);
        String bearer = "Bearer " + TestJwtHelper.token(requester, "TI", List.of("EMPLOYEE"));
        mockMvc.perform(
                        post("/api/agent/orders/confirm")
                                .header("Authorization", bearer)
                                .header("Idempotency-Key", "val-" + UUID.randomUUID())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"itemName\":\"monitor 27 polegadas\",\"quantity\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(
                        result -> {
                            String json = result.getResponse().getContentAsString();
                            org.assertj.core.api.Assertions.assertThat(json)
                                    .contains("expectedUnitPrice")
                                    .contains("expectedTotalAmount")
                                    .doesNotContain("com.portfolio.procurement")
                                    .doesNotContain("AgentController")
                                    .doesNotContain("confirmOrder(");
                        });
    }

    @Test
    void confirmOrderRedactsSuboptimalQuote422ForOperationalCaller() throws Exception {
        CatalogItem monitor =
                catalogItemRepository
                        .findByNormalizedItemName("monitor 27 polegadas")
                        .orElseThrow();
        List<Quote> activeQuotes =
                quoteRepository.findByCatalogItemIdAndSupplierStatus(
                        monitor.getId(), com.portfolio.procurement.model.SupplierStatus.ACTIVE);
        Quote cheapest =
                activeQuotes.stream()
                        .min(java.util.Comparator.comparing(Quote::getUnitPrice))
                        .orElseThrow();
        Quote pricier =
                activeQuotes.stream()
                        .filter(q -> q.getUnitPrice().compareTo(cheapest.getUnitPrice()) > 0)
                        .findFirst()
                        .orElseThrow();

        String requester = "subopt-" + UUID.randomUUID().toString().substring(0, 8);
        String bearer = "Bearer " + TestJwtHelper.token(requester, "TI", List.of("EMPLOYEE"));
        String body =
                objectMapper.writeValueAsString(
                        java.util.Map.of(
                                "itemName",
                                "monitor 27 polegadas",
                                "quantity",
                                1,
                                "supplierId",
                                pricier.getSupplier().getId(),
                                "expectedUnitPrice",
                                pricier.getUnitPrice(),
                                "expectedTotalAmount",
                                pricier.getUnitPrice(),
                                "justification",
                                "Monitor especifico"));

        mockMvc.perform(
                        post("/api/agent/orders/confirm")
                                .header("Authorization", bearer)
                                .header("Idempotency-Key", "subopt-" + UUID.randomUUID())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(
                        result -> {
                            String json = result.getResponse().getContentAsString();
                            org.assertj.core.api.Assertions.assertThat(json)
                                    .contains("SUBOPTIMAL_QUOTE_SELECTED")
                                    .contains("Existe cotacao elegivel mais vantajosa no catalogo.")
                                    .doesNotContain(cheapest.getSupplier().getName());
                        });
    }
}
