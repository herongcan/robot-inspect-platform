ALTER TABLE patrol_plan ADD COLUMN next_fire_at DATETIME(3), ADD KEY idx_patrol_plan_due (enabled,next_fire_at);
ALTER TABLE patrol_task ADD COLUMN allow_failed_point_skip BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE patrol_task_point ADD COLUMN point_snapshot JSON;
