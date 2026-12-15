package com.menusaas.reports.controller;

import com.menusaas.reports.dto.ProfitsResponse;
import com.menusaas.reports.service.ProfitReportService;
import com.menusaas.shared.api.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;

@Tag(name = "Reports", description = "Ganancias por pedidos entregados (tenant-scoped)")
@RestController
@RequestMapping("/api/reports")
@PreAuthorize("@permissions.has('REPORTS_VIEW')")
@RequiredArgsConstructor
public class ReportController {

    private final ProfitReportService profitReportService;
    private final com.menusaas.reports.service.BranchReportService branchReports;
    private final com.menusaas.shared.audit.SiteAudit audit;

    @GetMapping("/branches")
    @PreAuthorize("hasRole('RESTAURANT_ADMIN')")
    public ApiResponse<java.util.List<com.menusaas.reports.service.BranchReportService.Row>> branches(
            @RequestParam LocalDate from, @RequestParam LocalDate to) {
        return ApiResponse.ok(branchReports.summary(from, to));
    }

    @GetMapping("/activity")
    @PreAuthorize("hasRole('RESTAURANT_ADMIN')")
    public ApiResponse<java.util.List<com.menusaas.shared.audit.SiteAudit.Entry>> activity(
            @RequestParam(required = false) Long before) {
        return ApiResponse.ok(audit.recent(before));
    }

    @Operation(summary = "Utilidades del día/semana/mes (?period=day|week|month&date=YYYY-MM-DD)")
    @GetMapping("/profits")
    public ApiResponse<ProfitsResponse> profits(
            @RequestParam(defaultValue = "day") String period,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return ApiResponse.ok(profitReportService.getProfits(period, date));
    }
}
