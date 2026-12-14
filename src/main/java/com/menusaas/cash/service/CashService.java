package com.menusaas.cash.service;

import com.menusaas.shared.audit.SiteAudit;

import com.menusaas.cash.dto.CashClosingResponse;
import com.menusaas.cash.dto.CashTodayResponse;
import com.menusaas.cash.dto.CloseCashRequest;
import com.menusaas.cash.entity.CashClosing;
import com.menusaas.cash.repository.CashClosingRepository;
import com.menusaas.orders.entity.Order;
import com.menusaas.orders.entity.PaymentMethod;
import com.menusaas.orders.service.OrderService;
import com.menusaas.shared.security.SecurityUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Cierre de caja diario: lo esperado sale de los pedidos ENTREGADOS del día
 * agrupados por método de pago; el cajero cuenta el efectivo físico y queda
 * la diferencia (faltante/sobrante) registrada con quién cerró.
 */
@Service
@RequiredArgsConstructor
public class CashService {

    private final OrderService orderService;
    private final CashClosingRepository closingRepository;
    private final com.menusaas.restaurants.service.RestaurantService restaurants;
    private final SiteAudit audit;

    @Transactional(readOnly = true)
    public CashTodayResponse today() {
        Long restaurantId = SecurityUtils.currentRestaurantId();
        var zone = restaurants.businessZone(restaurantId);
        LocalDate date = LocalDate.now(zone);

        List<Order> delivered = orderService.cashLedger(
                restaurantId,
                date.atStartOfDay(zone).toInstant(),
                date.plusDays(1).atStartOfDay(zone).toInstant());

        BigDecimal cash = BigDecimal.ZERO;
        BigDecimal card = BigDecimal.ZERO;
        BigDecimal transfer = BigDecimal.ZERO;
        long unpaid = 0;
        java.util.List<com.menusaas.orders.dto.OrderResponse> unpaidOrders = new java.util.ArrayList<>();
        java.util.List<com.menusaas.orders.dto.OrderResponse> paidOrders = new java.util.ArrayList<>();
        for (Order order : delivered) {
            BigDecimal total = order.getTotalAmount() != null ? order.getTotalAmount() : BigDecimal.ZERO;
            if (order.getPaymentMethod() == null) {
                unpaid++;
                unpaidOrders.add(com.menusaas.orders.dto.OrderResponse.from(order));
            } else if (order.getPaymentMethod() == PaymentMethod.CASH) {
                cash = cash.add(total);
                paidOrders.add(com.menusaas.orders.dto.OrderResponse.from(order));
            } else if (order.getPaymentMethod() == PaymentMethod.CARD) {
                card = card.add(total);
                paidOrders.add(com.menusaas.orders.dto.OrderResponse.from(order));
            } else {
                transfer = transfer.add(total);
                paidOrders.add(com.menusaas.orders.dto.OrderResponse.from(order));
            }
        }
        // Lo más recién cobrado primero (paidAt; si falta, updatedAt).
        paidOrders.sort((a, b) -> {
            java.time.Instant pa = a.paidAt() != null ? a.paidAt() : a.updatedAt();
            java.time.Instant pb = b.paidAt() != null ? b.paidAt() : b.updatedAt();
            if (pa == null) return 1;
            if (pb == null) return -1;
            return pb.compareTo(pa);
        });

        CashClosingResponse closing = closingRepository
                .findByRestaurantIdAndBusinessDate(restaurantId, date)
                .map(CashClosingResponse::from)
                .orElse(null);

        return CashTodayResponse.from(date, cash, card, transfer,
                delivered.size(), unpaid, unpaidOrders, paidOrders, closing);
    }

    @Transactional
    public CashClosingResponse closeToday(CloseCashRequest request) {
        Long restaurantId = SecurityUtils.currentRestaurantId();
        restaurants.findByIdForUpdateOrThrow(restaurantId);
        CashTodayResponse expected = today();
        LocalDate date = expected.date();

        CashClosing closing = closingRepository
                .findByRestaurantIdAndBusinessDate(restaurantId, date)
                .orElseGet(() -> CashClosing.builder()
                        .restaurantId(restaurantId)
                        .businessDate(date)
                        .build());
        if (closing.getId() != null) {
            if (closing.getCountedCash().compareTo(request.countedCash()) == 0
                    && closing.getExpectedCash().compareTo(expected.expectedCash()) == 0
                    && java.util.Objects.equals(closing.getNotes(), request.notes())) {
                return CashClosingResponse.from(closing);
            }
            if (request.notes() == null || request.notes().isBlank()) {
                throw new com.menusaas.shared.api.BadRequestException("Indica el motivo de la corrección");
            }
        }
        closing.setExpectedCash(expected.expectedCash());
        closing.setCountedCash(request.countedCash());
        closing.setDifference(request.countedCash().subtract(expected.expectedCash()));
        closing.setNotes(request.notes() != null ? request.notes().trim() : null);
        closing.setClosedBy(SecurityUtils.currentUser().getId());
        String action = closing.getId() == null ? "Cierre de caja" : "Corrección de cierre";
        CashClosing saved = closingRepository.save(closing);
        audit.record(action, "Caja", saved.getId(), date + " · Diferencia " + closing.getDifference() + " COP");
        return CashClosingResponse.from(saved);
    }

    @Transactional(readOnly = true)
    public Page<CashClosingResponse> history(Pageable pageable) {
        return closingRepository
                .findByRestaurantIdOrderByBusinessDateDesc(SecurityUtils.currentRestaurantId(), pageable)
                .map(CashClosingResponse::from);
    }
}
