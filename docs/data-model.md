# 数据模型设计（Phase 0）

依据：PRD + SRS V1.1 §5、§4.10、§4.7；规范：`docs/constitution.md` 第四条。
状态：Phase 0 设计基线。具体字段以各 Feature 变更（CHG）冻结的契约为准；改动须经主 Agent 审核。

## 1. 通用约定

- 每表：`id BIGINT PK`（自增或雪花，项目统一）、`created_at DATETIME(3)`、`updated_at DATETIME(3)`；需要并发控制的表带 `version INT`。
- 业务 ID（`device_id`、`task_id` 等）独立于主键，全局唯一并有唯一索引。
- 状态列用 `VARCHAR(32)` 字符串枚举（代码枚举类维护），不用 MySQL ENUM。
- 时间统一 UTC 存储。
- 所有 DDL 通过 Flyway 迁移管理（`V{n}__{desc}.sql`）。

## 2. 业务表（18 张，全部 P0）

| 表 | 业务 ID | 关键字段 | 唯一约束 / 索引 | 说明 |
|---|---|---|---|---|
| `robot_device` | `device_id` | device_name, device_type, manufacturer, model, protocol_type, protocol_version, map_id, running_status, online_status, battery_level, last_report_time, credential_status, credential_version, credential_created_at, credential_rotated_at, version | UQ(device_id)；IDX(map_id), IDX(online_status), IDX(running_status) | 不存明文密钥；凭证元数据独立于用户凭证 |
| `robot_device_capability` | — | device_id, capability_code, capability_value | UQ(device_id, capability_code) | 设备能力（路线匹配用） |
| `robot_map` | `map_id` | map_name, map_code, map_url, resolution, origin_x, origin_y, width, height, status, version | UQ(map_id), UQ(map_code) | |
| `robot_area` | `area_id` | map_id, area_name, area_desc, status | UQ(area_id)；IDX(map_id) | 区域属于地图 |
| `robot_point` | `point_id` | map_id, point_name, x, y, theta, point_type, detection_config(JSON), enabled | UQ(point_id)；IDX(map_id, enabled) | 点位类型 TEMPERATURE/CAMERA/METER/GAS/GENERAL |
| `patrol_route` | `route_id` | route_name, map_id, status, version | UQ(route_id)；IDX(map_id) | 路线与点位须同地图 |
| `patrol_route_point` | — | route_id, point_id, sequence | UQ(route_id, sequence), UQ(route_id, point_id)；IDX(point_id) | 执行顺序 |
| `patrol_plan` | `plan_id` | plan_name, route_id, cron_expression, enabled, priority, start_time, end_time, version | UQ(plan_id)；IDX(enabled, start_time) | 计划与任务分离 |
| `patrol_task` | `task_id` | task_name, plan_id, route_id, device_id, priority, task_status, scheduled_time, start_time, end_time, failure_reason, version | UQ(task_id), UQ(plan_id, scheduled_time)；IDX(task_status, priority), IDX(device_id) | 手动任务 plan_id 为 NULL（MySQL 唯一索引允许多 NULL） |
| `patrol_task_point` | — | task_id, point_id, sequence, execution_status, start_time, end_time, result(JSON), failure_reason | UQ(task_id, sequence), UQ(task_id, point_id) | 点位执行状态 PENDING/RUNNING/COMPLETED/FAILED/SKIPPED |
| `device_command` | `command_id` | device_id, task_id, command_type, payload(JSON), command_status, sent_at, broker_ack_at, device_ack_at, execution_start_at, completed_at, retry_count, error_message, version | UQ(command_id)；IDX(task_id), IDX(device_id, command_status), IDX(command_status, created_at) | 先持久化再发送；PUBACK 与设备 ACK 时间分字段 |
| `device_event` | `event_id` | device_id, event_type, payload(JSON), occurred_at | UQ(event_id)；IDX(device_id, occurred_at) | 设备事件流水 |
| `alarm_rule` | `rule_id` | rule_name, device_type, device_id(可空), metric, operator, threshold, recovery_threshold, duration_seconds, alarm_level, enabled, version | UQ(rule_id)；IDX(enabled, device_type, metric) | 操作符 GT/GTE/LT/LTE/EQ/NE |
| `alarm_record` | `alarm_id` | alarm_instance_id, device_id, rule_id, metric, trigger_value, condition_status, handling_status, alarm_level, triggered_at, recovered_at, acknowledged_at/by, processing_at/by, resolved_at/by, closed_at/by, resolution_description, active_key, version | UQ(alarm_id), UQ(alarm_instance_id)；IDX(device_id, triggered_at), IDX(condition_status, handling_status) | 双状态：condition_status ∈ ACTIVE/RECOVERED；handling_status ∈ UNACKNOWLEDGED/ACKNOWLEDGED/PROCESSING/RESOLVED/CLOSED；活动实例防重见 §4 |
| `patrol_record` | `record_id` | task_id, device_id, route_id, point_id, metric, value, result, abnormal_info, attachment_url, detected_at | UQ(record_id)；IDX(task_id), IDX(device_id, detected_at), IDX(point_id) | 巡检结果明细 |
| `sys_user` | `user_id` | username, password_hash, status, last_login_at | UQ(user_id), UQ(username) | BCrypt 存密码；与设备凭证分离 |
| `sys_role` | `role_code` | role_name, description | UQ(role_code) | 固定 ADMIN / OPERATOR / VIEWER |
| `sys_user_role` | — | user_id, role_id | UQ(user_id, role_id) | 多对多 |

> 表名与 PRD §5 完全一致；字段名为设计初稿，Feature 变更定稿时冻结。用户表 `sys_user` 的 `id` 与业务 `user_id` 分列（与通用约定一致）。

## 3. Redis 设计

| Key | 类型 | 内容 | 规则 |
|---|---|---|---|
| `robot:status:{deviceId}` | Hash | onlineStatus, runningStatus, batteryLevel, x, y, theta, lastReportTime, sequence | 更新前比较 sequence / 事件时间，旧消息不得覆盖；TTL 按心跳周期设定并可续期 |
| `robot:lock:task:{taskId}` | String | 调度锁（SET NX PX） | 仅协调，不当作唯一并发保证 |
| `robot:lock:device:{deviceId}` | String | 设备资源占用锁 | 同上；数据库 CAS + 状态机兜底 |

缓存一律设 TTL；写数据库后失效/更新缓存；最新状态查询优先走 Redis，未命中回源 MySQL。

## 4. 告警活动实例防重（设计要点）

- `alarm_record.alarm_instance_id` 唯一，标识一次「发生 → 恢复」周期；恢复后再次触发必须新建实例，旧实例保持 RECOVERED 及人工处理记录。
- 同一 `(deviceId, ruleId, metric)` 同一时刻只能有一个 ACTIVE 实例：使用可空唯一列 `active_key`（值 `deviceId:ruleId:metric`，恢复时置 NULL）或等价唯一约束，由数据库保证并发下不重复创建。
- 持续时间/恢复判定需持久化依据（如 `alarm_rule_state` 或事件时间水位），不得仅用本地内存变量。

## 5. TDengine 时序模型

超级表（时间戳 `ts`，TAG `device_id`）：

| 超级表 | 字段 | 说明 |
|---|---|---|
| `st_robot_position` | ts, x, y, theta, sequence | 位置历史 |
| `st_robot_battery` | ts, battery_level, charging_status, sequence | 电量历史 |
| `st_env_metric` | ts, metric, value, unit, sequence | 环境/检测指标（temperature、humidity、gas 等）；metric 作为普通列，按查询需要建子表或索引 |

- 子表按 `device_id` 建，标签 `device_id`；批量写入；保留周期可配置（`KEEP`）。
- 查询按 deviceId + 时间范围 + 窗口聚合（`INTERVAL`）。
- MySQL 不存高频遥测明细；巡检结果明细（低频业务结果）存 `patrol_record`，TDengine 只存遥测历史。

## 6. 迁移与初始化

- Flyway：`V1__init_schema.sql`（18 表 + 索引/唯一约束）、`V2__init_roles.sql`（三角色）、管理员账号由初始化脚本/环境变量创建（不写默认密码）。
- 每个 Feature 变更如需改表，在对应 CHG 中给出迁移脚本名与回滚说明，再由实现方落入 `deploy/mysql/migration/`。
