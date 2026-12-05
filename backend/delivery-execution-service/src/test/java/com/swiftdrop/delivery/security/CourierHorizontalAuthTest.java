package com.swiftdrop.delivery.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftdrop.contracts.enums.DeliveryState;
import com.swiftdrop.contracts.enums.UserRole;
import com.swiftdrop.contracts.security.ForbiddenException;
import com.swiftdrop.contracts.security.JwtHeaderConstants;
import com.swiftdrop.delivery.controller.DeliveryExecutionController;
import com.swiftdrop.delivery.controller.ProofOfDeliveryController;
import com.swiftdrop.delivery.dto.ProofOfDeliveryUploadRequest;
import com.swiftdrop.delivery.dto.TransitionDeliveryRequest;
import com.swiftdrop.delivery.domain.entity.DeliverySession;
import com.swiftdrop.delivery.exception.GlobalExceptionHandler;
import com.swiftdrop.delivery.service.CourierStepService;
import com.swiftdrop.delivery.service.DeliveryExecutionService;
import com.swiftdrop.delivery.service.ProofOfDeliveryStorageService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {DeliveryExecutionController.class, ProofOfDeliveryController.class})
@Import(GlobalExceptionHandler.class)
class CourierHorizontalAuthTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private DeliveryExecutionService deliveryService;

    @MockitoBean
    private CourierStepService courierStepService;

    @MockitoBean
    private ProofOfDeliveryStorageService storageService;

    @Test
    @DisplayName("Courier A reading Courier B delivery session returns 403 Forbidden")
    void testCourierACannotReadCourierBDelivery() throws Exception {
        UUID deliveryId = UUID.randomUUID();
        UUID courierA = UUID.randomUUID();

        when(deliveryService.getDeliveryById(eq(deliveryId), any()))
                .thenThrow(new ForbiddenException("Courier does not own this delivery session"));

        mockMvc.perform(get("/api/v1/deliveries/" + deliveryId)
                        .header(JwtHeaderConstants.X_USER_ID, courierA.toString())
                        .header(JwtHeaderConstants.X_USER_ROLE, UserRole.COURIER.name()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("Forbidden"))
                .andExpect(jsonPath("$.message").value("Courier does not own this delivery session"));
    }

    @Test
    @DisplayName("Courier A transitioning Courier B delivery returns 403 Forbidden")
    void testCourierACannotTransitionCourierBDelivery() throws Exception {
        UUID deliveryId = UUID.randomUUID();
        UUID courierA = UUID.randomUUID();

        when(courierStepService.step(eq(deliveryId), any(TransitionDeliveryRequest.class), any()))
                .thenThrow(new ForbiddenException("Courier does not own this delivery session"));

        TransitionDeliveryRequest request = new TransitionDeliveryRequest(
                DeliveryState.PICKED_UP,
                "Picked up parcel",
                null,
                "COURIER"
        );

        mockMvc.perform(post("/api/v1/deliveries/" + deliveryId + "/transition")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(JwtHeaderConstants.X_USER_ID, courierA.toString())
                        .header(JwtHeaderConstants.X_USER_ROLE, UserRole.COURIER.name())
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("Forbidden"))
                .andExpect(jsonPath("$.message").value("Courier does not own this delivery session"));
    }

    @Test
    @DisplayName("Courier A uploading POD for Courier B delivery returns 403 Forbidden")
    void testCourierACannotUploadPodForCourierBDelivery() throws Exception {
        UUID deliveryId = UUID.randomUUID();
        UUID courierA = UUID.randomUUID();

        doThrow(new ForbiddenException("Courier does not own this delivery session"))
                .when(deliveryService).assertCanAccess(eq(deliveryId), any());

        ProofOfDeliveryUploadRequest request = new ProofOfDeliveryUploadRequest(
                "https://storage.swiftdrop.lk/pod/photo.jpg",
                "signature-base64"
        );

        mockMvc.perform(post("/api/v1/deliveries/" + deliveryId + "/proof-of-delivery")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(JwtHeaderConstants.X_USER_ID, courierA.toString())
                        .header(JwtHeaderConstants.X_USER_ROLE, UserRole.COURIER.name())
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("Forbidden"));
    }

    @Test
    @DisplayName("Courier A reading POD for Courier B delivery returns 403 Forbidden")
    void testCourierACannotReadPodForCourierBDelivery() throws Exception {
        UUID deliveryId = UUID.randomUUID();
        UUID courierA = UUID.randomUUID();

        doThrow(new ForbiddenException("Courier does not own this delivery session"))
                .when(deliveryService).assertCanAccess(eq(deliveryId), any());

        mockMvc.perform(get("/api/v1/deliveries/" + deliveryId + "/proof-of-delivery")
                        .header(JwtHeaderConstants.X_USER_ID, courierA.toString())
                        .header(JwtHeaderConstants.X_USER_ROLE, UserRole.COURIER.name()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("Forbidden"));
    }

    @Test
    @DisplayName("Courier A reading the POD photo of Courier B's delivery returns 403 Forbidden")
    void testCourierACannotReadPodPhotoForCourierBDelivery() throws Exception {
        UUID deliveryId = UUID.randomUUID();
        UUID courierA = UUID.randomUUID();

        doThrow(new ForbiddenException("Courier does not own this delivery resource"))
                .when(deliveryService).assertCanAccess(eq(deliveryId), any());

        mockMvc.perform(get("/api/v1/deliveries/" + deliveryId + "/proof-of-delivery/photo")
                        .header(JwtHeaderConstants.X_USER_ID, courierA.toString())
                        .header(JwtHeaderConstants.X_USER_ROLE, UserRole.COURIER.name()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));
        org.mockito.Mockito.verifyNoInteractions(storageService);
    }

    @Test
    @DisplayName("POD photo without a signed-in caller returns 401")
    void testPodPhotoRequiresCaller() throws Exception {
        mockMvc.perform(get("/api/v1/deliveries/" + UUID.randomUUID() + "/proof-of-delivery/photo"))
                .andExpect(status().isUnauthorized());
        org.mockito.Mockito.verifyNoInteractions(storageService);
    }

    @Test
    @DisplayName("The courier on the delivery gets the POD photo as a private, uncached image")
    void testCourierCanReadOwnPodPhoto() throws Exception {
        UUID deliveryId = UUID.randomUUID();
        UUID courier = UUID.randomUUID();
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
        when(storageService.loadPhoto(eq(deliveryId), any()))
                .thenReturn(new ProofOfDeliveryStorageService.PodPhoto(jpeg, "image/jpeg"));

        mockMvc.perform(get("/api/v1/deliveries/" + deliveryId + "/proof-of-delivery/photo")
                        .header(JwtHeaderConstants.X_USER_ID, courier.toString())
                        .header(JwtHeaderConstants.X_USER_ROLE, UserRole.COURIER.name()))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .contentType(MediaType.IMAGE_JPEG))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().bytes(jpeg))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Cache-Control", org.hamcrest.Matchers.containsString("private")));
    }

    @Test
    @DisplayName("A missing POD photo returns 404 with the reason")
    void testMissingPodPhotoReturns404() throws Exception {
        UUID deliveryId = UUID.randomUUID();
        when(storageService.loadPhoto(eq(deliveryId), any()))
                .thenThrow(new com.swiftdrop.delivery.exception.PhotoNotAvailableException("The photo is no longer available"));

        mockMvc.perform(get("/api/v1/deliveries/" + deliveryId + "/proof-of-delivery/photo")
                        .header(JwtHeaderConstants.X_USER_ID, UUID.randomUUID().toString())
                        .header(JwtHeaderConstants.X_USER_ROLE, UserRole.DISPATCHER.name())
                        .header(JwtHeaderConstants.X_DISTRICT_ID, "COLOMBO"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("The photo is no longer available"));
    }

    @Test
    @DisplayName("Courier B transitioning own delivery succeeds with 200 OK")
    void testCourierBCanTransitionOwnDelivery() throws Exception {
        UUID deliveryId = UUID.randomUUID();
        UUID courierB = UUID.randomUUID();

        DeliverySession session = new DeliverySession();
        session.setDeliveryId(deliveryId);
        session.setCourierId(courierB);
        session.setCurrentState(DeliveryState.PICKED_UP);

        when(courierStepService.step(eq(deliveryId), any(TransitionDeliveryRequest.class), any()))
                .thenReturn(session);

        TransitionDeliveryRequest request = new TransitionDeliveryRequest(
                DeliveryState.PICKED_UP,
                "Picked up parcel",
                null,
                "COURIER"
        );

        mockMvc.perform(post("/api/v1/deliveries/" + deliveryId + "/transition")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(JwtHeaderConstants.X_USER_ID, courierB.toString())
                        .header(JwtHeaderConstants.X_USER_ROLE, UserRole.COURIER.name())
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.currentState").value("PICKED_UP"));
    }
}

