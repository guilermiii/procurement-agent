package com.portfolio.procurement.service;

import com.portfolio.procurement.agent.tools.ProcurementTools;
import com.portfolio.procurement.model.Budget;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.PurchaseOrder;
import com.portfolio.procurement.model.Quote;
import com.portfolio.procurement.model.Supplier;
import com.portfolio.procurement.model.SupplierStatus;
import com.portfolio.procurement.repository.BudgetRepository;
import com.portfolio.procurement.repository.QuoteRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProcurementToolsTest {

    @Mock
    private QuoteRepository quoteRepository;
    @Mock
    private BudgetRepository budgetRepository;
    @Mock
    private OrderService orderService;

    @InjectMocks
    private ProcurementTools procurementTools;

    @Test
    void shouldListTop3ActiveQuotesOrderedByPrice() {
        Supplier supplier = new Supplier("TechCorp", SupplierStatus.ACTIVE);
        Quote quote = new Quote(supplier, "Mouse", new BigDecimal("120.00"), 2);

        when(quoteRepository.findTop3ByItemNameIgnoreCaseAndSupplierStatusOrderByUnitPriceAscDeliveryDaysAsc(
                "Mouse", SupplierStatus.ACTIVE)).thenReturn(List.of(quote));

        var result = procurementTools.listQuotesForItem("Mouse");

        assertThat(result).hasSize(1);
        assertThat(result.getFirst().supplierName()).isEqualTo("TechCorp");
        assertThat(result.getFirst().unitPrice()).isEqualByComparingTo("120.00");
    }

    @Test
    void shouldReturnBudgetOrZeroWhenDepartmentNotFound() {
        when(budgetRepository.findByDepartmentIgnoreCase("TI"))
                .thenReturn(Optional.of(new Budget("TI", new BigDecimal("10000.00"))));
        when(budgetRepository.findByDepartmentIgnoreCase("RH"))
                .thenReturn(Optional.empty());

        assertThat(procurementTools.getDepartmentBudget("TI").availableBudget())
                .isEqualByComparingTo("10000.00");
        assertThat(procurementTools.getDepartmentBudget("RH").availableBudget())
                .isEqualByComparingTo("0");
    }

    @Test
    void shouldDelegateOrderSubmissionToOrderService() {
        PurchaseOrder saved = new PurchaseOrder(
                "key-1", "gui", "TI", "Mouse", 2, 1L, new BigDecimal("240.00"), OrderStatus.APPROVED, null);
        when(orderService.createOrder(eq("key-1"), any()))
                .thenReturn(new OrderService.CreateOrderResult(saved, true));

        var response = procurementTools.submitPurchaseOrder(
                "key-1", "gui", "TI", "Mouse", 2, 1L, new BigDecimal("240.00"), "menor preco");

        assertThat(response.status()).isEqualTo(OrderStatus.APPROVED);
        verify(orderService).createOrder(eq("key-1"), any());
    }
}
