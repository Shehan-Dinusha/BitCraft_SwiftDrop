package com.swiftdrop.webhook.controller;

import com.swiftdrop.contracts.dto.ApiResponse;
import com.swiftdrop.contracts.dto.PagedResult;
import com.swiftdrop.contracts.security.CallerContext;
import com.swiftdrop.webhook.domain.entity.WebhookDeliveryStatus;
import com.swiftdrop.webhook.dto.DeliveryDetailResponse;
import com.swiftdrop.webhook.dto.DeliveryHistoryResponse;
import com.swiftdrop.webhook.service.DeliveryQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Read-only delivery history. Replaying a failed delivery is {@link FailedDeliveryController}. */
@RestController
@RequestMapping("/api/v1/webhooks/deliveries")
@Tag(name = "Deliveries", description = "Every webhook delivery and its attempts (read only)")
@RequiredArgsConstructor
public class DeliveryController {

    private final DeliveryQueryService service;

    @GetMapping
    @Operation(summary = "List deliveries, newest first, one page at a time",
            description = "Every delivery in any state, replays included. A MERCHANT sees its own; a SYSTEM_ADMIN "
                    + "every merchant's. Other roles: 403. No payloads, target URLs or endpoint replies.")
    public ApiResponse<PagedResult<DeliveryHistoryResponse>> list(
            CallerContext caller,
            @RequestParam(required = false) @Parameter(description = "Only deliveries in this state")
            WebhookDeliveryStatus status,
            @RequestParam(required = false) @Parameter(description = "Only deliveries to this endpoint")
            UUID endpointId,
            @RequestParam(required = false) @Parameter(description = "Only deliveries about this order")
            UUID orderId,
            @RequestParam(defaultValue = "0") @Parameter(description = "Zero-based page") int page,
            @RequestParam(defaultValue = "" + DeliveryQueryService.DEFAULT_PAGE_SIZE)
            @Parameter(description = "Page size, 1 to " + DeliveryQueryService.MAX_PAGE_SIZE) int size) {
        return ApiResponse.success(service.list(caller, status, endpointId, orderId, page, size),
                "Deliveries retrieved");
    }

    @GetMapping("/{deliveryId}")
    @Operation(summary = "Get one delivery with its attempts",
            description = "Attempts are listed first attempt first. Another merchant's delivery returns 404, like "
                    + "an unknown ID.")
    public ApiResponse<DeliveryDetailResponse> get(
            @PathVariable @Parameter(description = "Delivery UUID") UUID deliveryId, CallerContext caller) {
        return ApiResponse.success(service.get(deliveryId, caller), "Delivery retrieved");
    }
}
