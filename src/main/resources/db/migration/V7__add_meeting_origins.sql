CREATE TABLE member_origins (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    label VARCHAR(6) NOT NULL,
    place_name VARCHAR(255) NOT NULL,
    address VARCHAR(255) NOT NULL,
    lat DECIMAL(10,7) NOT NULL,
    lng DECIMAL(10,7) NOT NULL,
    default_marker INT,
    CONSTRAINT fk_member_origins_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT uk_member_origins_label UNIQUE (user_id, label),
    CONSTRAINT uk_member_origins_default UNIQUE (user_id, default_marker),
    CONSTRAINT ck_member_origins_default CHECK (default_marker IS NULL OR default_marker = 1)
);

CREATE TABLE participant_origins (
    participant_id BIGINT NOT NULL PRIMARY KEY,
    place_name VARCHAR(255) NOT NULL,
    address VARCHAR(255) NOT NULL,
    lat DECIMAL(10,7) NOT NULL,
    lng DECIMAL(10,7) NOT NULL,
    CONSTRAINT fk_participant_origins_participant FOREIGN KEY (participant_id)
        REFERENCES meeting_participants (id) ON DELETE CASCADE
);

ALTER TABLE meeting_participants ADD COLUMN default_origin_applied BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE meetings ADD COLUMN needs_recalculation BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE meetings ADD COLUMN confirmed_place_name VARCHAR(255);
