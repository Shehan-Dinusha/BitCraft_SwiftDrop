package com.swiftdrop.notification.messaging.trigger;

/**
 * An in-app notification for a team rather than one user: every member of the audience sees it
 * in their inbox, and its read state is shared. See {@link com.swiftdrop.notification.util.InboxAudience}.
 *
 * @param audience         who sees it, e.g. {@code OPERATIONS} or {@code MERCHANT:<merchantId>}
 * @param notificationType type code that drives the inbox icon, e.g. {@code DISPATCH_FAILED}
 * @param groupKey         rows of one audience with the same key are one entry (for example one courier's visit
 *                         to a shop for several parcels); null for a row of its own
 * @param groupedBody      the body once the entry covers more than one event, with {@code {count}} for how many;
 *                         used only with a group key
 */
public record TeamNotification(String audience, String notificationType, String title, String body,
                               String trackingNumber, String groupKey, String groupedBody) {

    public static final String COUNT = "{count}";

    /** A row of its own. */
    public TeamNotification(String audience, String notificationType, String title, String body, String trackingNumber) {
        this(audience, notificationType, title, body, trackingNumber, null, null);
    }
}
