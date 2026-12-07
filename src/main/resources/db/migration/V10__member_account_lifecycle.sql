ALTER TABLE users ADD COLUMN session_version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE meetings MODIFY COLUMN host_user_id BIGINT NULL;
ALTER TABLE meeting_participants ADD COLUMN withdrawn BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE meeting_participants DROP CONSTRAINT ck_meeting_participants_identity;
ALTER TABLE meeting_participants ADD CONSTRAINT ck_meeting_participants_identity CHECK (
    (withdrawn = FALSE AND ((user_id IS NOT NULL AND guest_token_hash IS NULL)
        OR (user_id IS NULL AND guest_token_hash IS NOT NULL)))
    OR (withdrawn = TRUE AND user_id IS NULL AND guest_token_hash IS NULL)
);
