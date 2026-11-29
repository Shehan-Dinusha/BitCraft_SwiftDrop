package com.swiftdrop.analytics.controller;

import com.swiftdrop.analytics.dto.OperationalKpiSummaryResponse;
import com.swiftdrop.analytics.service.SlaMetricsAggregationService;
import com.swiftdrop.analytics.security.OperationalReportAccess;
import com.swiftdrop.analytics.security.ReportDistrict;
import com.swiftdrop.contracts.dto.ApiResponse;
import com.swiftdrop.contracts.enums.SriLankanDistrict;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;


@RestController
@RequestMapping({"/api/v1/analytics", "/api/v1/operational-kpi"})
@Tag(name = "OperationalKpi", description = "Operational KPI and SLA Metrics API")
public class OperationalKpiController {

    private final SlaMetricsAggregationService metricsService;

    public OperationalKpiController(SlaMetricsAggregationService metricsService) {
        this.metricsService = metricsService;
    }

    @GetMapping("/health")
    @Operation(summary = "Health check endpoint for operational analytics")
    public ApiResponse<String> health() {
        return ApiResponse.success("OperationalKpiController is ready");
    }

    @GetMapping("/kpis")
    @OperationalReportAccess
    @Operation(summary = "Operational KPIs for today: the dispatcher's district, or any or every district for an admin")
    public ApiResponse<OperationalKpiSummaryResponse> getKpis(
            @RequestParam(required = false) SriLankanDistrict district, HttpServletRequest request) {
        return ApiResponse.success(metricsService.getKpiSummary(ReportDistrict.of(request, district)), "Operational KPIs retrieved successfully");
    }

    @PostMapping("/snapshots/aggregate")
    @OperationalReportAccess
    @Operation(summary = "Read current persisted analytics projections")
    public ApiResponse<OperationalKpiSummaryResponse> aggregateSnapshots(
            @RequestParam(required = false) SriLankanDistrict district, HttpServletRequest request) {
        return ApiResponse.success(metricsService.getKpiSummary(ReportDistrict.of(request, district)), "Current analytics projections retrieved");
    }
}
