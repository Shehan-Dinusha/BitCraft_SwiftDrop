package com.swiftdrop.iam.service;

import com.swiftdrop.contracts.events.auth.StaffInviteEmailResultEvent;
import com.swiftdrop.iam.config.RabbitMQConfig;
import com.swiftdrop.iam.domain.entity.InviteEmailStatus;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Service;

/**
 * Consumes {@code staff.invite.email.result} from notification-service and records on the invited
 * account whether its invite email was sent, so the Couriers page can show an undelivered invite.
 *
 * <p>Idempotent without a processed-events table: the update only matches the account's latest
 * invite and sets the same value again on a duplicate. A result for a replaced invite matches nothing.
 */
@Service
public class StaffInviteEmailResultHandler {

    private final InviteEmailStatusRecorder statusRecorder;

    public StaffInviteEmailResultHandler(InviteEmailStatusRecorder statusRecorder) {
        this.statusRecorder = statusRecorder;
    }

    @RabbitListener(queues = RabbitMQConfig.INVITE_EMAIL_RESULTS_QUEUE)
    public void onInviteEmailResult(StaffInviteEmailResultEvent event) {
        statusRecorder.record(event.recipientId(), event.inviteEventId(),
                event.delivered() ? InviteEmailStatus.SENT : InviteEmailStatus.FAILED);
    }
}
