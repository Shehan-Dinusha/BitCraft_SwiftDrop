package com.swiftdrop.notification.messaging.publisher;

import com.swiftdrop.contracts.events.EventRoutingKeys;
import com.swiftdrop.contracts.events.auth.StaffInviteEmailResultEvent;
import com.swiftdrop.notification.config.RabbitMQConfig;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.UUID;

/**
 * Tells auth-iam-service whether a staff invite email was handed to the email provider
 * ({@link StaffInviteEmailResultEvent}), so the dispatcher sees an invite that never left.
 *
 * <p>Inside a transaction the result is sent after commit, once the dispatch log row is saved.
 * A broker failure is logged, not thrown: the email outcome itself must not be rolled back.
 */
@Slf4j
@Component
public class StaffInviteResultPublisher {

    private final RabbitTemplate rabbitTemplate;

    public StaffInviteResultPublisher(RabbitTemplate rabbitTemplate) {
        this.rabbitTemplate = rabbitTemplate;
    }

    public void publish(UUID inviteEventId, UUID recipientId, boolean delivered) {
        StaffInviteEmailResultEvent event = new StaffInviteEmailResultEvent(null, null, inviteEventId, recipientId,
                delivered, null);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send(event);
                }
            });
        } else {
            send(event);
        }
    }

    private void send(StaffInviteEmailResultEvent event) {
        try {
            rabbitTemplate.convertAndSend(RabbitMQConfig.EVENTS_EXCHANGE, EventRoutingKeys.STAFF_INVITE_EMAIL_RESULT,
                    event, message -> {
                        message.getMessageProperties().setMessageId(event.eventId().toString());
                        message.getMessageProperties().setCorrelationId(event.correlationId().toString());
                        return message;
                    });
            log.info("Reported invite email {} for user {}: delivered={}", event.inviteEventId(),
                    event.recipientId(), event.delivered());
        } catch (AmqpException ex) {
            log.error("Could not report invite email {} for user {}: {}", event.inviteEventId(),
                    event.recipientId(), ex.getMessage());
        }
    }
}
