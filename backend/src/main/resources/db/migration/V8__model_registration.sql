CREATE TABLE model_registration_attempts (
    id VARCHAR(36) PRIMARY KEY,
    model_id VARCHAR(60) NOT NULL,
    actor_id VARCHAR(36) NOT NULL,
    weight_version VARCHAR(80) NULL,
    status VARCHAR(20) NOT NULL,
    error TEXT NULL,
    created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP(6),
    completed_at TIMESTAMP(6) NULL,
    INDEX model_registration_history (model_id, created_at),
    FOREIGN KEY (model_id) REFERENCES models(id),
    FOREIGN KEY (actor_id) REFERENCES users(id)
);
