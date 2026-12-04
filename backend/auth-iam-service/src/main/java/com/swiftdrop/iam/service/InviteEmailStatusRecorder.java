package com.swiftdrop.iam.service;

import com.swiftdrop.iam.domain.entity.InviteEmailStatus;
import com.swiftdrop.iam.domain.repository.UserAccountRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Records what became of a staff invite email. Runs in its own transaction because it is also called
 * after the invite's transaction has committed (when the invite could not be published).
 */
@Slf4j
@Component
public class InviteEmailStatusRecorder {

    private final UserAccountRepository userAccountRepository;

    public InviteEmailStatusRecorder(UserAccountRepository userAccountRepository) {
        this.userAccountRepository = userAccountRepository;
    }

    /** Returns true when the result matched the account's latest invite. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean record(UUID userId, UUID inviteEventId, InviteEmailStatus status) {
        if (userId == null || inviteEventId == null || status == null) {
            return false;
        }
        boolean matched = userAccountRepository.updateInviteEmailStatus(userId, inviteEventId, status) > 0;
        if (matched) {
            log.info("Invite email {} for user {}: {}", inviteEventId, userId, status);
        } else {
            log.info("Invite email result {} for user {} is not for the latest invite; ignored", inviteEventId, userId);
        }
        return matched;
    }
}
