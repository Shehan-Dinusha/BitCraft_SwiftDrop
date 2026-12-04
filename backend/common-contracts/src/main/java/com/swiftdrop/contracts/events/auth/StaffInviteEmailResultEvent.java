package com.swiftdrop.contracts.events.auth;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.UUID;

/**
 * Published by notification-service after it tried to email the link of an {@link AuthStaffInviteEvent}.
 * auth-iam-service records the outcome on the invited account, so the dispatcher (or admin) sees an
 * invite whose email never left and can resend it.
 * Routing key: {@link com.swiftdrop.contracts.events.EventRoutingKeys#STAFF_INVITE_EMAIL_RESULT}
 *
 * <p>{@code delivered} means the email provider accepted the message. A later bounce is not reported.
 * The result names the invite by its event id, so a result for an older, replaced invite is ignored.
 * It carries no address, link or provider error.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record StaffInviteEmailResultEvent(

        @JsonProperty("eventId")
        UUID eventId,

        @JsonProperty("correlationId")
        UUID correlationId,

        /** {@code eventId} of the {@link AuthStaffInviteEvent} this result is for. */
        @JsonProperty("inviteEventId")
        UUID inviteEventId,

        /** IAM public id of the invited account. */
        @JsonProperty("recipientId")
        UUID recipientId,

        /** True when the email provider accepted the invite email. */
        @JsonProperty("delivered")
        boolean delivered,

        @JsonProperty("timestamp")
        Instant timestamp

) {
    public StaffInviteEmailResultEvent {
        if (eventId == null) eventId = UUID.randomUUID();
        if (correlationId == null) correlationId = UUID.randomUUID();
        if (timestamp == null) timestamp = Instant.now();
    }
}
