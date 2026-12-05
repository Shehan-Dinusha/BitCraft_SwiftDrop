package com.swiftdrop.delivery.domain.repository;

import com.swiftdrop.contracts.enums.DeliveryState;
import com.swiftdrop.delivery.domain.entity.DeliverySession;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DeliverySessionRepository extends JpaRepository<DeliverySession, Long> {

    Optional<DeliverySession> findByDeliveryId(UUID deliveryId);

    Optional<DeliverySession> findByOrderId(UUID orderId);

    Optional<DeliverySession> findByTrackingNumber(String trackingNumber);

    List<DeliverySession> findByCourierId(UUID courierId);

    List<DeliverySession> findByCourierIdAndCurrentState(UUID courierId, DeliveryState currentState);

    List<DeliverySession> findByCourierIdOrderByCreatedAtAsc(UUID courierId);

    @org.springframework.data.jpa.repository.Query("SELECT s FROM DeliverySession s WHERE s.courierId = :courierId AND ((s.createdAt >= :startOfDay AND s.createdAt < :endOfDay) OR (s.updatedAt >= :startOfDay AND s.updatedAt < :endOfDay)) ORDER BY s.createdAt ASC")
    List<DeliverySession> findByCourierIdAndDateRange(
            @org.springframework.data.repository.query.Param("courierId") UUID courierId,
            @org.springframework.data.repository.query.Param("startOfDay") java.time.Instant startOfDay,
            @org.springframework.data.repository.query.Param("endOfDay") java.time.Instant endOfDay);

    /**
     * Parcels picked up in or bound for the district that were delivered, or returned to the sender, in the
     * period: the dispatcher's record of finished work, newest first.
     */
    @org.springframework.data.jpa.repository.Query("SELECT s FROM DeliverySession s WHERE (s.pickupDistrict = :district OR s.deliveryDistrict = :district) AND ((s.currentState = com.swiftdrop.contracts.enums.DeliveryState.DELIVERED AND s.deliveredAt >= :from AND s.deliveredAt < :to) OR (s.currentState = com.swiftdrop.contracts.enums.DeliveryState.RETURNED AND s.returnedAt >= :from AND s.returnedAt < :to)) ORDER BY COALESCE(s.deliveredAt, s.returnedAt) DESC")
    List<DeliverySession> findFinishedInDistrict(
            @org.springframework.data.repository.query.Param("district") com.swiftdrop.contracts.enums.SriLankanDistrict district,
            @org.springframework.data.repository.query.Param("from") java.time.Instant from,
            @org.springframework.data.repository.query.Param("to") java.time.Instant to);

    /** Today's deliveries plus every unfinished one, so a job assigned on an earlier day is not lost. */
    @org.springframework.data.jpa.repository.Query("SELECT s FROM DeliverySession s WHERE s.courierId = :courierId AND (s.currentState NOT IN (com.swiftdrop.contracts.enums.DeliveryState.DELIVERED, com.swiftdrop.contracts.enums.DeliveryState.RETURNED, com.swiftdrop.contracts.enums.DeliveryState.FAILED, com.swiftdrop.contracts.enums.DeliveryState.CANCELLED) OR (s.createdAt >= :startOfDay AND s.createdAt < :endOfDay) OR (s.updatedAt >= :startOfDay AND s.updatedAt < :endOfDay)) ORDER BY s.createdAt ASC")
    List<DeliverySession> findTodayAndOpenByCourierId(
            @org.springframework.data.repository.query.Param("courierId") UUID courierId,
            @org.springframework.data.repository.query.Param("startOfDay") java.time.Instant startOfDay,
            @org.springframework.data.repository.query.Param("endOfDay") java.time.Instant endOfDay);

    /** Cross-district parcels this courier handed in at their hub in the period. */
    List<DeliverySession> findByFirstMileCourierIdAndHandedInAtGreaterThanEqualAndHandedInAtLessThanOrderByHandedInAtAsc(
            UUID courierId, java.time.Instant from, java.time.Instant to);

    List<DeliverySession> findByCourierIdAndMerchantIdAndCurrentStateOrderByCreatedAtAsc(
            UUID courierId, UUID merchantId, DeliveryState currentState);

    Page<DeliverySession> findByCurrentState(DeliveryState currentState, Pageable pageable);
}
