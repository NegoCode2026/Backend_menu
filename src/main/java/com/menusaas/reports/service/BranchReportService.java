package com.menusaas.reports.service;

import com.menusaas.restaurants.service.BranchService;
import com.menusaas.restaurants.service.RestaurantService;
import com.menusaas.shared.api.BadRequestException;
import com.menusaas.shared.security.SecurityUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class BranchReportService {
    private final BranchService branches;
    private final RestaurantService restaurants;
    private final NamedParameterJdbcTemplate jdbc;

    public record Row(long id, String name, long orders, BigDecimal sales, BigDecimal cost, BigDecimal tips) {}

    @Transactional(readOnly = true)
    public List<Row> summary(LocalDate from, LocalDate to) {
        if (to.isBefore(from) || to.isAfter(from.plusDays(365))) {
            throw new BadRequestException("Selecciona entre 1 y 366 días");
        }
        var zone = restaurants.businessZone(SecurityUtils.currentUser().getHomeRestaurantId());
        var ids = branches.list().stream().map(BranchService.Site::id).toList();
        // Aggregate items per order first so that an order with several dishes contributes its total once.
        return jdbc.query("""
                WITH tickets AS (
                    SELECT o.id, o.restaurant_id, o.total_amount, o.tip_amount,
                           coalesce(sum(i.unit_cost * i.quantity), 0) AS cost
                    FROM orders o LEFT JOIN order_items i ON i.order_id = o.id
                    WHERE o.restaurant_id IN (:ids) AND o.status = 'DELIVERED'
                      AND coalesce(o.delivered_at, o.created_at) >= :start
                      AND coalesce(o.delivered_at, o.created_at) < :end
                    GROUP BY o.id
                )
                SELECT r.id, r.name, count(t.id) AS orders,
                       coalesce(sum(t.total_amount - t.tip_amount),0) AS sales,
                       coalesce(sum(t.cost),0) AS cost, coalesce(sum(t.tip_amount),0) AS tips
                FROM restaurants r LEFT JOIN tickets t ON r.id = t.restaurant_id
                WHERE r.id IN (:ids) GROUP BY r.id ORDER BY sales DESC, r.id
                """, Map.of("ids", ids, "start", Timestamp.from(from.atStartOfDay(zone).toInstant()),
                        "end", Timestamp.from(to.plusDays(1).atStartOfDay(zone).toInstant())),
                (rs, row) -> new Row(rs.getLong("id"), rs.getString("name"), rs.getLong("orders"),
                        rs.getBigDecimal("sales"), rs.getBigDecimal("cost"), rs.getBigDecimal("tips")));
    }
}
