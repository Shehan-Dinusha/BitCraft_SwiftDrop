package com.swiftdrop.delivery.dto;

import com.swiftdrop.contracts.enums.SriLankanDistrict;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

@Schema(description = "The admin's view of the cash: where each district's money is now, what reached the bank in the "
        + "period, and the deposits waiting for confirmation. Dates are Asia/Colombo days.")
public record CashOverviewResponse(
        @Schema(description = "First included date", example = "2026-11-01") LocalDate from,
        @Schema(description = "Last included date", example = "2026-11-29") LocalDate to,
        @Schema(description = "ISO currency", example = "LKR") String currency,
        @Schema(description = "Every deposit waiting for an admin, oldest first") List<CashDepositResponse> toConfirm,
        @Schema(description = "Districts with any cash now or any banked or short in the period, A to Z")
        List<District> districts
) {

    @Schema(name = "CashOverviewDistrict", description = "One district's cash")
    public record District(
            @Schema(description = "District") SriLankanDistrict district,
            @Schema(description = "Now: with couriers, not handed over", example = "3170.00") BigDecimal withCouriers,
            @Schema(description = "Now: handed over, not counted", example = "770.00") BigDecimal toCount,
            @Schema(description = "Now: counted at the hub, not banked", example = "1820.00") BigDecimal atHub,
            @Schema(description = "Now: banked, waiting for an admin", example = "25400.00") BigDecimal toConfirm,
            @Schema(description = "Deposits made in the period that an admin confirmed", example = "48200.00")
            BigDecimal banked,
            @Schema(description = "Missing from handovers counted in the period", example = "70.00") BigDecimal shortage,
            @Schema(description = "When the oldest fee not yet banked was collected; null when everything is banked")
            Instant oldestUnbankedAt
    ) {
    }
}
