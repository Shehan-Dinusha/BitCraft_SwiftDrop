package com.swiftdrop.analytics.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.swiftdrop.contracts.enums.SriLankanDistrict;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.ALWAYS)
@Schema(description = "Each courier's delivery outcomes in the dispatcher's district for a period.")
public record CourierResultsResponse(
        @Schema(description = "First included date") LocalDate from,
        @Schema(description = "Last included date") LocalDate to,
        @Schema(description = "Business reporting timezone", example = "Asia/Colombo") String timezone,
        @Schema(description = "The dispatcher's district") SriLankanDistrict district,
        @Schema(description = "Couriers of the district, and any courier with an outcome there, most outcomes first")
        List<Courier> couriers) {

    @Schema(name = "CourierResult", description = "One courier's outcomes")
    public record Courier(
            @Schema(description = "Courier UUID") UUID courierId,
            @Schema(description = "Courier name") String courierName,
            @Schema(description = "Delivered outcomes") long delivered,
            @Schema(description = "Final failed outcomes") long failed,
            @Schema(description = "100 * delivered / (delivered + failed), two decimals; null without outcomes",
                    types = {"number", "null"}) BigDecimal successRatePercent) {
    }
}
