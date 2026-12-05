package com.swiftdrop.delivery.service;

import static org.mockito.Mockito.doReturn;
import com.swiftdrop.delivery.statemachine.states.OutForDeliveryState;
import com.swiftdrop.contracts.enums.DeliveryState;
import com.swiftdrop.contracts.enums.SriLankanDistrict;
import com.swiftdrop.contracts.enums.UserRole;
import com.swiftdrop.contracts.security.CallerContext;
import com.swiftdrop.contracts.security.ForbiddenException;
import com.swiftdrop.contracts.events.dispatch.CourierAssignedEvent;
import com.swiftdrop.delivery.domain.entity.DeliverySession;
import com.swiftdrop.delivery.domain.repository.DeliverySessionRepository;
import com.swiftdrop.delivery.dto.TransitionDeliveryRequest;
import com.swiftdrop.delivery.exception.InvalidStateTransitionException;
import com.swiftdrop.delivery.messaging.publisher.DeliveryEventPublisher;
import com.swiftdrop.delivery.statemachine.DeliveryStateMachine;
import com.swiftdrop.delivery.statemachine.actions.AuditTransitionAction;
import com.swiftdrop.delivery.statemachine.actions.PublishStateTransitionAction;
import com.swiftdrop.delivery.statemachine.guards.ProofOfDeliveryGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DeliveryExecutionServiceTest {

    @Mock
    private DeliverySessionRepository deliverySessionRepository;


    @Spy
    private DeliveryStateMachine stateMachine = new DeliveryStateMachine();

    @Mock
    private ProofOfDeliveryGuard proofOfDeliveryGuard;

    @Mock
    private AuditTransitionAction auditTransitionAction;

    @Mock
    private PublishStateTransitionAction publishStateTransitionAction;

    @Mock
    private DeliveryEventPublisher eventPublisher;

    @InjectMocks
    private DeliveryExecutionService deliveryService;

    private UUID deliveryId;
    private UUID orderId;
    private UUID courierId;

    @BeforeEach
    void setUp() {
        deliveryId = UUID.randomUUID();
        orderId = UUID.randomUUID();
        courierId = UUID.randomUUID();
    }

    @Test
    @DisplayName("handleCourierAssigned: transitions delivery to ASSIGNED and triggers events")
    void testHandleCourierAssigned() {
        CourierAssignedEvent event = new CourierAssignedEvent(
                UUID.randomUUID(),
                UUID.randomUUID(),
                orderId,
                courierId,
                "Sunil Perera",
                25,
                Instant.now(),
                Instant.now()
        );

        when(deliverySessionRepository.findByOrderId(orderId)).thenReturn(Optional.empty());
        when(deliverySessionRepository.save(any(DeliverySession.class))).thenAnswer(inv -> inv.getArgument(0));

        DeliverySession session = deliveryService.handleCourierAssigned(event);

        assertThat(session.getCurrentState()).isEqualTo(DeliveryState.ASSIGNED);
        assertThat(session.getCourierId()).isEqualTo(courierId);
        assertThat(session.getCourierName()).isEqualTo("Sunil Perera");

        verify(auditTransitionAction).execute(any(), eq(orderId), eq(DeliveryState.CREATED),
                eq(DeliveryState.ASSIGNED), any(), any(), any());
        verify(publishStateTransitionAction).execute(any(), eq(orderId), any(), eq(courierId),
                any(), eq(DeliveryState.CREATED), eq(DeliveryState.ASSIGNED), any(), any(), any(), any(),
                eq(event.correlationId()));
    }

    @Test
    @DisplayName("Courier assigned: keeps the real tracking number, customer and districts from the event")
    void testHandleCourierAssigned_KeepsOrderDetailsFromEvent() {
        UUID customerId = UUID.randomUUID();
        CourierAssignedEvent event = new CourierAssignedEvent(
                UUID.randomUUID(), UUID.randomUUID(), orderId, courierId, "Sunil Perera", 25,
                Instant.now(), Instant.now(), "SD-7K2P-Q9XM", null, customerId,
                SriLankanDistrict.KANDY, SriLankanDistrict.COLOMBO);

        when(deliverySessionRepository.findByOrderId(orderId)).thenReturn(Optional.empty());
        when(deliverySessionRepository.save(any(DeliverySession.class))).thenAnswer(inv -> inv.getArgument(0));

        DeliverySession session = deliveryService.handleCourierAssigned(event);

        assertThat(session.getTrackingNumber()).isEqualTo("SD-7K2P-Q9XM");
        assertThat(session.getCustomerId()).isEqualTo(customerId);
        assertThat(session.getPickupDistrict()).isEqualTo(SriLankanDistrict.KANDY);
        assertThat(session.getDeliveryDistrict()).isEqualTo(SriLankanDistrict.COLOMBO);
        verify(publishStateTransitionAction).execute(any(), eq(orderId), eq("SD-7K2P-Q9XM"), eq(courierId),
                eq(customerId), eq(DeliveryState.CREATED), eq(DeliveryState.ASSIGNED), any(),
                eq(SriLankanDistrict.KANDY), eq(SriLankanDistrict.COLOMBO), any(), eq(event.correlationId()));
    }

    @Test
    @DisplayName("transition to DELIVERED: throws InvalidStateTransitionException if PoD not verified")
    void testTransitionToDelivered_PoDNotVerified_ThrowsException() {
        DeliverySession session = new DeliverySession();
        session.setDeliveryId(deliveryId);
        session.setOrderId(orderId);
        session.setCurrentState(DeliveryState.OUT_FOR_DELIVERY);

        when(deliverySessionRepository.findByDeliveryId(deliveryId)).thenReturn(Optional.of(session));
        when(proofOfDeliveryGuard.isSatisfied(deliveryId, null)).thenReturn(false);
        doReturn(new OutForDeliveryState(proofOfDeliveryGuard))
                .when(stateMachine).getHandler(DeliveryState.OUT_FOR_DELIVERY);

        TransitionDeliveryRequest request = new TransitionDeliveryRequest(
                DeliveryState.DELIVERED,
                "Handed over to customer",
                null,
                "COURIER"
        );

        assertThatThrownBy(() -> deliveryService.transition(deliveryId, request))
                .isInstanceOf(InvalidStateTransitionException.class)
                .hasMessageContaining("Proof of delivery must be verified");
    }

    @Test
    @DisplayName("transition to DELIVERED: succeeds when PoD is verified")
    void testTransitionToDelivered_PoDVerified_Success() {
        DeliverySession session = new DeliverySession();
        session.setDeliveryId(deliveryId);
        session.setOrderId(orderId);
        session.setCurrentState(DeliveryState.OUT_FOR_DELIVERY);
        session.setPickupDistrict(SriLankanDistrict.COLOMBO);
        session.setDeliveryDistrict(SriLankanDistrict.COLOMBO);
        session.setTrackingNumber("SD-COL-12345");

        when(deliverySessionRepository.findByDeliveryId(deliveryId)).thenReturn(Optional.of(session));
        when(proofOfDeliveryGuard.isSatisfied(deliveryId, null)).thenReturn(true);
        when(deliverySessionRepository.save(any(DeliverySession.class))).thenAnswer(inv -> inv.getArgument(0));
        // The default test state machine has no guard and therefore rejects DELIVERED (fail closed).
        doReturn(new OutForDeliveryState(proofOfDeliveryGuard))
                .when(stateMachine).getHandler(DeliveryState.OUT_FOR_DELIVERY);

        TransitionDeliveryRequest request = new TransitionDeliveryRequest(
                DeliveryState.DELIVERED,
                "Handed over with photo & signature",
                null,
                "COURIER"
        );

        DeliverySession result = deliveryService.transition(deliveryId, request);

        assertThat(result.getCurrentState()).isEqualTo(DeliveryState.DELIVERED);
        assertThat(result.getStatus()).isEqualTo("COMPLETED");
        assertThat(result.getDeliveredAt()).isNotNull();

        verify(publishStateTransitionAction).execute(eq(deliveryId), eq(orderId), eq("SD-COL-12345"),
                any(), any(), eq(DeliveryState.OUT_FOR_DELIVERY), eq(DeliveryState.DELIVERED), any(), any(), any(), any());
    }

    @Test
    @DisplayName("getDeliveryById with caller: Courier A reading Courier B throws ForbiddenException")
    void testGetDeliveryByIdForbiddenForOtherCourier() {
        UUID courierB = UUID.randomUUID();
        DeliverySession session = new DeliverySession();
        session.setDeliveryId(deliveryId);
        session.setCourierId(courierB);

        when(deliverySessionRepository.findByDeliveryId(deliveryId)).thenReturn(Optional.of(session));

        UUID courierA = UUID.randomUUID();
        CallerContext caller = new CallerContext(courierA, UserRole.COURIER, null, SriLankanDistrict.COLOMBO);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> deliveryService.getDeliveryById(deliveryId, caller))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    @DisplayName("getDeliveryById with caller: Courier A reading own delivery succeeds")
    void testGetDeliveryByIdAllowedForOwnerCourier() {
        DeliverySession session = new DeliverySession();
        session.setDeliveryId(deliveryId);
        session.setCourierId(courierId);
        session.setOrderId(orderId);
        session.setTrackingNumber("SD-COL-12345");

        when(deliverySessionRepository.findByDeliveryId(deliveryId)).thenReturn(Optional.of(session));

        CallerContext caller = new CallerContext(courierId, UserRole.COURIER, null, SriLankanDistrict.COLOMBO);

        var response = deliveryService.getDeliveryById(deliveryId, caller);
        assertThat(response).isNotNull();
        assertThat(response.deliveryId()).isEqualTo(deliveryId);
    }

    @Test
    @DisplayName("transition with caller: Courier A updating Courier B throws ForbiddenException")
    void testTransitionForbiddenForOtherCourier() {
        UUID courierB = UUID.randomUUID();
        DeliverySession session = new DeliverySession();
        session.setDeliveryId(deliveryId);
        session.setCourierId(courierB);
        session.setCurrentState(DeliveryState.ASSIGNED);

        when(deliverySessionRepository.findByDeliveryId(deliveryId)).thenReturn(Optional.of(session));

        UUID courierA = UUID.randomUUID();
        CallerContext caller = new CallerContext(courierA, UserRole.COURIER, null, SriLankanDistrict.COLOMBO);

        TransitionDeliveryRequest request = new TransitionDeliveryRequest(
                DeliveryState.PICKED_UP,
                "Picked up parcel",
                null,
                "COURIER"
        );

        assertThatThrownBy(() -> deliveryService.transition(deliveryId, request, caller))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    @DisplayName("getMyDeliveries returns courier's deliveries for today")
    void testGetMyDeliveriesSuccess() {
        DeliverySession session = new DeliverySession();
        session.setDeliveryId(deliveryId);
        session.setCourierId(courierId);
        session.setTrackingNumber("SD-COL-112233");
        session.setCurrentState(DeliveryState.ASSIGNED);

        when(deliverySessionRepository.findTodayAndOpenByCourierId(eq(courierId), any(), any()))
                .thenReturn(List.of(session));

        CallerContext caller = new CallerContext(courierId, UserRole.COURIER, null, SriLankanDistrict.COLOMBO);

        var list = deliveryService.getMyDeliveries(caller, "today");
        assertThat(list).hasSize(1);
        assertThat(list.get(0).deliveryId()).isEqualTo(deliveryId);
        assertThat(list.get(0).courierId()).isEqualTo(courierId);
    }

    @Test
    @DisplayName("A dispatcher lists their own district's finished deliveries for a day, any past day")
    void finishedInDistrictForDispatcher() {
        CallerContext dispatcher = new CallerContext(UUID.randomUUID(), UserRole.DISPATCHER, null, SriLankanDistrict.GAMPAHA);
        java.time.LocalDate monthAgo = com.swiftdrop.delivery.security.CourierHistoryWindow.today().minusDays(30);
        DeliverySession session = new DeliverySession();
        session.setDeliveryId(deliveryId);
        session.setTrackingNumber("SD-EV48-3JLW");
        session.setCurrentState(DeliveryState.DELIVERED);
        java.time.Instant from = monthAgo.atStartOfDay(com.swiftdrop.delivery.security.CourierHistoryWindow.ZONE).toInstant();
        when(deliverySessionRepository.findFinishedInDistrict(SriLankanDistrict.GAMPAHA, from,
                from.plus(java.time.Duration.ofDays(1)))).thenReturn(List.of(session));

        assertThat(deliveryService.getFinishedInDistrict(dispatcher, monthAgo.toString()))
                .extracting(r -> r.trackingNumber()).containsExactly("SD-EV48-3JLW");
    }

    @Test
    @DisplayName("Only a dispatcher with a district lists finished deliveries; a future day is refused")
    void finishedInDistrictRules() {
        CallerContext courier = new CallerContext(courierId, UserRole.COURIER, null, SriLankanDistrict.COLOMBO);
        CallerContext admin = new CallerContext(UUID.randomUUID(), UserRole.SYSTEM_ADMIN, null, null);
        CallerContext dispatcher = new CallerContext(UUID.randomUUID(), UserRole.DISPATCHER, null, SriLankanDistrict.COLOMBO);
        String tomorrow = com.swiftdrop.delivery.security.CourierHistoryWindow.today().plusDays(1).toString();

        assertThatThrownBy(() -> deliveryService.getFinishedInDistrict(courier, null)).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> deliveryService.getFinishedInDistrict(admin, null)).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> deliveryService.getFinishedInDistrict(dispatcher, tomorrow))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> deliveryService.getFinishedInDistrict(dispatcher, "05/12/2026"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("getMyDeliveries with invalid date format throws IllegalArgumentException")
    void testGetMyDeliveriesInvalidDateFormat() {
        CallerContext caller = new CallerContext(courierId, UserRole.COURIER, null, SriLankanDistrict.COLOMBO);

        assertThatThrownBy(() -> deliveryService.getMyDeliveries(caller, "not-a-valid-date"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid date format");
    }

    @Test
    @DisplayName("getMyDeliveries lists a day within the last 7 days")
    void testGetMyDeliveriesPastDayInWindow() {
        CallerContext caller = new CallerContext(courierId, UserRole.COURIER, null, SriLankanDistrict.COLOMBO);
        java.time.LocalDate sixDaysAgo = com.swiftdrop.delivery.security.CourierHistoryWindow.today().minusDays(6);
        when(deliverySessionRepository.findByCourierIdAndDateRange(eq(courierId), any(), any()))
                .thenReturn(List.of());

        assertThat(deliveryService.getMyDeliveries(caller, sixDaysAgo.toString())).isEmpty();
    }

    @Test
    @DisplayName("getMyDeliveries refuses days older than 7 days, future days and 'all'")
    void testGetMyDeliveriesOutsideWindow() {
        CallerContext caller = new CallerContext(courierId, UserRole.COURIER, null, SriLankanDistrict.COLOMBO);
        java.time.LocalDate today = com.swiftdrop.delivery.security.CourierHistoryWindow.today();

        assertThatThrownBy(() -> deliveryService.getMyDeliveries(caller, today.minusDays(7).toString()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("last 7 days");
        assertThatThrownBy(() -> deliveryService.getMyDeliveries(caller, today.plusDays(1).toString()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("last 7 days");
        assertThatThrownBy(() -> deliveryService.getMyDeliveries(caller, "all"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("getMyDeliveries without caller throws UnauthenticatedCallerException")
    void testGetMyDeliveriesNullCaller() {
        assertThatThrownBy(() -> deliveryService.getMyDeliveries((CallerContext) null, "today"))
                .isInstanceOf(com.swiftdrop.contracts.security.UnauthenticatedCallerException.class);
    }
}
