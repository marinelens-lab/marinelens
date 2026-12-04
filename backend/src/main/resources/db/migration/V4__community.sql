CREATE TABLE community_posts (
    id VARCHAR(36) PRIMARY KEY,
    author_id VARCHAR(36) NOT NULL,
    kind VARCHAR(8) NOT NULL CHECK (kind IN ('moment', 'blog')),
    title VARCHAR(120) NOT NULL DEFAULT '',
    body TEXT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    INDEX posts_by_author (author_id, created_at),
    INDEX posts_by_date (created_at, id),
    FOREIGN KEY (author_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE TABLE community_images (
    id VARCHAR(36) PRIMARY KEY,
    post_id VARCHAR(36) NOT NULL,
    position TINYINT NOT NULL,
    content MEDIUMBLOB NOT NULL,
    UNIQUE KEY image_order (post_id, position),
    FOREIGN KEY (post_id) REFERENCES community_posts(id) ON DELETE CASCADE
);

CREATE TABLE community_follows (
    follower_id VARCHAR(36) NOT NULL,
    followed_id VARCHAR(36) NOT NULL,
    PRIMARY KEY (follower_id, followed_id),
    FOREIGN KEY (follower_id) REFERENCES users(id) ON DELETE CASCADE,
    FOREIGN KEY (followed_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE TABLE community_likes (
    post_id VARCHAR(36) NOT NULL,
    user_id VARCHAR(36) NOT NULL,
    PRIMARY KEY (post_id, user_id),
    FOREIGN KEY (post_id) REFERENCES community_posts(id) ON DELETE CASCADE,
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE TABLE admin_contacts (
    user_id VARCHAR(36) PRIMARY KEY,
    phone VARCHAR(16) NOT NULL DEFAULT '',
    wechat VARCHAR(40) NOT NULL DEFAULT '',
    qq VARCHAR(20) NOT NULL DEFAULT '',
    note VARCHAR(200) NOT NULL DEFAULT '',
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);
