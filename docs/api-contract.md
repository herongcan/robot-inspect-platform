# API 契约（Phase 0）

依据：PRD + SRS V1.1 §7、§2.2；规范：`docs/constitution.md` 第六条、第七条。
状态：Phase 0 基线。路径已由 PRD 给出；请求/响应 Schema 在对应 Feature 的 CHG 中冻结并以 OpenAPI 为准。

## 1. 通用约定

- 前缀：`/api/v1`；RESTful；JSON；UTF-8；时间字段 ISO-8601 UTC（如 `2026-12-17T08:00:00Z`）。
- 统一响应：`{ "code": 200, "message": "success", "data": {}, "traceId": "..." }`
- 分页请求：`pageNum`（从 1 起）、`pageSize`（默认 20，上限 100）；分页响应：`{ "total": 100, "records": [] }`（置于 `data` 内）。
- 鉴权：`Authorization: Bearer <JWT>`；登录接口与 Actuator 健康检查除外；所有接口默认需登录，按角色授权（见 §3）。
- 校验失败/状态非法返回业务错误码，不返回堆栈。

## 2. 错误码

| code | 含义 | 典型场景 |
|---|---|---|
| 200 | 成功 | |
| 400 | 参数校验失败 | 缺字段、格式错误、非法枚举 |
| 401 | 未认证 / 令牌无效或过期 | 未带 Token、Token 失效 |
| 403 | 无权限 | 角色越权、设备访问未授权 Topic |
| 404 | 资源不存在 | deviceId / taskId 等不存在 |
| 409 | 状态冲突 / 唯一约束冲突 | 状态机非法流转、重复分配、重复确认、重复调度、活动告警执行 resolve |
| 422 | 业务规则不满足 | 如路线点位跨地图 |
| 429 | 请求过频 | 预留限流 |
| 500 | 服务内部错误 | 未预期异常（仅返回 traceId 供排查） |

## 3. 角色与权限矩阵

角色固定：`ADMIN`（全部管理）、`OPERATOR`（业务操作：任务控制、告警确认与处理、设备/地图/任务/告警查询）、`VIEWER`（只读）。一个用户可多角色，权限取并集。

| 资源/操作 | ADMIN | OPERATOR | VIEWER |
|---|---|---|---|
| 用户管理（`/users/**`）、分配角色、启停用户 | ✓ | ✗ | ✗ |
| 设备注册、编辑、启停、凭证轮换/吊销 | ✓ | ✗ | ✗ |
| 设备/地图/点位/路线/计划/任务/告警/记录 查询 | ✓ | ✓ | ✓ |
| 地图、点位、路线、计划 创建/编辑/启停 | ✓ | ✗ | ✗ |
| 任务创建、手动触发、dispatch / pause / resume / cancel | ✓ | ✓ | ✗ |
| 设备指令创建（手动指令） | ✓ | ✓ | ✗ |
| 告警规则配置（`/alarm-rules` 写） | ✓ | ✗ | ✗ |
| 告警 acknowledge / start-processing / resolve / close | ✓ | ✓ | ✗ |
| 遥测/巡检记录查询 | ✓ | ✓ | ✓ |
| 报表（P1） | ✓ | ✓ | ✓ |

> 说明：OPERATOR 是否可创建巡检任务按 PRD「任务控制」口径归入业务操作；如后续要收紧，在 F012/F004 的 CHG 中改契约。

## 4. 接口清单（按模块）

### 实时推送（F009，P0）

使用 `GET /api/v1/ws` 升级为 WebSocket，以 `Authorization: Bearer <token>` 握手。ADMIN、OPERATOR、VIEWER 按既有读权限接收 `STATUS`、`TELEMETRY`、`ALARM`。可选 `deviceId` 精确筛选设备。消息为 `{type,deviceId,timestamp,data}`，时间为 UTC 毫秒。服务端推送，客户端无需发送订阅命令。过期或撤权后关闭连接，再连接需有效令牌。重连的历史及快照按既有 REST 接口查询。

### 4.1 认证与用户（F012，P0）
| 方法 | 路径 | 角色 | 说明 |
|---|---|---|---|
| POST | `/auth/login` | 匿名 | 用户名+密码 → JWT 访问令牌（+刷新策略在 F012 冻结） |
| GET | `/auth/me` | 已登录 | 当前用户与角色 |
| POST | `/users` | ADMIN | 创建用户并分配角色 |
| PUT | `/users/{userId}` | ADMIN | 编辑用户 |
| GET | `/users` | ADMIN | 分页查询 |
| POST | `/users/{userId}/enable` / `disable` | ADMIN | 启停 |
| POST | `/users/{userId}/assign-role` | ADMIN | 分配角色 |

创建提交 `username`、`password`、非空 `roles` 集合，默认启用。编辑可更新用户名或重置密码。分配角色提交完整的 `roles` 集合；启停无需请求体。查询及写入结果仅返回用户 ID、用户名、状态、角色及最后登录时间，不返回口令或散列。最后一名启用管理员不得停用或撤去 ADMIN，冲突返回 409。改密、启停或角色实际变化使旧访问令牌立即失效。

### 4.2 设备管理（F001，P0）
| 方法 | 路径 | 角色 | 说明 |
|---|---|---|---|
| POST | `/devices` | ADMIN | 注册设备；响应中一次性返回 deviceId + 设备密钥（之后不再返回） |
| PUT | `/devices/{deviceId}` | ADMIN | 编辑 |
| GET | `/devices/{deviceId}` | 全角色 | 详情（不含密钥） |
| GET | `/devices` | 全角色 | 分页/条件查询 |
| POST | `/devices/{deviceId}/enable` / `disable` | ADMIN | 启停（停用同步吊销/阻断 MQTT） |
| GET | `/devices/{deviceId}/status` | 全角色 | 在线 + 运行状态（优先 Redis） |
| POST | `/devices/{deviceId}/credential/rotate` | ADMIN | 轮换密钥，一次性返回新密钥 |
| POST | `/devices/{deviceId}/credential/revoke` | ADMIN | 吊销凭证 |

### 4.3 地图、区域、点位、路线（F003，P0）
| 方法 | 路径 | 角色 |
|---|---|---|
| POST / GET | `/maps`、`/points`、`/maps/{mapId}/areas` | 写 ADMIN / 读全角色 |
| GET / PUT / DELETE | 上述集合路径后附资源 ID | 写 ADMIN / 读全角色 |
| POST | 上述资源详情路径后附 `/enable` 或 `/disable` | ADMIN |
| POST / GET | `/routes` | 写 ADMIN / 读全角色 |
| GET / DELETE | `/routes/{routeId}` | 写 ADMIN / 读全角色 |

地图写入使用 `mapName`、`mapCode`，可选 `mapUrl`、`resolution`、`originX`、`originY`、`width`、`height`。区域写入使用 `areaName`、可选 `areaDesc`。点位写入使用 `mapId`、`pointName`、`x`、`y`、`pointType`，可选 `areaId`、`theta`、`detectionConfig`；归属地图不可修改。路线创建使用 `routeName`、`mapId` 和按顺序排列的 `pointIds`。Q4 删除被业务引用的资源返回 409，无级联。

### 4.4 巡检计划与任务（F004，P0）
| 方法 | 路径 | 角色 |
|---|---|---|
| POST / GET | `/plans` | 写 ADMIN / 读全角色 |
| GET / PUT / DELETE | `/plans/{planId}` | 写 ADMIN / 读全角色 |
| POST | `/plans/{planId}/enable` / `disable` / `trigger` | ADMIN（trigger 允许 OPERATOR，F004 冻结） |
| POST / GET | `/tasks`，GET `/tasks/{taskId}` | 创建 OPERATOR/ADMIN，读 全角色 |
| POST | `/tasks/{taskId}/dispatch` / `pause` / `resume` / `cancel` | OPERATOR / ADMIN |

计划输入 `planName`、`routeId`，可选 `priority`、`cronExpression`（UTC 的六字段 Spring cron）。编辑须提交 `version`。手动触发可提交 UTC `scheduledTime`；同计划同毫秒返回同一任务。手动创建任务使用 `taskName`、`routeId`，可选 `priority` 和 `allowFailedPointSkip`（默认 false）。操作输入 `version`，旧版本返回 409。可直接取消待调度任务。启用 Phase 3 调度时，`dispatch` 尝试分配，版本冲突、无候选或状态不符返回 409。其他需设备确认的任务控制仍返回 409。

### 4.5 指令（F006，P0）
| 方法 | 路径 | 角色 |
|---|---|---|
| POST | `/devices/{deviceId}/commands` | OPERATOR / ADMIN |
| GET | `/commands/{commandId}`，`/commands` | 全角色 |

创建指令需提供 `Idempotency-Key` 请求头，以及 `commandType`、JSON 对象 `payload` 和 UTC `expiresAt`，可选 `taskId`。任务必须已绑定目标设备。同一用户使用同一个键和相同请求返回原指令；异参返回 409。初始状态 `CREATED` 表示已持久化。

### 4.6 遥测（F007，P0）
| 方法 | 路径 | 角色 | 说明 |
|---|---|---|---|
| GET | `/devices/{deviceId}/telemetry` | 全角色 | 最新/汇总入口（F007 冻结语义） |
| GET | `/devices/{deviceId}/telemetry/latest` | 全角色 | 优先 Redis |
| GET | `/devices/{deviceId}/telemetry/history` | 全角色 | TDengine 按时间范围/窗口聚合 |

启用遥测存储后，根路径与 `/latest` 返回同一指标的 Redis 最新值。参数 `metric` 默认为 `battery`，也可用 `position` 或环境指标编码。最新值包含时间戳（UTC 毫秒）、序号、凭证代次和指标值。缓存未命中返回空值。历史需提供 ISO-8601 `start` 与 `end`，使用左闭右开时间范围，最长七天，最多返回 1000 行。可选 `windowSeconds` 启用 TDengine 时间窗平均值及样本数。原始行和聚合行按对应指标的查询列顺序返回。

### 4.7 告警（F008，P0）
| 方法 | 路径 | 角色 | 说明 |
|---|---|---|---|
| POST / GET | `/alarm-rules`，PUT `/alarm-rules/{ruleId}` | 写 ADMIN / 读 全角色 | |
| GET | `/alarms`，`/alarms/{alarmId}` | 全角色 | 返回双状态字段 |
| POST | `/alarms/{alarmId}/acknowledge` | OPERATOR / ADMIN | UNACKNOWLEDGED → ACKNOWLEDGED |
| POST | `/alarms/{alarmId}/start-processing` | OPERATOR / ADMIN | ACKNOWLEDGED → PROCESSING |
| POST | `/alarms/{alarmId}/resolve` | OPERATOR / ADMIN | 必须 `conditionStatus = RECOVERED` 且 `handlingStatus = PROCESSING` |
| POST | `/alarms/{alarmId}/close` | OPERATOR / ADMIN | 必须 `handlingStatus = RESOLVED` |

人工操作成功返回更新后的告警对象。重复或非法顺序返回 409。`resolve` 可提交 `description`（最长 2048 字符）。人工状态与成功审计同事务提交，操作人取自登录身份。

规则输入包含 `ruleName`、`metric`、`operator`、`threshold`、`durationSeconds`、`alarmLevel`，可选 `deviceType`、`deviceId`、`recoveryThreshold`、`enabled`（创建时默认 true）。编辑须提供 `version` 和 `enabled`，保留原指标和适用范围。版本或范围冲突返回 409。G4-03 的恢复只更新条件状态。

### 4.8 巡检记录（F010，P0）
| 方法 | 路径 | 角色 |
|---|---|---|
| GET | `/patrol-records`，`/patrol-records/{recordId}` | 全角色 |

列表支持可选 `taskId`、`deviceId`、`routeId`、`pointId`、`metric` 精确筛选及全局分页。可选 `start`、`end` 为 ISO-8601 时刻，时间范围包含起点、排除终点；排序按采集记录时间倒序，同时间按内部顺序倒序。详情仅按 `recordId` 查询，不存在返回 404。记录时间取平台完成采集点位时刻。

### 4.9 统计报表（F013，P1，不阻塞 P0）
| 方法 | 路径 | 角色 |
|---|---|---|
| GET | `/reports/patrol-summary`，`/reports/alarm-summary`，`/reports/device-online-rate` | 全角色 |

## 5. 关键接口校验规则（来自 V1.1 冻结语义）

- `resolve`：`conditionStatus == RECOVERED` 且 `handlingStatus == PROCESSING`，否则 409/422；记录操作人、时间、说明。
- `close`：`handlingStatus == RESOLVED`，否则 409/422。
- 告警自动恢复只由系统改 `conditionStatus`，任何人工接口不得修改 `conditionStatus`。
- `pause` / `resume` / `cancel` 仅允许在任务状态机允许的状态下调用（见 `docs/message-model.md`）。
- `POST /devices/{deviceId}/commands` 若指定 `taskId`，必须校验 task 与 device 的归属关系。
- 设备注册/轮换响应中的密钥字段只出现一次；所有查询接口必须脱敏/不返回密钥。

## G1-05 设备管理细化（CHG-F001 / F002，待完整功能验收）

- 注册与轮换请求须带 Idempotency-Key。已交付的签发操作不再返回密钥。设备 ID 由平台生成，格式为 rb- 加 32 个小写十六进制字符，不接受外部指定、保留身份或平台身份。
- 注册输入 deviceName、deviceType、manufacturer、model、protocolType、protocolVersion，可附 mapId 和 capabilities 数组（capabilityCode、capabilityValue）。当前协议 MQTT_VENDOR_A/B，版本字符串 1.0。编辑带 version，不能修改凭证、设备身份、协议、状态或启停字段。
- 仅 ADMIN 可写，三角色可读。成功签发 data 仅含 deviceId、deviceSecret、credentialVersion，禁止缓存。停用或吊销后清退存量会话；重新启用不恢复旧密钥，显式轮换才重发。
- 内部端口 DeviceBroker.apply 接收动作、设备 ID、可选临时密钥、操作 ID、预期凭证版本和 traceId。确认已生效返回 SUCCESS，确认未操作返回 NOT_APPLIED，其他情况返回 UNKNOWN。未核实不得交付密钥或声称已阻断。状态缓存联调留 G1-06。
