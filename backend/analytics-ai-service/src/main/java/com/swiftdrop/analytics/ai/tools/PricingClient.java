package com.swiftdrop.analytics.ai.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftdrop.analytics.ai.*;
import com.swiftdrop.contracts.enums.OrderSpeed;
import com.swiftdrop.contracts.enums.SriLankanDistrict;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;

/**
 * Quotes the delivery fee and the promised day through the order service's estimate, the one the booking form
 * uses, so the assistant follows the same rules: Same day only within one district, booked by the cut-off on a
 * working day.
 */
@Component
public class PricingClient {
    /** Same day between two districts; decided here so no request is made. */
    public static final String ONE_DISTRICT_ONLY = "ONE_DISTRICT_ONLY";
    /** Same day refused by the order service: after the cut-off or on a closed day. */
    public static final String PAST_CUTOFF_OR_CLOSED_DAY = "PAST_CUTOFF_OR_CLOSED_DAY";

    private final JsonHttpClient http;
    private final String gateway;
    public PricingClient(ObjectMapper mapper, @Value("${ai.gateway-url:http://localhost:8080}") String gateway) {
        this.http = new JsonHttpClient(mapper, Duration.ofSeconds(3));
        this.gateway = gateway.replaceAll("/+$", "");
    }

    /** Quotes each of {@code speeds}, in the order given. */
    public Map<String, Object> estimate(BigDecimal weight, SriLankanDistrict origin, SriLankanDistrict destination,
                                        List<OrderSpeed> speeds, ToolRequestContext context) {
        ToolExecutor.validateWeight(weight);
        if (origin == null || destination == null) throw new IllegalArgumentException("Districts required");
        if (speeds == null || speeds.isEmpty()) throw new IllegalArgumentException("Speed required");
        List<Map<String, Object>> options = new ArrayList<>();
        for (OrderSpeed speed : speeds) options.add(quote(weight, origin, destination, speed, context));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("outcome", "OK");
        result.put("currency", "LKR");
        result.put("originDistrict", origin.name());
        result.put("destinationDistrict", destination.name());
        result.put("weightKg", weight);
        result.put("basis", "ACTUAL_WEIGHT_ONLY");
        result.put("options", options);
        return result;
    }

    private Map<String, Object> quote(BigDecimal weight, SriLankanDistrict origin, SriLankanDistrict destination,
                                      OrderSpeed speed, ToolRequestContext context) {
        if (speed == OrderSpeed.SAME_DAY && origin != destination) return unavailable(speed, ONE_DISTRICT_ONLY);
        JsonNode root;
        try {
            root = http.request("POST", gateway + "/api/v1/orders/estimate", TrackingClient.headers(context),
                    Map.of("pickupDistrict", origin.name(), "deliveryDistrict", destination.name(),
                            "actualWeightKg", weight, "speed", speed.name()));
        } catch (JsonHttpClient.Failure ex) {
            // The inputs were checked before the call, so a 400 for Same day is the order service refusing it.
            // Its message is never passed on: the model gets a fixed reason code.
            if (speed == OrderSpeed.SAME_DAY && ex.status() == 400) return unavailable(speed, PAST_CUTOFF_OR_CLOSED_DAY);
            throw ex;
        }
        var data = root.path("data");
        if (!root.path("success").asBoolean() || !data.path("estimatedFee").isNumber()
                || data.path("estimatedFee").decimalValue().signum() < 0
                || !"LKR".equals(data.path("currency").asText())) throw new IllegalStateException("Invalid estimate result");
        Map<String, Object> option = new LinkedHashMap<>();
        option.put("speed", speed.name());
        option.put("available", true);
        option.put("estimatedFee", data.path("estimatedFee").decimalValue());
        LocalDate deliverBy = date(data.path("deliverBy").asText(null));
        if (deliverBy != null) option.put("deliverBy", deliverBy.toString());
        return option;
    }

    private static Map<String, Object> unavailable(OrderSpeed speed, String reason) {
        Map<String, Object> option = new LinkedHashMap<>();
        option.put("speed", speed.name());
        option.put("available", false);
        option.put("reason", reason);
        return option;
    }

    /** Only a well-formed date reaches the model, never other upstream text. */
    private static LocalDate date(String text) {
        if (text == null) return null;
        try { return LocalDate.parse(text); } catch (DateTimeParseException ex) { return null; }
    }
}
