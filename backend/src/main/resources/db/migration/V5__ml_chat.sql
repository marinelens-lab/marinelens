CREATE TABLE chat_friendships (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    low_user_id VARCHAR(36) NOT NULL,
    high_user_id VARCHAR(36) NOT NULL,
    requester_id VARCHAR(36) NOT NULL,
    status ENUM('PENDING', 'ACCEPTED', 'REJECTED') NOT NULL,
    requested_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY chat_friend_pair (low_user_id, high_user_id),
    FOREIGN KEY (low_user_id) REFERENCES users(id) ON DELETE CASCADE,
    FOREIGN KEY (high_user_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE TABLE chat_threads (
    id VARCHAR(80) NOT NULL PRIMARY KEY,
    kind ENUM('FRIEND', 'SUPPORT', 'AI') NOT NULL,
    owner_id VARCHAR(36) NOT NULL,
    peer_id VARCHAR(36) NULL,
    INDEX chat_threads_kind (kind, owner_id),
    FOREIGN KEY (owner_id) REFERENCES users(id) ON DELETE CASCADE,
    FOREIGN KEY (peer_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE TABLE chat_messages (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    thread_id VARCHAR(80) NOT NULL,
    author_id VARCHAR(36) NULL,
    author_kind ENUM('USER', 'SUPPORT', 'AI') NOT NULL,
    body TEXT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    INDEX chat_message_thread (thread_id, id),
    FOREIGN KEY (thread_id) REFERENCES chat_threads(id) ON DELETE CASCADE,
    FOREIGN KEY (author_id) REFERENCES users(id) ON DELETE SET NULL
);

CREATE TABLE chat_reads (
    thread_id VARCHAR(80) NOT NULL,
    user_id VARCHAR(36) NOT NULL,
    support_view BOOLEAN NOT NULL,
    through_id BIGINT NOT NULL,
    PRIMARY KEY (thread_id, user_id, support_view),
    FOREIGN KEY (thread_id) REFERENCES chat_threads(id) ON DELETE CASCADE,
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);
