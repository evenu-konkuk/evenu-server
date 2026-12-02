CREATE TABLE meeting_calculations (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    calculation_id VARCHAR(36) NOT NULL UNIQUE,
    meeting_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    stage VARCHAR(32) NOT NULL,
    error_code VARCHAR(64),
    snapshot TEXT,
    result TEXT,
    deadline_at DATETIME(6) NOT NULL,
    started_at DATETIME(6),
    CONSTRAINT fk_calculations_meeting FOREIGN KEY (meeting_id) REFERENCES meetings (id) ON DELETE CASCADE
);
CREATE INDEX ix_calculations_meeting ON meeting_calculations (meeting_id, id);
CREATE INDEX ix_calculations_queue ON meeting_calculations (status, started_at, deadline_at, id);
