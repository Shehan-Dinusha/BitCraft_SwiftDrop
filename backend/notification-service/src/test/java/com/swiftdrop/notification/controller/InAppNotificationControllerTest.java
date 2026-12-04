package com.swiftdrop.notification.controller;

import com.swiftdrop.notification.domain.entity.InAppNotification;
import com.swiftdrop.notification.service.InAppNotificationService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(InAppNotificationController.class)
class InAppNotificationControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private InAppNotificationService notificationService;

    @Test
    @DisplayName("GET /api/v1/notifications/me should return notifications scoped to X-User-Id")
    void testListMyNotifications_Success() throws Exception {
        UUID userId = UUID.randomUUID();
        InAppNotification n1 = InAppNotification.builder()
                .id(1L)
                .userId(userId)
                .title("Out for Delivery")
                .body("Parcel SD-001 is out for delivery")
                .trackingNumber("SD-001")
                .read(false)
                .createdAt(Instant.now())
                .build();

        when(notificationService.listNotifications(userId, List.of())).thenReturn(List.of(n1));

        mockMvc.perform(get("/api/v1/notifications/me")
                        .header("X-User-Id", userId.toString())
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data[0].id").value(1))
                .andExpect(jsonPath("$.data[0].title").value("Out for Delivery"))
                .andExpect(jsonPath("$.data[0].trackingNumber").value("SD-001"))
                .andExpect(jsonPath("$.data[0].read").value(false));

        verify(notificationService).listNotifications(userId, List.of());
    }

    @Test
    @DisplayName("GET /api/v1/notifications/me should return 401 when X-User-Id is missing or invalid")
    void testListMyNotifications_Unauthorized() throws Exception {
        mockMvc.perform(get("/api/v1/notifications/me")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("Missing or invalid X-User-Id authentication header"));

        mockMvc.perform(get("/api/v1/notifications/me")
                        .header("X-User-Id", "not-a-valid-uuid")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized());

        verify(notificationService, never()).listNotifications(any());
    }

    @Test
    @DisplayName("GET /api/v1/notifications/me/unread-count should return unread count for user")
    void testGetUnreadCount_Success() throws Exception {
        UUID userId = UUID.randomUUID();
        when(notificationService.getUnreadCount(userId, List.of())).thenReturn(4L);

        mockMvc.perform(get("/api/v1/notifications/me/unread-count")
                        .header("X-User-Id", userId.toString())
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data").value(4));

        verify(notificationService).getUnreadCount(userId, List.of());
    }

    @Test
    @DisplayName("PATCH /api/v1/notifications/me/{id}/read should mark notification read when owned by user")
    void testMarkAsRead_Success() throws Exception {
        UUID userId = UUID.randomUUID();
        Long notificationId = 10L;
        InAppNotification updated = InAppNotification.builder()
                .id(notificationId)
                .userId(userId)
                .title("Delivered")
                .body("Parcel delivered")
                .trackingNumber("SD-777")
                .read(true)
                .createdAt(Instant.now())
                .build();

        when(notificationService.markAsRead(notificationId, userId, List.of())).thenReturn(Optional.of(updated));

        mockMvc.perform(patch("/api/v1/notifications/me/{id}/read", notificationId)
                        .header("X-User-Id", userId.toString())
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.id").value(10))
                .andExpect(jsonPath("$.data.read").value(true));

        verify(notificationService).markAsRead(notificationId, userId, List.of());
    }

    @Test
    @DisplayName("PATCH /api/v1/notifications/me/{id}/read should return 404 when notification not found or owned by another user")
    void testMarkAsRead_NotFoundOrForbidden() throws Exception {
        UUID userId = UUID.randomUUID();
        Long notificationId = 99L;
        when(notificationService.markAsRead(notificationId, userId, List.of())).thenReturn(Optional.empty());

        mockMvc.perform(patch("/api/v1/notifications/me/{id}/read", notificationId)
                        .header("X-User-Id", userId.toString())
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.success").value(false));

        verify(notificationService).markAsRead(notificationId, userId, List.of());
    }

    @Test
    @DisplayName("POST /api/v1/notifications/me/read-all should mark all user alerts as read")
    void testMarkAllAsRead_Success() throws Exception {
        UUID userId = UUID.randomUUID();
        when(notificationService.markAllAsRead(userId, List.of())).thenReturn(7);

        mockMvc.perform(post("/api/v1/notifications/me/read-all")
                        .header("X-User-Id", userId.toString())
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data").value(7));

        verify(notificationService).markAllAsRead(userId, List.of());
    }

    @Test
    @DisplayName("Dispatchers also see their district's team inbox; merchants see their company's")
    void teamAudiencesFromGatewayHeaders() throws Exception {
        UUID dispatcherId = UUID.randomUUID();
        when(notificationService.listNotifications(dispatcherId, List.of("DISTRICT_OPS:KANDY"))).thenReturn(List.of());
        mockMvc.perform(get("/api/v1/notifications/me")
                        .header("X-User-Id", dispatcherId.toString())
                        .header("X-User-Role", "DISPATCHER")
                        .header("X-District-Id", "KANDY")
                        // The gateway sends an empty merchant header for non-merchants.
                        .header("X-Merchant-Id", ""))
                .andExpect(status().isOk());
        verify(notificationService).listNotifications(dispatcherId, List.of("DISTRICT_OPS:KANDY"));

        UUID merchantUser = UUID.randomUUID();
        UUID merchantId = UUID.randomUUID();
        when(notificationService.getUnreadCount(merchantUser, List.of("MERCHANT:" + merchantId))).thenReturn(2L);
        mockMvc.perform(get("/api/v1/notifications/me/unread-count")
                        .header("X-User-Id", merchantUser.toString())
                        .header("X-User-Role", "MERCHANT")
                        .header("X-Merchant-Id", merchantId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(2));
    }

    @Test
    @DisplayName("Customers and couriers see only their own notifications")
    void noTeamForCustomers() throws Exception {
        UUID courierId = UUID.randomUUID();
        when(notificationService.listNotifications(courierId, List.of())).thenReturn(List.of());
        mockMvc.perform(get("/api/v1/notifications/me")
                        .header("X-User-Id", courierId.toString())
                        .header("X-User-Role", "COURIER"))
                .andExpect(status().isOk());
        verify(notificationService).listNotifications(courierId, List.of());
    }
}
