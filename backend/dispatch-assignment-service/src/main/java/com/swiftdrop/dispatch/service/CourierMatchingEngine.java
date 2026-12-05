package com.swiftdrop.dispatch.service;

import com.swiftdrop.contracts.enums.OrderSpeed;
import com.swiftdrop.contracts.events.order.OrderCreatedEvent;
import com.swiftdrop.dispatch.client.MerchantNameClient;
import com.swiftdrop.dispatch.domain.entity.DispatchAssignment;
import com.swiftdrop.dispatch.domain.enums.AssignmentStatus;
import com.swiftdrop.dispatch.domain.repository.DispatchAssignmentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

/**
 * Registers newly created orders in the dispatcher's unassigned queue.
 *
 * <p>Allocation is dispatcher-driven: an {@code order.created} event never assigns
 * a courier, even when couriers are available. The order stays UNASSIGNED until a
 * dispatcher confirms a courier through the explicit assignment operation, using
 * the courier suggestions to help decide.</p>
 */
@Service
public class CourierMatchingEngine {

    private static final Logger log = LoggerFactory.getLogger(CourierMatchingEngine.class);

    private final DispatchAssignmentRepository assignmentRepository;
    private final MerchantNameClient merchantNames;

    public CourierMatchingEngine(DispatchAssignmentRepository assignmentRepository) {
        this(assignmentRepository, null);
    }

    @Autowired
    public CourierMatchingEngine(DispatchAssignmentRepository assignmentRepository, MerchantNameClient merchantNames) {
        this.assignmentRepository = assignmentRepository;
        this.merchantNames = merchantNames;
    }

    /**
     * Creates the UNASSIGNED dispatch record for an order. Redelivered or
     * duplicate events for an order that is already registered are ignored, so one
     * order always has exactly one dispatch record.
     */
    @Transactional
    public DispatchAssignment processOrderCreated(OrderCreatedEvent event) {
        log.info("Registering order {} for dispatcher allocation, pickup district: {}",
                event.orderId(), event.pickupDistrict());

        Optional<DispatchAssignment> existing = assignmentRepository.findByOrderId(event.orderId());
        if (existing.isPresent()) {
            log.info("Ignoring duplicate order.created event for existing assignment: {}", event.orderId());
            return existing.get();
        }

        DispatchAssignment assignment = new DispatchAssignment();
        assignment.setAssignmentId(UUID.randomUUID());
        assignment.setOrderId(event.orderId());
        assignment.setMerchantId(event.merchantId());
        assignment.setTrackingNumber(event.trackingNumber());
        assignment.setPickupDistrict(event.pickupDistrict());
        assignment.setDeliveryDistrict(event.deliveryDistrict());
        assignment.setOrderSpeed(event.speed() != null ? event.speed() : OrderSpeed.STANDARD);
        assignment.setEstimatedPickupMinutes(pickupMinutes(event.speed()));
        assignment.setParcel(event.lengthCm(), event.widthCm(), event.heightCm(), event.actualWeightKg());
        assignment.setStatus(AssignmentStatus.UNASSIGNED);
        assignment.setRetryCount(0);
        assignment.setLastOrderCreatedEventId(event.eventId());
        // From dev (#75): kept so every later dispatcher (re)assignment can tell
        // delivery-execution which customer to notify.
        assignment.setCustomerId(event.customerId());
        if (assignment.isMerchantOrder()) {
            assignment.setMerchantName(shopName(event.merchantId()));
        }

        return assignmentRepository.save(assignment);
    }

    /**
     * The shop's name, so the dispatcher sees it from booking on (it was set only when the shop pressed Ready):
     * from the shop's other parcels, or else asked once from the merchant service, which also names the shop's
     * earlier unnamed parcels. Null when neither knows; Ready still sets it.
     */
    private String shopName(UUID merchantId) {
        Optional<String> known = assignmentRepository.findLatestMerchantName(merchantId);
        if (known.isPresent() || merchantNames == null) {
            return known.orElse(null);
        }
        Optional<String> asked = merchantNames.name(merchantId);
        asked.ifPresent(name -> {
            int named = assignmentRepository.nameUnnamedParcels(merchantId, name);
            if (named > 0) {
                log.info("Named {} earlier parcels of merchant {}", named, merchantId);
            }
        });
        return asked.orElse(null);
    }

    static int pickupMinutes(OrderSpeed speed) {
        if (speed == null) return 30;
        return switch (speed) {
            case EXPRESS -> 15;
            case SAME_DAY -> 20;
            case STANDARD -> 35;
        };
    }
}
