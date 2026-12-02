ALTER TABLE meeting_participants MODIFY COLUMN user_id BIGINT NULL;
ALTER TABLE meeting_participants ADD COLUMN guest_token_hash CHAR(64);
ALTER TABLE meeting_participants ADD CONSTRAINT uk_meeting_participants_guest UNIQUE (meeting_id, guest_token_hash);
ALTER TABLE meeting_participants ADD CONSTRAINT ck_meeting_participants_identity CHECK (
    (user_id IS NOT NULL AND guest_token_hash IS NULL)
    OR (user_id IS NULL AND guest_token_hash IS NOT NULL)
);
