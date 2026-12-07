CREATE TABLE login_requests (
    user_id VARCHAR(36) PRIMARY KEY,
    request_hash CHAR(64) NOT NULL UNIQUE,
    session_hash CHAR(64) NOT NULL,
    request_status ENUM('PENDING', 'APPROVED', 'REJECTED') NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);
