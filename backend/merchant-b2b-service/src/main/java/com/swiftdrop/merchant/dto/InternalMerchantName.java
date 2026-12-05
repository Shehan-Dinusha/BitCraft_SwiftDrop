package com.swiftdrop.merchant.dto;

import java.util.UUID;

/** A shop's business name for another service (no contact details). */
public record InternalMerchantName(UUID merchantId, String businessName) {
}
