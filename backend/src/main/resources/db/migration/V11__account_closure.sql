ALTER TABLE users
    ADD COLUMN closed_at TIMESTAMP(6) NULL DEFAULT NULL,
    ADD CONSTRAINT users_closed_account_state CHECK (closed_at IS NULL OR (enabled=FALSE AND bound_email IS NULL));
