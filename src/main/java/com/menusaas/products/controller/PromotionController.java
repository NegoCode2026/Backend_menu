package com.menusaas.products.controller;

import com.menusaas.products.service.PromotionService;
import com.menusaas.shared.api.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/promotions")
@PreAuthorize("hasRole('RESTAURANT_ADMIN')")
@RequiredArgsConstructor
public class PromotionController {
    private final PromotionService promotions;

    public record Publication(@NotNull Boolean active) {}

    @GetMapping
    public ApiResponse<List<PromotionService.Offer>> list() {
        return ApiResponse.ok(promotions.listMine());
    }

    @GetMapping("/options")
    public ApiResponse<List<PromotionService.Option>> options() {
        return ApiResponse.ok(promotions.optionsMine());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<PromotionService.Offer> create(@Valid @RequestBody PromotionService.Request request) {
        return ApiResponse.ok(promotions.create(request));
    }

    @PutMapping("/{id}/publication")
    public ApiResponse<PromotionService.Offer> publish(@PathVariable Long id, @Valid @RequestBody Publication request) {
        return ApiResponse.ok(promotions.publish(id, request.active()));
    }
}
