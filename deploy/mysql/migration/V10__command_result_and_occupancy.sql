ALTER TABLE device_command ADD COLUMN execution_result JSON;
CREATE TABLE robot_task_occupancy (
    device_id VARCHAR(64) PRIMARY KEY,
    task_id VARCHAR(64) NOT NULL UNIQUE,
    FOREIGN KEY (device_id) REFERENCES robot_device(device_id),
    FOREIGN KEY (task_id) REFERENCES patrol_task(task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
