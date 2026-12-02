CREATE TABLE members (
    id BIGINT NOT NULL AUTO_INCREMENT,
    nickname VARCHAR(10) NOT NULL,
    email VARCHAR(254) ${member_email_collation} NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    terms_agreed BOOLEAN NOT NULL,
    privacy_agreed BOOLEAN NOT NULL,
    location_agreed BOOLEAN NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_members_email UNIQUE (email)
);
