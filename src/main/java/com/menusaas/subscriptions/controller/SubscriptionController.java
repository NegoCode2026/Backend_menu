package com.menusaas.subscriptions.controller;

import com.menusaas.shared.api.ApiResponse;
import com.menusaas.subscriptions.dto.PlanResponse;
import com.menusaas.subscriptions.dto.SubscribeResult;
import com.menusaas.subscriptions.dto.SubscriptionRequest;
import com.menusaas.subscriptions.dto.SubscriptionResponse;
import com.menusaas.subscriptions.service.SubscriptionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@Tag(name = "Subscriptions", description = "Planes y suscripción del restaurante (ciclo de vida completo)")
@RestController
@RequestMapping("/api/subscriptions")
@RequiredArgsConstructor
public class SubscriptionController {

    private final SubscriptionService subscriptionService;

    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    private Long principalSite() {
        Long id = com.menusaas.shared.security.SecurityUtils.currentRestaurantId();
        if (Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT parent_restaurant_id IS NOT NULL FROM restaurants WHERE id=?", Boolean.class, id))) {
            throw new org.springframework.security.access.AccessDeniedException("Gestiona el plan desde la sede principal.");
        }
        return id;
    }

    @GetMapping("/usage")
    @PreAuthorize("@permissions.has('SETTINGS_EDIT')")
    public ApiResponse<java.util.Map<String, Object>> usage() {
        return ApiResponse.ok(jdbc.queryForMap("""
            SELECT tavita_usage(id,'sites') AS sites, tavita_usage(id,'tables') AS tables,
                   tavita_usage(id,'users') AS users, tavita_usage(id,'orders') AS orders,
                   tavita_usage(id,'bytes') AS bytes FROM restaurants WHERE id=?
            """, principalSite()));
    }

    @Operation(summary = "Listar planes disponibles")
    @GetMapping("/plans")
    public ApiResponse<List<PlanResponse>> listPlans() {
        return ApiResponse.ok(subscriptionService.listPlans());
    }

    @Operation(summary = "Mi suscripción actual")
    @GetMapping("/me")
    @PreAuthorize("@permissions.has('SETTINGS_EDIT')")
    public ApiResponse<SubscriptionResponse> getMine() {
        principalSite();
        return ApiResponse.ok(subscriptionService.getMySubscription());
    }

    @Operation(summary = "Suscribirse/cambiar a un plan (redirige a la pasarela si está configurada)")
    @PostMapping("/subscribe")
    @PreAuthorize("@permissions.has('SETTINGS_EDIT')")
    public ApiResponse<SubscribeResult> subscribe(@Valid @RequestBody SubscriptionRequest request) {
        principalSite();
        return ApiResponse.ok("Suscripción procesada", subscriptionService.subscribe(request));
    }

    @Operation(summary = "Cancelar la suscripción activa")
    @PostMapping("/cancel")
    @PreAuthorize("@permissions.has('SETTINGS_EDIT')")
    public ApiResponse<SubscriptionResponse> cancel() {
        principalSite();
        return ApiResponse.ok("Suscripción cancelada", subscriptionService.cancelMySubscription());
    }
}
