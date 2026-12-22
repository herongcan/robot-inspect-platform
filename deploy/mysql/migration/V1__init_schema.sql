CREATE TABLE robot_device (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    device_id VARCHAR(64) NOT NULL,
    device_name VARCHAR(128) NOT NULL,
    device_type VARCHAR(32) NOT NULL,
    manufacturer VARCHAR(128),
    model VARCHAR(128),
    protocol_type VARCHAR(32) NOT NULL,
    protocol_version VARCHAR(32) NOT NULL,
    map_id VARCHAR(64),
    running_status VARCHAR(32) NOT NULL,
    online_status VARCHAR(32) NOT NULL,
    battery_level DECIMAL(5,2),
    last_report_time DATETIME(3),
    credential_status VARCHAR(32) NOT NULL,
    credential_version INT NOT NULL DEFAULT 0,
    credential_created_at DATETIME(3),
    credential_rotated_at DATETIME(3),
    version INT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE (device_id),
    KEY (map_id),
    KEY (online_status),
    KEY (running_status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE robot_device_capability (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    device_id VARCHAR(64) NOT NULL,
    capability_code VARCHAR(64) NOT NULL,
    capability_value VARCHAR(255) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE (device_id, capability_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE robot_map (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    map_id VARCHAR(64) NOT NULL,
    map_name VARCHAR(128) NOT NULL,
    map_code VARCHAR(64) NOT NULL,
    map_url VARCHAR(2048),
    resolution DECIMAL(18,8),
    origin_x DECIMAL(18,6),
    origin_y DECIMAL(18,6),
    width INT,
    height INT,
    status VARCHAR(32) NOT NULL,
    version INT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE (map_id),
    UNIQUE (map_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE robot_area (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    area_id VARCHAR(64) NOT NULL,
    map_id VARCHAR(64) NOT NULL,
    area_name VARCHAR(128) NOT NULL,
    area_desc TEXT,
    status VARCHAR(32) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE (area_id),
    KEY (map_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE robot_point (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    point_id VARCHAR(64) NOT NULL,
    map_id VARCHAR(64) NOT NULL,
    area_id VARCHAR(64),
    point_name VARCHAR(128) NOT NULL,
    x DECIMAL(18,6) NOT NULL,
    y DECIMAL(18,6) NOT NULL,
    theta DECIMAL(18,6),
    point_type VARCHAR(32) NOT NULL,
    detection_config JSON,
    enabled BOOLEAN NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE (point_id),
    KEY (map_id, enabled),
    KEY (area_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE patrol_route (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    route_id VARCHAR(64) NOT NULL,
    route_name VARCHAR(128) NOT NULL,
    map_id VARCHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL,
    version INT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE (route_id),
    KEY (map_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE patrol_route_point (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    route_id VARCHAR(64) NOT NULL,
    point_id VARCHAR(64) NOT NULL,
    sequence INT NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE (route_id, sequence),
    UNIQUE (route_id, point_id),
    KEY (point_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE patrol_plan (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    plan_id VARCHAR(64) NOT NULL,
    plan_name VARCHAR(128) NOT NULL,
    route_id VARCHAR(64) NOT NULL,
    cron_expression VARCHAR(128),
    enabled BOOLEAN NOT NULL,
    priority INT NOT NULL,
    version INT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE (plan_id),
    KEY (route_id),
    KEY (enabled, priority)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE patrol_task (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    task_id VARCHAR(64) NOT NULL,
    task_name VARCHAR(128) NOT NULL,
    plan_id VARCHAR(64),
    route_id VARCHAR(64) NOT NULL,
    device_id VARCHAR(64),
    priority INT NOT NULL,
    task_status VARCHAR(32) NOT NULL,
    scheduled_time DATETIME(3) NOT NULL,
    start_time DATETIME(3),
    end_time DATETIME(3),
    failure_reason VARCHAR(512),
    version INT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE (task_id),
    UNIQUE (plan_id, scheduled_time),
    KEY (task_status, priority),
    KEY (device_id),
    KEY (route_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE patrol_task_point (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    task_id VARCHAR(64) NOT NULL,
    point_id VARCHAR(64) NOT NULL,
    sequence INT NOT NULL,
    execution_status VARCHAR(32) NOT NULL,
    start_time DATETIME(3),
    end_time DATETIME(3),
    result JSON,
    failure_reason VARCHAR(512),
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE (task_id, sequence),
    UNIQUE (task_id, point_id),
    KEY (point_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE device_command (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    command_id VARCHAR(64) NOT NULL,
    device_id VARCHAR(64) NOT NULL,
    task_id VARCHAR(64),
    command_type VARCHAR(32) NOT NULL,
    payload JSON NOT NULL,
    command_status VARCHAR(32) NOT NULL,
    sent_at DATETIME(3),
    broker_ack_at DATETIME(3),
    device_ack_at DATETIME(3),
    execution_start_at DATETIME(3),
    completed_at DATETIME(3),
    retry_count INT NOT NULL DEFAULT 0,
    error_message VARCHAR(512),
    version INT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE (command_id),
    KEY (device_id, command_status),
    KEY (task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE device_event (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    event_id VARCHAR(64) NOT NULL,
    device_id VARCHAR(64) NOT NULL,
    event_type VARCHAR(32) NOT NULL,
    payload JSON NOT NULL,
    occurred_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE (event_id),
    KEY (device_id, occurred_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE alarm_rule (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    rule_id VARCHAR(64) NOT NULL,
    rule_name VARCHAR(128) NOT NULL,
    device_type VARCHAR(32),
    device_id VARCHAR(64),
    metric VARCHAR(64) NOT NULL,
    operator VARCHAR(32) NOT NULL,
    threshold DECIMAL(24,8) NOT NULL,
    recovery_threshold DECIMAL(24,8),
    duration_seconds INT NOT NULL,
    alarm_level VARCHAR(32) NOT NULL,
    enabled BOOLEAN NOT NULL,
    version INT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE (rule_id),
    KEY (enabled, device_type, metric),
    KEY (device_id, metric)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE alarm_record (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    alarm_id VARCHAR(64) NOT NULL,
    alarm_instance_id VARCHAR(64) NOT NULL,
    device_id VARCHAR(64) NOT NULL,
    rule_id VARCHAR(64) NOT NULL,
    metric VARCHAR(64) NOT NULL,
    trigger_value DECIMAL(24,8) NOT NULL,
    condition_status VARCHAR(32) NOT NULL,
    handling_status VARCHAR(32) NOT NULL,
    alarm_level VARCHAR(32) NOT NULL,
    triggered_at DATETIME(3) NOT NULL,
    recovered_at DATETIME(3),
    acknowledged_at DATETIME(3),
    acknowledged_by VARCHAR(64),
    processing_at DATETIME(3),
    processing_by VARCHAR(64),
    resolved_at DATETIME(3),
    resolved_by VARCHAR(64),
    closed_at DATETIME(3),
    closed_by VARCHAR(64),
    resolution_description TEXT,
    active_key VARCHAR(194) GENERATED ALWAYS AS (IF(condition_status='ACTIVE', CONCAT(device_id, ':', rule_id, ':', metric), NULL)) STORED,
    version INT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE (alarm_id),
    UNIQUE (alarm_instance_id),
    UNIQUE (active_key),
    KEY (device_id, triggered_at),
    KEY (condition_status, handling_status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE patrol_record (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    record_id VARCHAR(64) NOT NULL,
    task_id VARCHAR(64) NOT NULL,
    device_id VARCHAR(64) NOT NULL,
    route_id VARCHAR(64) NOT NULL,
    point_id VARCHAR(64) NOT NULL,
    metric VARCHAR(64) NOT NULL,
    value VARCHAR(512),
    result VARCHAR(32) NOT NULL,
    abnormal_info TEXT,
    attachment_url VARCHAR(2048),
    detected_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE (record_id),
    KEY (task_id),
    KEY (device_id, detected_at),
    KEY (point_id, detected_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE sys_user (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id VARCHAR(64) NOT NULL,
    username VARCHAR(128) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    status VARCHAR(32) NOT NULL,
    last_login_at DATETIME(3),
    version INT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE (user_id),
    UNIQUE (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE sys_role (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    role_code VARCHAR(32) NOT NULL,
    role_name VARCHAR(64) NOT NULL,
    description VARCHAR(255),
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE (role_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE sys_user_role (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id VARCHAR(64) NOT NULL,
    role_id BIGINT NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE (user_id, role_id),
    KEY (role_id),
    FOREIGN KEY (user_id) REFERENCES sys_user(user_id),
    FOREIGN KEY (role_id) REFERENCES sys_role(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
