package com.swiftdrop.iam.domain.entity;

import io.swagger.v3.oas.annotations.media.Schema;

/** What became of the email of a staff account's latest invite. */
@Schema(description = "PENDING: not reported yet. SENT: the email provider accepted the invite email. "
        + "FAILED: the invite email was not sent; resend it.")
public enum InviteEmailStatus {
    PENDING,
    SENT,
    FAILED
}
