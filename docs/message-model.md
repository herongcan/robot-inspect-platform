# 消息模型、设备接入与状态机（Phase 0）

依据：PRD + SRS V1.1 §3.2、§3.3、§4.2、§4.5、§4.6、§4.7、§4.10；冻结决策见 `docs/constitution.md` 第十条。

## 1. 统一消息模型 DeviceMessage

| 字段 | 类型 | 说明 |
|---|---|---|
| messageId | String | 消息唯一标识（幂等键之一） |
| deviceId | String | 设备业务 ID |
| messageType | Enum | HEARTBEAT / TELEMETRY / DEVICE_STATUS / COMMAND_ACK / COMMAND_RESULT / DEVICE_EVENT |
| timestamp | Long | 设备侧事件时间（ms，UTC） |
| sequence | Long | 设备侧单调递增序号，用于乱序保护 |
| traceId | String | 链路追踪 |
| schemaVersion | String | 消息结构版本 |
| payload | JSON | 按 messageType 定义 |
| protocolType | String | 协议类型（如 MQTT_VENDOR_A / MQTT_VENDOR_B） |

协议差异只存在于接入层：`DeviceAdapter`（connect / disconnect / sendCommand / parseMessage / normalizeMessage / getProtocolType）。实现走**策略 + 注册表**：按 `protocolType` 索引，启动期校验重复/缺失；业务 Service 不写 if/else 判断厂商。MVP 提供 `MqttDeviceAdapter` 与 `SimulatorDeviceAdapter`（两种厂商消息格式）。

## 2. MQTT Topic 与 ACL

| Topic | 方向 | 发布者 | 订阅者 | QoS | 说明 |
|---|---|---|---|---|---|
| `robot/{deviceId}/heartbeat` | 上行 | 设备 | 网关 | 0 或 1 | 心跳 |
| `robot/{deviceId}/telemetry` | 上行 | 设备 | 网关 | 1（关键检测数据必须 1） | 遥测 |
| `robot/{deviceId}/status` | 上行 | 设备 | 网关 | 1 | 设备状态 |
| `robot/{deviceId}/event` | 上行 | 设备 | 网关 | 1 | 设备事件 |
| `robot/{deviceId}/command` | 下行 | 平台 | 设备 | 1 | 平台指令（含 commandId） |
| `robot/{deviceId}/command/ack` | 上行 | 设备 | 网关 | 1 | 应用层 ACK |
| `robot/{deviceId}/command/result` | 上行 | 设备 | 网关 | 1 | 执行结果 |

ACL：设备只能发布自己 6 个上行 Topic、只能订阅自己的 `command`；禁止发布其他设备 Topic、订阅他人指令、访问通配符越权。平台服务使用独立凭证（可发布指令、订阅全部上行），不复用设备凭证。

## 3. 设备认证方案（冻结）

- Broker：EMQX 固定版本；协议固定 MQTT 3.1.1；强制 TLS，禁止匿名。
- 认证：EMQX 内置数据库 + 用户名/密码。`username = clientId = deviceId`，`password = 设备随机密钥`；EMQX 侧 BCrypt 哈希保存。
- 注册流程：管理员注册设备 → 平台生成 deviceId + 高强度随机密钥 → 调 EMQX Management API 写入认证库与 ACL → 响应中一次性返回密钥 → 平台库只存凭证元数据（版本/状态/创建/轮换时间）。
- 轮换/吊销：rotate 生成新密钥并更新 EMQX；revoke / disable 必须阻止设备再次连接与发布；密钥禁止入日志。
- 连接校验：TLS → 校验 username/password → 要求 clientId 与 deviceId 一致 → ACL 校验。

## 4. 任务状态机（patrol_task.task_status）

| 状态 | 含义 | 进入条件 |
|---|---|---|
| PENDING | 待调度 | 任务创建 |
| DISPATCHING | 调度中（资源分配 + 指令发布） | 调度成功锁定机器人并创建指令 |
| DISPATCHED | **Broker PUBACK 已确认接收** | MQTT QoS1 收到 PUBACK |
| ACCEPTED | **设备应用层已确认接受** | 收到合法 COMMAND_ACK（幂等校验后） |
| RUNNING | 设备已开始执行 | 设备上报执行开始/状态 |
| PAUSED | 暂停 | 设备确认暂停执行 |
| COMPLETED | 完成 | 必检点位全部完成或被明确标记允许跳过 |
| FAILED | 失败 | 重试耗尽/设备离线策略/执行失败 |
| CANCELLED | 取消 | 取消指令被接受或取消流程完成 |

允许流转（其余一律 409 拒绝，统一由状态机校验）：
- 正常：`PENDING → DISPATCHING → DISPATCHED → ACCEPTED → RUNNING → COMPLETED`
- 异常：`DISPATCHING → PENDING | FAILED`；`DISPATCHED → FAILED`；`ACCEPTED → FAILED`；`RUNNING → PAUSED`；`PAUSED → RUNNING | FAILED | CANCELLED`；`PENDING → CANCELLED`；`DISPATCHED → CANCELLED`；`ACCEPTED → CANCELLED`；`RUNNING → CANCELLED`
- 发布失败且无 PUBACK：不得标记 DISPATCHED；发送结果不确定时按 commandId 持久化记录恢复，不新建业务指令；ACK 超时重试沿用同一 commandId。

任务点位 `patrol_task_point.execution_status`：PENDING / RUNNING / COMPLETED / FAILED / SKIPPED。任务完成条件：所有必检点位 COMPLETED，或按任务策略明确标记 SKIPPED，不能仅凭机器人一条完成消息假设全部成功。

## 5. 指令状态机（device_command.command_status）

| 阶段 | 触发条件 | 状态 |
|---|---|---|
| 创建 | 平台生成指令记录（先持久化） | CREATED |
| 开始发布 | MQTT 客户端开始发送 | SENDING |
| Broker 确认 | QoS1 收到 PUBACK | SENT |
| 设备确认 | 收到应用层 COMMAND_ACK | ACKED |
| 开始执行 | 设备上报执行开始 | EXECUTING |
| 完成 | 设备上报成功结果 | SUCCESS |
| 失败/超时/取消 | 执行失败 / 超时 / 取消 | FAILED / TIMEOUT / CANCELLED |

语义红线：publish 调用成功 ≠ Broker 确认；PUBACK ≠ 设备接收；设备 ACK ≠ 执行成功。`sent_at`、`broker_ack_at`、`device_ack_at`、`execution_start_at`、`completed_at` 分别记录。

指令可靠性：commandId 全局唯一；先持久化再发送（Outbox / 可靠发布）；超时检测 + 有限重试（沿用 commandId）；设备端按 commandId 去重；结果消息幂等消费；过期指令不重放；任务取消时检查未完成指令；发布结果不确定时用原 commandId 查询/重试。

## 6. 告警双状态模型（冻结）

| 维度 | 字段 | 取值 | 维护方 |
|---|---|---|---|
| 条件状态 | `conditionStatus` | ACTIVE / RECOVERED | 告警引擎（系统） |
| 人工处理状态 | `handlingStatus` | UNACKNOWLEDGED → ACKNOWLEDGED → PROCESSING → RESOLVED → CLOSED | 用户操作，统一状态机校验 |

规则：自动恢复只改 `conditionStatus`；`RECOVERED + UNACKNOWLEDGED` 合法；ACTIVE 时也允许确认/开始处理；`RESOLVED` 仅当 `conditionStatus = RECOVERED`；`CLOSED` 仅当 `handlingStatus = RESOLVED`；禁止 ACTIVE → CLOSED；人工解决/关闭记录操作人、时间、说明；自动恢复不能替代人工解决。恢复后再次触发 → 新建告警实例（新 `alarmInstanceId`），旧实例保持原记录，不得把旧实例改回 ACTIVE。

告警唯一键：`alarm_instance_id` 唯一；同一 `(deviceId, ruleId, metric)` 活动实例由可空唯一 `active_key` 防重。持续时间/恢复判断必须持久化（重启、重复、乱序、设备/平台时钟偏差、连续触发、恢复后再触发均需考虑）。

## 7. 核心时序（简化）

```mermaid
sequenceDiagram
    participant P as robot-platform
    participant G as robot-gateway
    participant B as EMQX
    participant S as robot-simulator
    P->>P: 扫描 PENDING 任务，锁任务，选机器人，CAS 占用资源，置 DISPATCHING
    P->>P: 持久化 device_command(CREATED)，写 Outbox
    P->>G: 发布指令事件
    G->>B: MQTT QoS1 publish robot/{id}/command
    B-->>G: PUBACK
    G->>P: 指令 SENT；任务 DISPATCHED
    B->>S: 下发 command
    S->>S: 应用层校验，去重
    S->>B: publish command/ack (commandId)
    B->>G: 上行 ack
    G->>P: 指令 ACKED；任务 ACCEPTED
    S->>B: 上报执行状态 RUNNING / 位置 / 遥测 / 点位结果
    B->>G: 上行消息
    G->>P: 标准化 → RabbitMQ（Redis 状态 / TDengine / 告警 / WS 独立消费）
    S->>B: command/result
    B->>G: result
    G->>P: 指令 SUCCESS；点位更新；全部必检完成 → COMPLETED；释放机器人
```

```mermaid
sequenceDiagram
    participant G as robot-gateway
    participant MQ as RabbitMQ
    participant A as 告警消费者
    participant DB as MySQL
    G->>MQ: 标准化遥测消息
    MQ->>A: 消费（幂等）
    A->>A: 匹配规则 → 阈值 → 持续时间（持久化）
    A->>DB: 创建实例(ACTIVE+UNACKNOWLEDGED) 或 恢复(RECOVERED)
    A-->>MQ: 告警事件 → WebSocket 推送
    Note over A,DB: 恢复后再次触发 → 新建 alarmInstanceId，旧实例保留
```

## 8. 异步链路与可靠性

- 接入：MQTT → robot-gateway → 标准化 DeviceMessage → RabbitMQ（持久化消息、消费 ACK、有限重试、DLQ）。
- 四个消费者独立：Redis 最新状态、TDengine 写入、告警计算、WebSocket 推送；一个失败不阻塞其他。
- 幂等：messageId 去重（消费侧幂等表/Redis SETNX + TTL 或业务唯一约束）；乱序：sequence/时间比较；异常数据过滤；批量写入；积压监控。
- 指令发布：Outbox 表或可靠发布机制，与指令持久化同事务。
- 调度：扫描 PENDING → 优先级排序 → 任务锁 → 筛选/评分（`DefaultRobotDispatchStrategy`，权重配置）→ CAS 占用机器人 → DISPATCHING → 指令。Redis 锁只协调，MySQL CAS + 状态机 + 唯一约束兜底。
- 离线判定：基于最后有效心跳时间；离线事件触发当前任务异常处理（按策略暂停或失败）；禁止仅凭离线认定任务已停止，设备重连后做状态同步。
