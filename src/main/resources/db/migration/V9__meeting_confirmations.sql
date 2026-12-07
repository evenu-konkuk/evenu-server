CREATE TABLE meeting_confirmations (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    meeting_id BIGINT NOT NULL,
    share_code VARCHAR(64) NOT NULL UNIQUE,
    candidate_id VARCHAR(1000) NOT NULL,
    candidate_rank INT NOT NULL,
    valid BOOLEAN NOT NULL,
    training_data TEXT NOT NULL,
    public_candidates TEXT NOT NULL,
    CONSTRAINT fk_confirmation_meeting FOREIGN KEY (meeting_id) REFERENCES meetings(id) ON DELETE CASCADE
);
CREATE INDEX ix_confirmation_meeting ON meeting_confirmations(meeting_id, valid);
