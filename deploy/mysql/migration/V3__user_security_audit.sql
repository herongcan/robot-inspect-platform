ALTER TABLE sys_user
    ADD COLUMN security_version BIGINT NOT NULL DEFAULT 0,
    ADD CONSTRAINT ck_user_security_version CHECK (security_version >= 0);

CREATE TABLE sys_audit_log (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    operation_id VARCHAR(64) NOT NULL,
    stage VARCHAR(32) NOT NULL,
    attempt INT NOT NULL,
    actor_id VARCHAR(64),
    target_type VARCHAR(32) NOT NULL,
    target_id VARCHAR(64),
    action_code VARCHAR(32) NOT NULL,
    outcome VARCHAR(32) NOT NULL,
    reason_code VARCHAR(32) NOT NULL,
    trace_id VARCHAR(64) NOT NULL,
    occurred_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    CONSTRAINT ck_audit_attempt CHECK (attempt > 0),
    UNIQUE (operation_id, stage, attempt),
    KEY idx_audit_target_time (target_type, target_id, occurred_at),
    KEY idx_audit_trace (trace_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
