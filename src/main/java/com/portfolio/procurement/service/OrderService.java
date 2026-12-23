package com.portfolio.procurement.service;

import com.portfolio.procurement.dto.ApprovalDecisionRequest;
import com.portfolio.procurement.dto.CreateOrderRequest;
import com.portfolio.procurement.model.Budget;
import com.portfolio.procurement.model.IdempotencyKeyRecord;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.PurchaseOrder;
import com.portfolio.procurement.model.Supplier;
import com.portfolio.procurement.model.SupplierStatus;
import com.portfolio.procurement.repository.BudgetRepository;
import com.portfolio.procurement.repository.PurchaseOrderRepository;
import com.portfolio.procurement.repository.QuoteRepository;
import com.portfolio.procurement.repository.SupplierRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

@Service
public class OrderService {

    private final PurchaseOrderRepository orderRepository;
    private final SupplierRepository supplierRepository;
    private final BudgetRepository budgetRepository;
    private final QuoteRepository quoteRepository;
    private final PolicyService policyService;
    private final IdempotencyService idempotencyService;
    private final AuditService auditService;

    public OrderService(
            PurchaseOrderRepository orderRepository,
            SupplierRepository supplierRepository,
            BudgetRepository budgetRepository,
            QuoteRepository quoteRepository,
            PolicyService policyService,
            IdempotencyService idempotencyService,
            AuditService auditService) {
        this.orderRepository = orderRepository;
        this.supplierRepository = supplierRepository;
        this.budgetRepository = budgetRepository;
        this.quoteRepository = quoteRepository;
        this.policyService = policyService;
        this.idempotencyService = idempotencyService;
        this.auditService = auditService;
    }

    public record CreateOrderResult(PurchaseOrder order, boolean created) {
    }

    @Transactional
    public CreateOrderResult createOrder(String idempotencyKey, CreateOrderRequest request) {
        String requestHash = idempotencyService.computeHash(request);
        Optional<IdempotencyKeyRecord> existing = idempotencyService.findAndValidate(idempotencyKey, requestHash);
        if (existing.isPresent()) {
            PurchaseOrder found = orderRepository.findById(existing.get().getPurchaseOrderId())
                    .orElseThrow(() -> new ResourceNotFoundException("Pedido associado a chave nao encontrado"));
            return new CreateOrderResult(found, false);
        }

        Supplier supplier = supplierRepository.findById(request.supplierId())
                .orElseThrow(() -> new ResourceNotFoundException("Fornecedor nao encontrado: " + request.supplierId()));

        Budget budget = budgetRepository.findByDepartmentForUpdate(PolicyService.ALLOWED_DEPARTMENT)
                .orElseThrow(() -> new ResourceNotFoundException("Orcamento do departamento TI nao encontrado"));

        long activeQuotesCount = quoteRepository
                .countByItemNameIgnoreCaseAndSupplierStatus(request.itemName(), SupplierStatus.ACTIVE);

        PolicyService.PolicyDecision decision = policyService.evaluate(
                request.department(), supplier, budget, request.totalAmount(), request.quantity(), activeQuotesCount);

        PurchaseOrder order = new PurchaseOrder(
                idempotencyKey,
                request.requester(),
                request.department(),
                request.itemName(),
                request.quantity(),
                supplier.getId(),
                request.totalAmount(),
                decision.status(),
                decision.reason());

        if (decision.status() == OrderStatus.APPROVED) {
            budget.debit(request.totalAmount());
            budgetRepository.save(budget);
            order.markBudgetDebited();
        }

        PurchaseOrder saved = orderRepository.save(order);
        idempotencyService.save(idempotencyKey, requestHash, saved.getId(), 201);

        auditService.record(
                saved.getId(),
                saved.getRequester(),
                saved.getSupplierId(),
                saved.getStatus().name(),
                decision.ruleTriggered(),
                request.agentJustification(),
                request.promptTokens() != null ? request.promptTokens() : 0,
                request.completionTokens() != null ? request.completionTokens() : 0,
                request.estimatedCostUsd() != null ? request.estimatedCostUsd() : BigDecimal.ZERO);

        return new CreateOrderResult(saved, true);
    }

    @Transactional
    public PurchaseOrder decideApproval(Long orderId, ApprovalDecisionRequest request) {
        PurchaseOrder order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Pedido nao encontrado: " + orderId));

        // Idempotencia na aprovacao humana: se ja esta aprovado com saldo debitado, apenas retorna
        if (request.approved() && order.getStatus() == OrderStatus.APPROVED) {
            return order;
        }
        if (!request.approved() && order.getStatus() == OrderStatus.REJECTED) {
            return order;
        }
        if (order.getStatus() != OrderStatus.PENDING_APPROVAL) {
            throw new ConflictException("Pedido nao esta aguardando aprovacao humana: " + order.getStatus());
        }

        if (request.approved()) {
            Budget budget = budgetRepository.findByDepartmentForUpdate(PolicyService.ALLOWED_DEPARTMENT)
                    .orElseThrow(() -> new ResourceNotFoundException("Orcamento do departamento TI nao encontrado"));

            if (order.getTotalAmount().compareTo(budget.getAvailableBudget()) > 0) {
                order.markRejected("Orçamento insuficiente no momento da aprovacao");
                PurchaseOrder saved = orderRepository.save(order);
                auditService.record(
                        saved.getId(),
                        request.approver(),
                        saved.getSupplierId(),
                        saved.getStatus().name(),
                        "INSUFFICIENT_BUDGET_ON_APPROVAL",
                        request.reason(),
                        0,
                        0,
                        BigDecimal.ZERO);
                return saved;
            }

            if (!order.isBudgetDebited()) {
                budget.debit(order.getTotalAmount());
                budgetRepository.save(budget);
                order.markBudgetDebited();
            }
            order.markApproved();
            PurchaseOrder saved = orderRepository.save(order);
            auditService.record(
                    saved.getId(),
                    request.approver(),
                    saved.getSupplierId(),
                    saved.getStatus().name(),
                    "HUMAN_APPROVED",
                    request.reason(),
                    0,
                    0,
                    BigDecimal.ZERO);
            return saved;
        }

        String reason = (request.reason() != null && !request.reason().isBlank())
                ? request.reason()
                : "Rejeitado na aprovacao humana";
        order.markRejected(reason);
        PurchaseOrder saved = orderRepository.save(order);
        auditService.record(
                saved.getId(),
                request.approver(),
                saved.getSupplierId(),
                saved.getStatus().name(),
                "HUMAN_REJECTED",
                reason,
                0,
                0,
                BigDecimal.ZERO);
        return saved;
    }

    @Transactional(readOnly = true)
    public PurchaseOrder findById(Long id) {
        return orderRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Pedido nao encontrado: " + id));
    }

    @Transactional(readOnly = true)
    public List<PurchaseOrder> findAll() {
        return orderRepository.findAll();
    }
}
