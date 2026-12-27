package com.portfolio.procurement.agent.tools;

import com.portfolio.procurement.dto.CreateOrderRequest;
import com.portfolio.procurement.dto.OrderResponse;
import com.portfolio.procurement.model.Budget;
import com.portfolio.procurement.model.Quote;
import com.portfolio.procurement.model.SupplierStatus;
import com.portfolio.procurement.repository.BudgetRepository;
import com.portfolio.procurement.repository.QuoteRepository;
import com.portfolio.procurement.service.OrderService;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

@Component
public class ProcurementTools {

    private final QuoteRepository quoteRepository;
    private final BudgetRepository budgetRepository;
    private final OrderService orderService;

    public ProcurementTools(
            QuoteRepository quoteRepository,
            BudgetRepository budgetRepository,
            OrderService orderService) {
        this.quoteRepository = quoteRepository;
        this.budgetRepository = budgetRepository;
        this.orderService = orderService;
    }

    public record QuoteSummary(
            Long supplierId,
            String supplierName,
            String itemName,
            BigDecimal unitPrice,
            Integer deliveryDays
    ) {
    }

    public record BudgetSummary(String department, BigDecimal availableBudget) {
    }

    @Transactional(readOnly = true)
    @Tool(description = "Lista ate 3 cotacoes de fornecedores ACTIVE para um item, ordenadas pelo menor preco.")
    public List<QuoteSummary> listQuotesForItem(
            @ToolParam(description = "Nome do item a cotar") String itemName) {
        List<Quote> quotes = quoteRepository
                .findTop3ByItemNameIgnoreCaseAndSupplierStatusOrderByUnitPriceAscDeliveryDaysAsc(
                        itemName, SupplierStatus.ACTIVE);
        return quotes.stream()
                .map(q -> new QuoteSummary(
                        q.getSupplier().getId(),
                        q.getSupplier().getName(),
                        q.getItemName(),
                        q.getUnitPrice(),
                        q.getDeliveryDays()))
                .toList();
    }

    @Tool(description = "Consulta o saldo disponivel do orcamento de um departamento.")
    public BudgetSummary getDepartmentBudget(
            @ToolParam(description = "Nome do departamento (MVP atende apenas TI)") String department) {
        Budget budget = budgetRepository.findByDepartmentIgnoreCase(department)
                .orElse(null);
        if (budget == null) {
            return new BudgetSummary(department, BigDecimal.ZERO);
        }
        return new BudgetSummary(budget.getDepartment(), budget.getAvailableBudget());
    }

    @Tool(description = "Submete um pedido de compra passando pelas regras deterministicas, idempotencia e auditoria.")
    public OrderResponse submitPurchaseOrder(
            @ToolParam(description = "Chave unica de idempotencia do pedido") String idempotencyKey,
            @ToolParam(description = "Nome do solicitante") String requester,
            @ToolParam(description = "Departamento solicitante") String department,
            @ToolParam(description = "Nome do item") String itemName,
            @ToolParam(description = "Quantidade desejada") Integer quantity,
            @ToolParam(description = "ID do fornecedor escolhido") Long supplierId,
            @ToolParam(description = "Valor total do pedido") BigDecimal totalAmount,
            @ToolParam(description = "Justificativa curta do agente") String justification) {
        CreateOrderRequest request = new CreateOrderRequest(
                requester,
                department,
                itemName,
                quantity,
                supplierId,
                totalAmount,
                justification,
                0,
                0,
                BigDecimal.ZERO);
        OrderService.CreateOrderResult result = orderService.createOrder(idempotencyKey, request);
        return OrderResponse.from(result.order());
    }
}
