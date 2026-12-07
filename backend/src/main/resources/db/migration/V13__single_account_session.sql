DELETE FROM sessions WHERE expires_at <= UTC_TIMESTAMP();

DELETE stale FROM sessions AS stale
JOIN sessions AS latest
  ON latest.user_id = stale.user_id
 AND (latest.expires_at > stale.expires_at
      OR (latest.expires_at = stale.expires_at AND latest.token_hash > stale.token_hash));

ALTER TABLE sessions ADD CONSTRAINT uq_sessions_user UNIQUE (user_id);
