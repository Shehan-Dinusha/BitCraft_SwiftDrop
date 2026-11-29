package com.swiftdrop.webhook.controller;

import com.swiftdrop.contracts.dto.PagedResult;
import com.swiftdrop.contracts.enums.UserRole;
import com.swiftdrop.contracts.security.CallerContext;
import com.swiftdrop.contracts.security.ForbiddenException;
import com.swiftdrop.webhook.domain.entity.AttemptErrorClass;
import com.swiftdrop.webhook.domain.entity.WebhookDeliveryStatus;
import com.swiftdrop.webhook.dto.DeliveryDetailResponse;
import com.swiftdrop.webhook.dto.DeliveryHistoryResponse;
import com.swiftdrop.webhook.dto.WebhookDeliveryAttemptResponse;
import com.swiftdrop.webhook.exception.DeliveryNotFoundException;
import com.swiftdrop.webhook.service.DeliveryQueryService;
import com.swiftdrop.webhook.service.FailedDeliveryService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** HTTP layer of the delivery history: routes, parameters, caller identity and error statuses. */
@WebMvcTest({DeliveryController.class, FailedDeliveryController.class})
class DeliveryControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DeliveryQueryService service;

    @MockitoBean
    private FailedDeliveryService failedDeliveryService;

    private final UUID merchantId = UUID.randomUUID();
    private final UUID deliveryId = UUID.randomUUID();

    private MockHttpServletRequestBuilder asMerchant(MockHttpServletRequestBuilder request) {
        return request.header("X-User-Id", UUID.randomUUID().toString()).header("X-User-Role", "MERCHANT")
                .header("X-Merchant-Id", merchantId.toString());
    }

    private DeliveryHistoryResponse delivery() {
        return new DeliveryHistoryResponse(deliveryId, UUID.randomUUID(), UUID.randomUUID(), "parcel.status.changed",
                UUID.randomUUID(), "SD-AAAA-BBBB", WebhookDeliveryStatus.SUCCEEDED, 2, null, 200, null, null, null,
                Instant.now(), Instant.now(), Instant.now());
    }

    @Test
    @DisplayName("without gateway identity: 401, and the service is never called")
    void missingIdentityIsUnauthorized() throws Exception {
        mockMvc.perform(get("/api/v1/webhooks/deliveries")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/webhooks/deliveries/{id}", deliveryId)).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("the list passes filters, page and the caller to the service and returns the page envelope")
    void listPassesFiltersAndCaller() throws Exception {
        UUID endpointId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        when(service.list(any(), any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(PagedResult.of(List.of(delivery()), 1, 5, 6, 2));

        mockMvc.perform(asMerchant(get("/api/v1/webhooks/deliveries"))
                        .param("status", "SUCCEEDED").param("endpointId", endpointId.toString())
                        .param("orderId", orderId.toString()).param("page", "1").param("size", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].deliveryId").value(deliveryId.toString()))
                .andExpect(jsonPath("$.data.content[0].status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.data.content[0].targetUrl").doesNotExist())
                .andExpect(jsonPath("$.data.totalElements").value(6))
                .andExpect(jsonPath("$.data.hasPrevious").value(true));

        ArgumentCaptor<CallerContext> caller = ArgumentCaptor.forClass(CallerContext.class);
        verify(service).list(caller.capture(), eq(WebhookDeliveryStatus.SUCCEEDED), eq(endpointId), eq(orderId),
                eq(1), eq(5));
        assertThat(caller.getValue().role()).isEqualTo(UserRole.MERCHANT);
        assertThat(caller.getValue().merchantId()).isEqualTo(merchantId);
    }

    @Test
    @DisplayName("defaults: first page of 20, no filters")
    void listDefaults() throws Exception {
        when(service.list(any(), any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(PagedResult.of(List.of(), 0, 20, 0, 0));

        mockMvc.perform(asMerchant(get("/api/v1/webhooks/deliveries")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").isEmpty())
                .andExpect(jsonPath("$.data.hasNext").value(false));
        verify(service).list(any(), isNull(), isNull(), isNull(), eq(0), eq(20));
    }

    @Test
    @DisplayName("an unknown status or a malformed id is a 400 naming the parameter, not a 500")
    void malformedParametersAreBadRequests() throws Exception {
        mockMvc.perform(asMerchant(get("/api/v1/webhooks/deliveries")).param("status", "LOST"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Invalid value for parameter 'status'"));
        mockMvc.perform(asMerchant(get("/api/v1/webhooks/deliveries")).param("endpointId", "not-a-uuid"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(asMerchant(get("/api/v1/webhooks/deliveries/{id}", "not-a-uuid")))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("the detail returns the delivery with its attempts in order")
    void detailReturnsAttempts() throws Exception {
        var first = new WebhookDeliveryAttemptResponse(UUID.randomUUID(), null, merchantId, "parcel.status.changed",
                503, 1, false, AttemptErrorClass.HTTP_SERVER_ERROR, "Endpoint returned a server error (HTTP 503)", 40,
                Instant.now());
        var second = new WebhookDeliveryAttemptResponse(UUID.randomUUID(), null, merchantId, "parcel.status.changed",
                200, 2, true, null, null, 35, Instant.now());
        when(service.get(eq(deliveryId), any())).thenReturn(new DeliveryDetailResponse(delivery(), List.of(first, second)));

        mockMvc.perform(asMerchant(get("/api/v1/webhooks/deliveries/{id}", deliveryId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.delivery.deliveryId").value(deliveryId.toString()))
                .andExpect(jsonPath("$.data.attempts[0].attemptNumber").value(1))
                .andExpect(jsonPath("$.data.attempts[0].success").value(false))
                .andExpect(jsonPath("$.data.attempts[1].attemptNumber").value(2))
                .andExpect(jsonPath("$.data.attempts[1].success").value(true));
    }

    @Test
    @DisplayName("another merchant's or an unknown delivery is 404; a role without access is 403")
    void notFoundAndForbidden() throws Exception {
        when(service.get(eq(deliveryId), any())).thenThrow(new DeliveryNotFoundException("Delivery not found: " + deliveryId));
        mockMvc.perform(asMerchant(get("/api/v1/webhooks/deliveries/{id}", deliveryId)))
                .andExpect(status().isNotFound());

        when(service.list(any(), any(), any(), any(), anyInt(), anyInt()))
                .thenThrow(new ForbiddenException("Caller role is not permitted"));
        mockMvc.perform(get("/api/v1/webhooks/deliveries")
                        .header("X-User-Id", UUID.randomUUID().toString()).header("X-User-Role", "DISPATCHER"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("GET /deliveries/failed still reaches the failed-deliveries list, not the detail route")
    void failedListIsNotShadowedByTheDetailRoute() throws Exception {
        when(failedDeliveryService.list(any())).thenReturn(List.of());

        mockMvc.perform(asMerchant(get("/api/v1/webhooks/deliveries/failed")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Failed deliveries retrieved"));
        verify(failedDeliveryService).list(any());
        verifyNoInteractions(service);
    }
}
