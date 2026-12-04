package com.swiftdrop.notification.service;

import com.swiftdrop.notification.client.ContactClient;
import com.swiftdrop.notification.domain.entity.NotificationDispatchLog;
import com.swiftdrop.notification.domain.repository.NotificationDispatchLogRepository;
import com.swiftdrop.notification.domain.repository.RecipientPreferenceRepository;
import com.swiftdrop.notification.dto.DispatchNotificationRequest;
import com.swiftdrop.notification.dto.NotificationDispatchLogResponse;
import com.swiftdrop.notification.dto.RecipientContact;
import com.swiftdrop.notification.messaging.publisher.StaffInviteResultPublisher;
import com.swiftdrop.notification.service.email.EmailDeliveryException;
import com.swiftdrop.notification.service.email.EmailHtmlRenderer;
import com.swiftdrop.notification.service.email.EmailSender;
import com.swiftdrop.notification.util.SensitiveTemplates;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * A staff invite email reports its outcome back to IAM, and mail to reserved test domains is never
 * handed to a real provider.
 */
@ExtendWith(MockitoExtension.class)
class StaffInviteDispatchTest {

    @Mock
    private RecipientPreferenceRepository preferenceRepository;
    @Mock
    private NotificationDispatchLogRepository logRepository;
    @Mock
    private TemplateRendererService templateRenderer;
    @Mock
    private ContactClient contactClient;
    @Mock
    private EmailSender emailSender;
    @Mock
    private StaffInviteResultPublisher resultPublisher;

    private MultiChannelNotificationDispatcher dispatcher;
    private final UUID courier = UUID.randomUUID();
    private final UUID inviteEventId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        dispatcher = new MultiChannelNotificationDispatcher(preferenceRepository, logRepository, templateRenderer,
                contactClient, emailSender, new EmailHtmlRenderer(), null, resultPublisher);
        lenient().when(templateRenderer.renderTemplate(anyString(), any()))
                .thenReturn(new TemplateRendererService.RenderedNotification("You're invited", "Set your password", "EMAIL"));
        lenient().when(logRepository.save(any(NotificationDispatchLog.class))).thenAnswer(i -> i.getArgument(0));
        lenient().when(emailSender.deliversRealMail()).thenReturn(true);
    }

    private DispatchNotificationRequest invite() {
        return new DispatchNotificationRequest(courier, "EMAIL", SensitiveTemplates.STAFF_INVITE, null,
                Map.of("inviteUrl", "https://app/invite#token=x", "expiresInHours", "72"), inviteEventId.toString());
    }

    private void courierEmail(String address) {
        when(contactClient.lookupContact(courier)).thenReturn(Optional.of(new RecipientContact(address)));
    }

    @Test
    @DisplayName("An accepted invite email is reported as delivered")
    void reportsDelivered() {
        courierEmail("courier@gmail.com");

        NotificationDispatchLogResponse result = dispatcher.dispatch(invite());

        assertThat(result.status()).isEqualTo("SENT");
        verify(resultPublisher).publish(inviteEventId, courier, true);
    }

    @Test
    @DisplayName("A provider rejection is reported as not delivered")
    void reportsProviderFailure() {
        courierEmail("courier@gmail.com");
        doThrow(new EmailDeliveryException("Azure email rejected the message (HTTP 401)"))
                .when(emailSender).send(anyString(), anyString(), anyString(), anyString());

        NotificationDispatchLogResponse result = dispatcher.dispatch(invite());

        assertThat(result.status()).isEqualTo("FAILED");
        verify(resultPublisher).publish(inviteEventId, courier, false);
    }

    @Test
    @DisplayName("An invite to a reserved test address is not sent and is reported as not delivered")
    void reservedAddressInvite() {
        courierEmail("courier@example.com");

        NotificationDispatchLogResponse result = dispatcher.dispatch(invite());

        assertThat(result.status()).isEqualTo("SUPPRESSED");
        assertThat(result.failureReason()).isEqualTo("Reserved test address that cannot receive mail");
        verify(emailSender, never()).send(anyString(), anyString(), anyString(), anyString());
        verify(resultPublisher).publish(inviteEventId, courier, false);
    }

    @Test
    @DisplayName("Other mail to a reserved test address is skipped and reports nothing")
    void reservedAddressOtherMail() {
        courierEmail("demo@example.com");

        NotificationDispatchLogResponse result = dispatcher.dispatch(new DispatchNotificationRequest(courier, "EMAIL",
                SensitiveTemplates.LOGIN_SUCCESS, null, Map.of(), "device-1"));

        assertThat(result.status()).isEqualTo("SUPPRESSED");
        verify(emailSender, never()).send(anyString(), anyString(), anyString(), anyString());
        verifyNoInteractions(resultPublisher);
    }

    @Test
    @DisplayName("The mock provider still records reserved addresses as sent (local dev and demo seeding)")
    void mockProviderKeepsReservedAddresses() {
        when(emailSender.deliversRealMail()).thenReturn(false);
        courierEmail("courier@example.com");

        NotificationDispatchLogResponse result = dispatcher.dispatch(invite());

        assertThat(result.status()).isEqualTo("SENT");
        verify(emailSender).send(eq("courier@example.com"), anyString(), anyString(), anyString());
        verify(resultPublisher).publish(inviteEventId, courier, true);
    }
}
