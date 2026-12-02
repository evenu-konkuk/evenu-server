CREATE TABLE meetings (
    id BIGINT NOT NULL AUTO_INCREMENT,
    host_user_id BIGINT NOT NULL,
    name VARCHAR(20) NOT NULL,
    capacity INT NOT NULL,
    meeting_at DATETIME(6) NOT NULL,
    status VARCHAR(16) NOT NULL,
    invite_code VARCHAR(32) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_meetings_host FOREIGN KEY (host_user_id) REFERENCES users (id),
    CONSTRAINT ck_meetings_capacity CHECK (capacity BETWEEN 2 AND 10),
    CONSTRAINT uk_meetings_invite_code UNIQUE (invite_code)
);

CREATE TABLE meeting_purposes (
    meeting_id BIGINT NOT NULL,
    purpose VARCHAR(16) NOT NULL,
    PRIMARY KEY (meeting_id, purpose),
    CONSTRAINT fk_meeting_purposes_meeting FOREIGN KEY (meeting_id) REFERENCES meetings (id) ON DELETE CASCADE
);

CREATE TABLE meeting_participants (
    id BIGINT NOT NULL AUTO_INCREMENT,
    meeting_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    label CHAR(1) NOT NULL,
    nickname VARCHAR(10) NOT NULL,
    origin_status VARCHAR(16) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_meeting_participants_meeting FOREIGN KEY (meeting_id) REFERENCES meetings (id) ON DELETE CASCADE,
    CONSTRAINT fk_meeting_participants_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT uk_meeting_participants_label UNIQUE (meeting_id, label),
    CONSTRAINT uk_meeting_participants_user UNIQUE (meeting_id, user_id)
);
