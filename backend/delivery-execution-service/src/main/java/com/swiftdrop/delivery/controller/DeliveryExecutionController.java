package com.swiftdrop.delivery.controller;

import com.swiftdrop.contracts.dto.ApiResponse;
import com.swiftdrop.contracts.enums.DeliveryState;
import com.swiftdrop.contracts.security.CallerContext;
import com.swiftdrop.contracts.security.JwtHeaderConstants;
import com.swiftdrop.contracts.security.UnauthenticatedCallerException;
import com.swiftdrop.delivery.dto.DeliverySessionResponse;
import com.swiftdrop.delivery.dto.TransitionDeliveryRequest;
import com.swiftdrop.delivery.service.CourierStepService;
import com.swiftdrop.delivery.service.DeliveryExecutionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/deliveries")
@Tag(name = "DeliveryExecution", description = "Delivery execution and courier transitions")
public class DeliveryExecutionController {

    private final DeliveryExecutionService deliveryService;
    private final CourierStepService courierStepService;

    public DeliveryExecutionController(DeliveryExecutionService deliveryService, CourierStepService courierStepService) {
        this.deliveryService = deliveryService;
        this.courierStepService = courierStepService;
    }

    @GetMapping("/health")
    @Operation(summary = "Check delivery execution service health")
    public ApiResponse<String> health() {
        return ApiResponse.success("UP", "DeliveryExecutionController is ready");
    }

    @GetMapping("/me")
    @Operation(summary = "List deliveries assigned to the authenticated courier", description = "Returns today's deliveries and every unfinished one (or those for a given date within the last 7 days) assigned to the logged-in courier, ordered by assignment time.")
    public ApiResponse<List<DeliverySessionResponse>> getMyDeliveries(
            @RequestParam(required = false) String date,
            HttpServletRequest request) {
        CallerContext caller = resolveCaller(request);
        if (caller == null) {
            throw new UnauthenticatedCallerException("Caller context is required");
        }
        List<DeliverySessionResponse> response = deliveryService.getMyDeliveries(caller, date);
        return ApiResponse.success(response, "Courier deliveries retrieved");
    }

    @GetMapping("/finished")
    @Operation(summary = "Parcels of the dispatcher's district delivered or returned on a day",
            description = "Dispatchers only. Parcels picked up in or bound for the caller's district that were delivered, "
                    + "or returned to the sender, on the day (Sri Lanka time), newest first. Any past day; defaults to today.")
    public ApiResponse<List<DeliverySessionResponse>> getFinishedDeliveries(
            @RequestParam(required = false) String date,
            HttpServletRequest request) {
        CallerContext caller = resolveCaller(request);
        if (caller == null) {
            throw new UnauthenticatedCallerException("Caller context is required");
        }
        return ApiResponse.success(deliveryService.getFinishedInDistrict(caller, date), "Finished deliveries retrieved");
    }

    @GetMapping("/{deliveryId}")
    @Operation(summary = "Get delivery session by UUID")
    public ApiResponse<DeliverySessionResponse> getDeliveryById(
            @PathVariable UUID deliveryId,
            HttpServletRequest request) {
        CallerContext caller = resolveCaller(request);
        DeliverySessionResponse response = caller != null
                ? deliveryService.getDeliveryById(deliveryId, caller)
                : deliveryService.getDeliveryById(deliveryId);
        return ApiResponse.success(response, "Delivery session retrieved");
    }

    @GetMapping("/order/{orderId}")
    @Operation(summary = "Get delivery session by order UUID")
    public ApiResponse<DeliverySessionResponse> getDeliveryByOrderId(
            @PathVariable UUID orderId,
            HttpServletRequest request) {
        CallerContext caller = resolveCaller(request);
        DeliverySessionResponse response = caller != null
                ? deliveryService.getDeliveryByOrderId(orderId, caller)
                : deliveryService.getDeliveryByOrderId(orderId);
        return ApiResponse.success(response, "Delivery session retrieved");
    }

    @GetMapping("/tracking/{trackingNumber}")
    @Operation(summary = "Get delivery session by tracking number")
    public ApiResponse<DeliverySessionResponse> getDeliveryByTrackingNumber(
            @PathVariable String trackingNumber,
            HttpServletRequest request) {
        CallerContext caller = resolveCaller(request);
        DeliverySessionResponse response = caller != null
                ? deliveryService.getDeliveryByTrackingNumber(trackingNumber, caller)
                : deliveryService.getDeliveryByTrackingNumber(trackingNumber);
        return ApiResponse.success(response, "Delivery session retrieved");
    }

    @GetMapping("/courier/{courierId}")
    @Operation(summary = "List delivery sessions for a courier with optional state filter")
    public ApiResponse<List<DeliverySessionResponse>> getDeliveriesByCourier(
            @PathVariable UUID courierId,
            @RequestParam(required = false) DeliveryState state,
            HttpServletRequest request) {
        CallerContext caller = resolveCaller(request);
        List<DeliverySessionResponse> response = caller != null
                ? deliveryService.getDeliveriesByCourier(courierId, state, caller)
                : deliveryService.getDeliveriesByCourier(courierId, state);
        return ApiResponse.success(response, "Courier deliveries retrieved");
    }

    @PostMapping("/{deliveryId}/transition")
    @Operation(summary = "Transition delivery lifecycle state", description = "PICKED_UP must confirm the delivery fee in cashCollected; a missing or different amount "
            + "answers 409 with the amount to collect.")
    public ApiResponse<DeliverySessionResponse> transition(
            @PathVariable UUID deliveryId,
            @Valid @RequestBody TransitionDeliveryRequest request,
            HttpServletRequest httpRequest) {
        // The cash taken with a step needs a verified caller, so there is no anonymous path here.
        var session = courierStepService.step(deliveryId, request, CallerContext.from(httpRequest::getHeader));
        return ApiResponse.success(DeliverySessionResponse.fromEntity(session), "Delivery transitioned to " + session.getCurrentState());
    }

    private CallerContext resolveCaller(HttpServletRequest request) {
        if (request == null || request.getHeader(JwtHeaderConstants.X_USER_ID) == null) {
            return null;
        }
        return CallerContext.from(request::getHeader);
    }
}
