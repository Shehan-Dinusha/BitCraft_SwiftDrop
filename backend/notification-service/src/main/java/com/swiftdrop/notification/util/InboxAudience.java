package com.swiftdrop.notification.util;

import com.swiftdrop.contracts.enums.SriLankanDistrict;
import com.swiftdrop.contracts.enums.UserRole;
import com.swiftdrop.contracts.security.CallerContext;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Team inboxes. Besides their own notifications, users see the team notifications for their audiences:
 * <ul>
 *   <li>{@code MERCHANT:<merchantId>}: every user of that merchant company (for example "new order received");</li>
 *   <li>{@code DISTRICT_OPS:<district>}: the dispatcher of that district (a new merchant application, a failed
 *       delivery, an order no courier could take). Each dispatcher sees only their own district's work.</li>
 * </ul>
 * A SYSTEM_ADMIN oversees the platform and does not do the dispatcher's daily work, so has no team inbox.
 * Rows written to the retired {@code OPERATIONS} audience (every dispatcher and admin) are no longer shown.
 * A team notification's read state is shared by the team.
 */
public final class InboxAudience {

    public static final String MERCHANT_PREFIX = "MERCHANT:";
    public static final String DISTRICT_OPS_PREFIX = "DISTRICT_OPS:";

    private InboxAudience() {
    }

    public static String merchant(UUID merchantId) {
        return merchantId == null ? null : MERCHANT_PREFIX + merchantId;
    }

    public static String districtOperations(SriLankanDistrict district) {
        return district == null ? null : DISTRICT_OPS_PREFIX + district.name();
    }

    /** As {@link #districtOperations(SriLankanDistrict)} for a district name from an event; null if not one. */
    public static String districtOperations(String district) {
        if (district == null || district.isBlank()) {
            return null;
        }
        try {
            return districtOperations(SriLankanDistrict.valueOf(district.trim()));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Team audiences the caller belongs to (possibly none). */
    public static List<String> forCaller(CallerContext caller) {
        List<String> audiences = new ArrayList<>();
        if (caller.role() == UserRole.DISPATCHER && caller.districtId() != null) {
            audiences.add(districtOperations(caller.districtId()));
        }
        if (caller.role() == UserRole.MERCHANT && caller.merchantId() != null) {
            audiences.add(merchant(caller.merchantId()));
        }
        return audiences;
    }
}
