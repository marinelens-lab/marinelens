ALTER TABLE email_verification_codes
    ADD COLUMN purpose VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'BINDING',
    ADD COLUMN reset_token_hash BINARY(32) NULL,
    DROP PRIMARY KEY,
    ADD PRIMARY KEY (email, purpose);
