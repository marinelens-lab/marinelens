ALTER TABLE users
    ADD COLUMN bound_email VARCHAR(254) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD CONSTRAINT users_bound_email_unique UNIQUE (bound_email);

UPDATE user_profiles p JOIN users u ON u.id=p.user_id
SET p.phone=u.bound_phone
WHERE p.phone='' AND u.bound_phone IS NOT NULL;

INSERT INTO user_profiles(user_id,phone)
SELECT u.id,u.bound_phone FROM users u LEFT JOIN user_profiles p ON p.user_id=u.id
WHERE u.bound_phone IS NOT NULL AND p.user_id IS NULL;

CREATE TABLE email_verification_codes (
    email VARCHAR(254) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    issue_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    account_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    code_hash BINARY(32) NULL,
    issued_at TIMESTAMP(6) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    failed_attempts TINYINT UNSIGNED NOT NULL DEFAULT 0,
    INDEX email_verification_codes_expiry (expires_at)
);

CREATE TABLE email_verification_send_limits (
    rate_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    resets_at TIMESTAMP(6) NOT NULL,
    send_count SMALLINT UNSIGNED NOT NULL,
    INDEX email_verification_send_limits_reset (resets_at)
);
