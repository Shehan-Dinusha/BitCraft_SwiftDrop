package com.swiftdrop.iam.service;

import com.swiftdrop.contracts.events.auth.StaffInviteEmailResultEvent;
import com.swiftdrop.iam.domain.entity.InviteEmailStatus;
import com.swiftdrop.iam.domain.repository.UserAccountRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StaffInviteEmailResultHandlerTest {

    @Mock private UserAccountRepository repository;

    private InviteEmailStatusRecorder recorder;
    private StaffInviteEmailResultHandler handler;
    private final UUID courier = UUID.randomUUID();
    private final UUID inviteEventId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        recorder = new InviteEmailStatusRecorder(repository);
        handler = new StaffInviteEmailResultHandler(recorder);
    }

    @Test
    void aDeliveredResultMarksTheInviteSent() {
        handler.onInviteEmailResult(new StaffInviteEmailResultEvent(null, null, inviteEventId, courier, true, null));

        verify(repository).updateInviteEmailStatus(courier, inviteEventId, InviteEmailStatus.SENT);
    }

    @Test
    void aFailedResultMarksTheInviteFailed() {
        handler.onInviteEmailResult(new StaffInviteEmailResultEvent(null, null, inviteEventId, courier, false, null));

        verify(repository).updateInviteEmailStatus(courier, inviteEventId, InviteEmailStatus.FAILED);
    }

    @Test
    void aResultForAReplacedInviteChangesNothing() {
        when(repository.updateInviteEmailStatus(courier, inviteEventId, InviteEmailStatus.FAILED)).thenReturn(0);

        assertThat(recorder.record(courier, inviteEventId, InviteEmailStatus.FAILED)).isFalse();
    }

    @Test
    void aResultWithoutIdsIsIgnored() {
        handler.onInviteEmailResult(new StaffInviteEmailResultEvent(null, null, null, courier, false, null));

        verify(repository, never()).updateInviteEmailStatus(any(), any(), any());
    }
}
