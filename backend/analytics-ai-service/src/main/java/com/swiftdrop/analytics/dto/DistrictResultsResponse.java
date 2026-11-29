package com.swiftdrop.analytics.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.swiftdrop.contracts.enums.SriLankanDistrict;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@JsonInclude(JsonInclude.Include.ALWAYS)
@Schema(description = "Every district side by side for a period. Orders count for the pickup district, outcomes for the "
        + "district handling the parcel when it ended.")
public record DistrictResultsResponse(
        @Schema(description = "First included date") LocalDate from,
        @Schema(description = "Last included date") LocalDate to,
        @Schema(description = "Business reporting timezone", example = "Asia/Colombo") String timezone,
        @Schema(description = "Districts with any order or outcome in the period, A to Z") List<District> districts) {

    @Schema(name = "DistrictResult", description = "One district's orders and outcomes")
    public record District(
            @Schema(description = "District") SriLankanDistrict district,
            @Schema(description = "Orders booked with a pickup here") long created,
            @Schema(description = "Delivered outcomes") long delivered,
            @Schema(description = "Final failed outcomes") long failed,
            @Schema(description = "100 * delivered / (delivered + failed), two decimals; null without outcomes",
                    types = {"number", "null"}) BigDecimal successRatePercent) {
    }
}
