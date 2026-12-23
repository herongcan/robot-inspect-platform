CREATE TABLE device_uplink_receipt (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    device_id VARCHAR(64) NOT NULL,
    message_id VARCHAR(128) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE (device_id, message_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

ALTER TABLE robot_device
    ADD COLUMN status_revision BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN telemetry_generation INT,
    ADD COLUMN telemetry_sequence BIGINT,
    ADD COLUMN telemetry_event_ms BIGINT;
