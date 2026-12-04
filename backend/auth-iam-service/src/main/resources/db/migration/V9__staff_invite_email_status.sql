-- Whether the email of the latest staff invite left SwiftDrop, so the dispatcher (or admin) sees an
-- invite that was never delivered and can resend it. notification-service reports each invite email's
-- outcome under the invite's event id; a result for an older, replaced invite does not match and is
-- ignored. Both columns are cleared when the invite is accepted.
ALTER TABLE user_accounts ADD COLUMN IF NOT EXISTS invite_email_event_id UUID;
ALTER TABLE user_accounts ADD COLUMN IF NOT EXISTS invite_email_status VARCHAR(16);

ALTER TABLE user_accounts DROP CONSTRAINT IF EXISTS ck_user_accounts_invite_email_status;
ALTER TABLE user_accounts ADD CONSTRAINT ck_user_accounts_invite_email_status
    CHECK (invite_email_status IS NULL OR invite_email_status IN ('PENDING', 'SENT', 'FAILED'));

COMMENT ON COLUMN user_accounts.invite_email_status IS
    'PENDING until notification-service reports the latest invite email; SENT when the provider accepted it; FAILED when it was not sent. NULL for invites issued before this column existed and once accepted.';
