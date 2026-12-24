CREATE TABLE device_command_outbox (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    command_id VARCHAR(64) NOT NULL,
    actor_id VARCHAR(64) NOT NULL,
    request_key VARBINARY(128) NOT NULL,
    expires_at DATETIME(3) NOT NULL,
    available_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uq_command_outbox_command (command_id),
    UNIQUE KEY uq_command_outbox_request (actor_id,request_key),
    KEY idx_command_outbox_available (available_at),
    CONSTRAINT fk_command_outbox_command FOREIGN KEY (command_id) REFERENCES device_command(command_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
