ALTER TABLE users
    ADD COLUMN bound_phone VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD CONSTRAINT users_bound_phone_unique UNIQUE (bound_phone);

CREATE TABLE phone_verification_codes (
    phone VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    issue_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    account_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    code_hash BINARY(32) NULL,
    issued_at TIMESTAMP(6) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    failed_attempts TINYINT UNSIGNED NOT NULL DEFAULT 0,
    INDEX phone_verification_codes_expiry (expires_at)
);

CREATE TABLE phone_verification_send_limits (
    rate_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    resets_at TIMESTAMP(6) NOT NULL,
    send_count SMALLINT UNSIGNED NOT NULL,
    INDEX phone_verification_send_limits_reset (resets_at)
);
