package com.swiftdrop.analytics.dto;

import com.swiftdrop.contracts.enums.DeliveryFailureReason;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;
import java.util.List;

@Schema(description = "Why parcels were not delivered in a period: the failed outcomes of the Failed total, by cause.")
public record FailureReasonsResponse(
        @Schema(description = "First included date") LocalDate from,
        @Schema(description = "Last included date") LocalDate to,
        @Schema(description = "Business reporting timezone", example = "Asia/Colombo") String timezone,
        @Schema(description = "Failed outcomes; the sum of the causes") long failed,
        @Schema(description = "Causes with at least one failure, most first") List<Cause> causes) {

    @Schema(name = "FailureCauseCount", description = "Failed outcomes of one cause")
    public record Cause(
            @Schema(description = "Cause") FailureCause cause,
            @Schema(description = "Failed outcomes") long failed) {
    }

    /** The failure reasons couriers record, grouped into what an operations team acts on. */
    @Schema(description = "Why a parcel was not delivered. NOT_RECORDED: no reason was given.")
    public enum FailureCause {
        RECIPIENT_UNAVAILABLE, WRONG_ADDRESS, REFUSED, NO_ACCESS, LOST_OR_DAMAGED, WEATHER, OTHER, NOT_RECORDED;

        public static FailureCause of(DeliveryFailureReason reason) {
            if (reason == null) return NOT_RECORDED;
            return switch (reason) {
                case CUSTOMER_UNAVAILABLE, RECIPIENT_UNAVAILABLE -> RECIPIENT_UNAVAILABLE;
                case WRONG_ADDRESS, INCORRECT_ADDRESS -> WRONG_ADDRESS;
                case REFUSED_BY_CUSTOMER, RECIPIENT_REJECTED -> REFUSED;
                case ACCESS_RESTRICTED -> NO_ACCESS;
                case DAMAGED, DAMAGED_IN_TRANSIT, LOST -> LOST_OR_DAMAGED;
                case WEATHER_DELAY, ADVERSE_WEATHER -> WEATHER;
                case PAYMENT_FAILED, OTHER -> OTHER;
            };
        }
    }
}
