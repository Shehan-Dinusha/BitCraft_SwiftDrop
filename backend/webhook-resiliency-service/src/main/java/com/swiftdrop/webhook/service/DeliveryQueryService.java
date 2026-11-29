package com.swiftdrop.webhook.service;

import com.swiftdrop.contracts.dto.PagedResult;
import com.swiftdrop.contracts.enums.UserRole;
import com.swiftdrop.contracts.security.CallerContext;
import com.swiftdrop.webhook.domain.entity.WebhookDeliveryStatus;
import com.swiftdrop.webhook.domain.repository.DeliveryHistoryRepository;
import com.swiftdrop.webhook.domain.repository.DeliveryHistoryRepository.Filter;
import com.swiftdrop.webhook.dto.DeliveryDetailResponse;
import com.swiftdrop.webhook.dto.DeliveryHistoryResponse;
import com.swiftdrop.webhook.exception.DeliveryNotFoundException;
import com.swiftdrop.webhook.service.access.MerchantAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Delivery history (Step 12): every delivery of the caller's merchant, in any state, and the attempts of one. A
 * merchant sees only its own; a system admin every merchant's; other roles 403. Read only: replay stays in
 * {@link FailedDeliveryService}.
 */
@Service
@RequiredArgsConstructor
public class DeliveryQueryService {

    public static final int DEFAULT_PAGE_SIZE = 20;
    public static final int MAX_PAGE_SIZE = 100;

    private static final UserRole[] READERS = {UserRole.MERCHANT, UserRole.SYSTEM_ADMIN};

    private final DeliveryHistoryRepository repository;

    /** Newest first. {@code page} is zero-based; {@code size} is clamped to 1..{@value #MAX_PAGE_SIZE}. */
    @Transactional(readOnly = true)
    public PagedResult<DeliveryHistoryResponse> list(CallerContext caller, WebhookDeliveryStatus status,
                                                     UUID endpointId, UUID orderId, int page, int size) {
        Filter filter = new Filter(scope(caller), status, endpointId, orderId);
        int pageIndex = Math.max(0, page);
        int pageSize = Math.min(MAX_PAGE_SIZE, Math.max(1, size));
        long total = repository.count(filter);
        int totalPages = (int) ((total + pageSize - 1) / pageSize);
        return PagedResult.of(repository.page(filter, pageIndex, pageSize), pageIndex, pageSize, total, totalPages);
    }

    /** Another merchant's delivery is reported as not found, exactly like an unknown id. */
    @Transactional(readOnly = true)
    public DeliveryDetailResponse get(UUID deliveryId, CallerContext caller) {
        DeliveryHistoryResponse delivery = repository.find(deliveryId, scope(caller)).orElseThrow(() ->
                new DeliveryNotFoundException("Delivery not found: " + deliveryId));
        return new DeliveryDetailResponse(delivery,
                repository.attempts(deliveryId).stream()
                        .map(AttemptResponseMapper::toResponse)
                        .toList());
    }

    private static UUID scope(CallerContext caller) {
        MerchantAccess.requireRole(caller, READERS);
        return MerchantAccess.listScope(caller, null, UserRole.SYSTEM_ADMIN);
    }
}
