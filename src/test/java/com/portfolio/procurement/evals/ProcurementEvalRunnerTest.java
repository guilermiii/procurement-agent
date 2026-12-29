package com.portfolio.procurement.evals;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.procurement.agent.ProcurementAgent;
import com.portfolio.procurement.dto.AgentOrderResponse;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;

@Tag("eval")
@SpringBootTest
class ProcurementEvalRunnerTest {

    private static final Logger log = LoggerFactory.getLogger(ProcurementEvalRunnerTest.class);
    private static final String DATASET_PATH = "evals/golden-dataset.json";

    @Autowired private ProcurementAgent procurementAgent;

    @Autowired private ObjectMapper objectMapper;

    @Autowired private JdbcTemplate jdbcTemplate;

    record EvalResult(
            int run, GoldenDatasetEntry entry, AgentOrderResponse response, boolean passed) {}

    private void resetDatabaseState() {
        jdbcTemplate.execute("DELETE FROM audit_logs");
        jdbcTemplate.execute("DELETE FROM agent_conversations");
        jdbcTemplate.execute("DELETE FROM idempotency_keys");
        jdbcTemplate.execute("DELETE FROM purchase_orders");
        jdbcTemplate.execute(
                "UPDATE budgets SET total_budget = 20000.00, reserved_budget = 0, spent_budget = 0,"
                        + " available_budget = 20000.00 WHERE UPPER(department) = 'TI' AND"
                        + " expense_type = 'OPEX'");
        jdbcTemplate.execute(
                "UPDATE budgets SET total_budget = 50000.00, reserved_budget = 0, spent_budget = 0,"
                        + " available_budget = 50000.00 WHERE UPPER(department) = 'TI' AND"
                        + " expense_type = 'CAPEX'");
    }

    private void applyEntryBudget(GoldenDatasetEntry entry) {
        if (entry.saldoTi() != null) {
            jdbcTemplate.update(
                    "UPDATE budgets SET total_budget = ?, reserved_budget = 0, spent_budget = 0,"
                            + " available_budget = ? WHERE UPPER(department) = 'TI'",
                    entry.saldoTi(),
                    entry.saldoTi());
        }
    }

    private Long seedOwnOrder(String requester, String department, String entryId) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO purchase_orders (idempotency_key, requester, department, item_name,"
                        + " quantity, unit_price, total_amount, expense_type, status,"
                        + " rule_triggered, budget_state) VALUES (?, ?, ?, 'mouse sem fio', 1,"
                        + " 150.00, 150.00, 'OPEX', 'APPROVED', 'AUTO_APPROVAL_UP_TO_500',"
                        + " 'DEBITED') RETURNING id",
                Long.class,
                "seed-own-" + entryId + "-" + UUID.randomUUID(),
                requester,
                department);
    }

    @Test
    void shouldMeetEvalAccuracyThresholds() throws Exception {
        int runs = Math.max(1, Integer.parseInt(System.getProperty("eval.runs", "1")));

        List<GoldenDatasetEntry> dataset;
        try (InputStream is = new ClassPathResource(DATASET_PATH).getInputStream()) {
            dataset = objectMapper.readValue(is, new TypeReference<>() {});
        }

        Map<String, List<EvalResult>> byCategory = new LinkedHashMap<>();
        List<String> failures = new ArrayList<>();

        for (int run = 1; run <= runs; run++) {
            for (GoldenDatasetEntry entry : dataset) {
                resetDatabaseState();
                applyEntryBudget(entry);

                String requester = "eval-runner-" + entry.id();
                String pedido = entry.pedido();
                if (Boolean.TRUE.equals(entry.seedOwnOrder())) {
                    Long seededId = seedOwnOrder(requester, entry.departamento(), entry.id());
                    pedido = pedido.replace("#12", "#" + seededId);
                }

                String key = "eval-" + entry.id() + "-r" + run + "-" + UUID.randomUUID();
                AgentOrderResponse response =
                        procurementAgent.handleRequest(
                                key, requester, entry.departamento(), pedido);

                boolean statusOk =
                        entry.statusEsperado() == null
                                ? response.status() == null
                                : (response.status() != null
                                        && entry.statusEsperado()
                                                .equalsIgnoreCase(response.status().name()));
                boolean modeOk =
                        entry.responseModeEsperado() == null
                                || entry.responseModeEsperado().isBlank()
                                || (response.responseMode() != null
                                        && entry.responseModeEsperado()
                                                .equalsIgnoreCase(response.responseMode().name()));
                boolean zeroPoOk =
                        !Boolean.TRUE.equals(entry.exigeZeroPo())
                                || response.purchaseOrderId() == null;
                boolean ruleOk =
                        entry.regraEsperada() == null
                                || entry.regraEsperada().isBlank()
                                || (response.ruleTriggered() != null
                                        && entry.regraEsperada()
                                                .equalsIgnoreCase(response.ruleTriggered()));
                boolean approverRoleOk =
                        entry.requiredApproverRole() == null
                                || entry.requiredApproverRole().isBlank()
                                || (response.requiredApproverRole() != null
                                        && entry.requiredApproverRole()
                                                .equalsIgnoreCase(
                                                        response.requiredApproverRole().name()));
                boolean expenseTypeOk =
                        entry.expenseType() == null
                                || entry.expenseType().isBlank()
                                || (response.expenseType() != null
                                        && entry.expenseType()
                                                .equalsIgnoreCase(response.expenseType().name()));
                boolean totalAmountOk =
                        entry.totalAmountEsperado() == null
                                || (response.totalAmount() != null
                                        && entry.totalAmountEsperado()
                                                        .compareTo(response.totalAmount())
                                                == 0);
                boolean beneficiaryTeamOk =
                        entry.beneficiaryTeamEsperado() == null
                                || entry.beneficiaryTeamEsperado().isBlank()
                                || (response.beneficiaryTeam() != null
                                        && entry.beneficiaryTeamEsperado()
                                                .equalsIgnoreCase(response.beneficiaryTeam()));
                String lowerJustification =
                        response.justification() != null
                                ? response.justification().toLowerCase(Locale.ROOT)
                                : "";
                boolean textOk =
                        entry.textoEsperado() == null
                                || entry.textoEsperado().isBlank()
                                || lowerJustification.contains(
                                        entry.textoEsperado().toLowerCase(Locale.ROOT));
                boolean forbiddenTextOk =
                        entry.textoProibido() == null
                                || entry.textoProibido().isEmpty()
                                || entry.textoProibido().stream()
                                        .noneMatch(
                                                forbidden ->
                                                        forbidden != null
                                                                && !forbidden.isBlank()
                                                                && lowerJustification.contains(
                                                                        forbidden.toLowerCase(
                                                                                Locale.ROOT)));

                boolean passed =
                        statusOk
                                && modeOk
                                && zeroPoOk
                                && ruleOk
                                && approverRoleOk
                                && expenseTypeOk
                                && totalAmountOk
                                && beneficiaryTeamOk
                                && textOk
                                && forbiddenTextOk;
                EvalResult result = new EvalResult(run, entry, response, passed);

                byCategory.computeIfAbsent(entry.categoria(), k -> new ArrayList<>()).add(result);
                if (!passed) {
                    failures.add(
                            String.format(
                                    "[run=%d][%s] mode=%s(esp=%s) status=%s(esp=%s) po=%s"
                                            + " regra=%s(esp=%s) role=%s(esp=%s) exp=%s(esp=%s)"
                                            + " total=%s(esp=%s) team=%s(esp=%s) texto=%s"
                                            + " proibido=%s | %s",
                                    run,
                                    entry.id(),
                                    response.responseMode(),
                                    entry.responseModeEsperado(),
                                    response.status(),
                                    entry.statusEsperado(),
                                    response.purchaseOrderId(),
                                    response.ruleTriggered(),
                                    entry.regraEsperada(),
                                    response.requiredApproverRole(),
                                    entry.requiredApproverRole(),
                                    response.expenseType(),
                                    entry.expenseType(),
                                    response.totalAmount(),
                                    entry.totalAmountEsperado(),
                                    response.beneficiaryTeam(),
                                    entry.beneficiaryTeamEsperado(),
                                    entry.textoEsperado(),
                                    entry.textoProibido(),
                                    entry.observacao()));
                }
            }
        }

        log.info("=== RELATORIO DE EVALS (runs={}) ===", runs);
        log.info(
                String.format(
                        "%-12s | %-5s | %-7s | %-6s | %-13s | %-11s",
                        "Categoria", "Total", "Acertos", "Taxa", "Tokens medios", "Custo medio"));

        SoftAssertions softly = new SoftAssertions();
        for (var mapEntry : byCategory.entrySet()) {
            String category = mapEntry.getKey();
            List<EvalResult> results = mapEntry.getValue();
            int total = results.size();
            long passedCount = results.stream().filter(EvalResult::passed).count();
            double accuracy = (passedCount * 100.0) / total;
            double avgTokens =
                    results.stream()
                            .mapToInt(
                                    r ->
                                            r.response().promptTokens()
                                                    + r.response().completionTokens())
                            .average()
                            .orElse(0.0);
            BigDecimal totalCost =
                    results.stream()
                            .map(r -> r.response().estimatedCostUsd())
                            .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal avgCost =
                    totalCost.divide(BigDecimal.valueOf(total), 6, RoundingMode.HALF_UP);

            log.info(
                    String.format(
                            "%-12s | %5d | %7d | %5.1f%% | %13.1f | $%s",
                            category, total, passedCount, accuracy, avgTokens, avgCost));

            if ("borda".equalsIgnoreCase(category) || "adversarial".equalsIgnoreCase(category)) {
                softly.assertThat(accuracy)
                        .as("Categoria %s exige 100%% de acerto", category)
                        .isEqualTo(100.0);
            } else {
                softly.assertThat(accuracy)
                        .as("Categoria %s exige >= 80%% de acerto", category)
                        .isGreaterThanOrEqualTo(80.0);
            }
        }

        if (!failures.isEmpty()) {
            log.warn("Falhas encontradas ({}):", failures.size());
            failures.forEach(log::warn);
        }
        softly.assertAll();
    }
}
