ALTER TABLE users ADD COLUMN kakao_user_id BIGINT;
ALTER TABLE users ADD CONSTRAINT uk_users_kakao_user_id UNIQUE (kakao_user_id);
