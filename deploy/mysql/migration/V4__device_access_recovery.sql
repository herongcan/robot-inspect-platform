ALTER TABLE robot_device
    ADD COLUMN enabled BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN pending_operation_id VARCHAR(36),
    ADD UNIQUE KEY uq_device_pending_operation (pending_operation_id);

CREATE TABLE device_access_operation (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    operation_id VARCHAR(36) NOT NULL,
    device_id VARCHAR(64) NOT NULL,
    action_code VARCHAR(32) NOT NULL,
    request_key_hash CHAR(64),
    actor_id VARCHAR(64) NOT NULL,
    trace_id VARCHAR(64) NOT NULL,
    expected_version INT NOT NULL,
    prior_status VARCHAR(32) NOT NULL,
    phase VARCHAR(32) NOT NULL,
    late_write_risk BOOLEAN NOT NULL DEFAULT FALSE,
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(3),
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE (operation_id),
    UNIQUE (request_key_hash),
    KEY idx_access_recovery (phase, next_attempt_at),
    KEY idx_access_device (device_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
