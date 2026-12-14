ALTER TABLE users MODIFY COLUMN email VARCHAR(254) ${member_email_collation} NULL;
ALTER TABLE users MODIFY COLUMN password_hash VARCHAR(255) NULL;
