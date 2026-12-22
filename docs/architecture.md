# 总体架构设计（Phase 0）

依据：PRD + SRS V1.1；约束：`docs/constitution.md`。

## 1. 架构风格

模块化单体 + 独立设备接入服务 + 独立模拟器，不拆微服务。

| 部署单元 | 职责 | 形态 |
|---|---|---|
| `robot-platform` | 业务领域、调度、指令、告警、WebSocket、认证鉴权 | Spring Boot 应用（模块化单体） |
| `robot-gateway` | MQTT 3.1.1 接入、设备认证对接 EMQX、协议适配、消息标准化、指令发布与 PUBACK/ACK 关联 | Spring Boot 应用 |
| `robot-simulator` | 多台模拟机器人，真实 MQTT 通信，故障注入 | 独立 Java 应用 |
| EMQX | MQTT Broker，内置认证库 + Topic ACL + TLS | 容器 |
| RabbitMQ | 设备消息异步分发 | 容器 |
| MySQL 8.x | 业务数据 | 容器 |
| Redis 7.x | 设备最新状态、调度协调锁 | 容器 |
| TDengine | 遥测时序数据 | 容器 |

## 2. 逻辑分层（六层）

1. 应用接入层：REST API（`/api/v1`）、WebSocket、OpenAPI、统一认证鉴权。
2. 业务领域层：设备管理、地图点位、巡检计划任务、调度、指令、告警、巡检记录（报表 P1）。
3. 设备接入层：MQTT 接入、DeviceAdapter 协议适配、设备身份认证、统一消息模型、心跳、指令下发、PUBACK/ACK。
4. 消息处理层：RabbitMQ 路由、异步消费（状态缓存 / TDengine 写入 / 告警计算 / WS 推送，消费者互相独立）。
5. 数据存储层：MySQL（业务）、Redis（最新状态）、TDengine（时序）、MinIO（预留）。
6. 物理设备层：机器人、传感器、模拟器。

## 3. Maven 多模块与归属

| 模块 | 内容 | 负责 Agent |
|---|---|---|
| `robot-common/*` | common-core / common-web / common-mq / common-security | 主 Agent（契约先行） |
| `robot-domain/device-domain` | 设备、凭证元数据、能力 | B |
| `robot-domain/patrol-domain` | 地图、区域、点位、路线、计划、任务、状态机 | B（地图）+ C（计划/任务/状态机） |
| `robot-domain/dispatch-domain` | 调度策略、资源分配 | C |
| `robot-domain/alarm-domain` | 告警规则、告警实例、双状态 | D |
| `robot-domain/telemetry-domain` | 遥测模型、时序查询 | D |
| `robot-infrastructure/*` | mysql / redis / mqtt / rabbitmq / tdengine 适配 | A（mqtt）+ D（redis/tdengine/rabbitmq 消费者适配）+ C（mysql 锁/乐观锁支撑） |
| `robot-application/*` | device / patrol / dispatch / command / alarm / telemetry 应用服务 | 对应领域 Agent |
| `robot-interfaces/rest-api` | REST Controller、鉴权注解 | F（安全）+ 各领域 Agent 暴露接口 |
| `robot-interfaces/websocket-api` | WebSocket 推送 | D |
| `robot-gateway` | 接入服务 | A |
| `robot-simulator` | 模拟器 | E |
| `deploy/` | docker-compose 与各中间件配置（含 EMQX 认证/ACL） | 主 Agent + A |

模块可按实现微调，但领域边界不得打破；跨模块调用只走对方暴露的应用服务接口或领域事件。

## 4. 多 Agent 协作边界

| Agent | 负责范围 | 主要 Feature | 可写目录 | 禁止 |
|---|---|---|---|---|
| 主 Agent | 宪法、总架构、全局契约、Feature 审核、集成验收 | 全部 | `docs/`、`AGENTS.md`、`pom.xml`、`deploy/`、`robot-common/`、`specs/`、`changes/` 审核意见 | 不写业务实现代码 |
| A 设备接入 | MQTT 3.1.1、EMQX 认证/ACL、DeviceAdapter、消息模型、PUBACK/应用层 ACK | F002、F006（接入侧） | `robot-gateway/`、`infrastructure-mqtt/`、`common-mq/` | 不改业务领域状态机 |
| B 设备与地图 | 设备管理、凭证接口、地图/区域/点位/路线 | F001、F003 | `device-domain/`、`device-application/`、地图点位相关 | 不写调度与告警 |
| C 任务调度 | 巡检计划、巡检任务、任务/点位状态机、资源匹配、并发控制、指令领域与调度 | F004、F005、F006（领域侧） | `patrol-domain/`（计划/任务）、`dispatch-domain/`、`command-application/` | 不改 MQTT 报文与告警模型 |
| D 实时数据与告警 | 遥测消费、Redis 状态、TDengine、告警规则、双状态、恢复去重、WS 推送 | F007、F008、F009 | `alarm-domain/`、`telemetry-domain/`、`alarm-application/`、`telemetry-application/`、`websocket-api/`、`infrastructure-redis/tdengine/rabbitmq/` | 不改任务状态机 |
| E 模拟器 | MQTT 客户端、模拟机器人、移动、采集、ACK、故障注入 | F011 | `robot-simulator/` | 不直连业务 Service，不用本地线程伪造消息 |
| F 用户权限与接口 | 登录、JWT、Spring Security、三角色、用户管理、审计 | F012 | `common-security/`、`rest-api` 安全配置、`sys_user/role` 相关 | 不改设备认证方案 |

协作硬规则（与 PRD §12 一致并补充）：
1. 一个 CHG 同一时刻只有一个写入者；交接前回填命令与 AC 结果，接手方先重读工作区。
2. 禁止多个 Agent 同时改同一核心文件；共享契约文件（`docs/api-contract.md`、`docs/message-model.md`、`docs/data-model.md`）只有主 Agent 可改，Agent 提变更须走主 Agent 审核。
3. 禁止创建重复领域模型；禁止擅引依赖；禁止用 Mock 替代最终真实链路。
4. 不确定的业务规则先提问或给出设计决策，不得编造业务事实。
5. 不得擅改冻结决策（`docs/constitution.md` 第十条）。
6. P1 不得阻塞 P0 主链路。

## 5. 关键架构决策（ADR 摘要）

| 编号 | 决策 | 理由 | 否掉的方案 |
|---|---|---|---|
| ADR-01 | 模块化单体 + 独立 gateway + simulator | 降分布式事务复杂度与部署成本，便于多 Agent 并行，保留拆分余地 | 一开始拆微服务（成本高） |
| ADR-02 | MQTT 固定 3.1.1 | 嵌入式兼容性、QoS1/遗嘱/持久会话已够用、跨厂商成本低 | MQTT 5.0（非 MVP） |
| ADR-03 | 设备认证 EMQX 内置库 + ACL + TLS，username/clientId=deviceId | 不新增认证服务，隔离性好 | 自定义 JWT / HTTP Auth 服务 |
| ADR-04 | PUBACK 与设备应用层 ACK 分离建模，DISPATCHED / ACCEPTED 分别对应 | 发送成功 ≠ 设备接受 ≠ 执行成功 | 单一「已发送」状态 |
| ADR-05 | 告警双状态：conditionStatus（系统）+ handlingStatus（人工） | 避免自动恢复覆盖人工处理 | 单状态字段混用 |
| ADR-06 | 遥测走 RabbitMQ 多独立消费者 + TDengine；MySQL 只存业务 | 高频写入隔离、消费者互不阻塞 | 全量写 MySQL |
| ADR-07 | 调度并发：Redis 锁协调 + MySQL CAS + 状态机 + 唯一约束 + 资源占用 + Outbox | Redis 锁不能作为唯一安全保证 | 仅靠 Redis 锁 |
| ADR-08 | 设备/任务/指令/告警规则等业务 ID 与主键分离 | 外部契约稳定、便于跨系统追踪 | 暴露自增主键 |

## 6. 关联文档
- 领域与数据模型：`docs/data-model.md`
- API 契约：`docs/api-contract.md`
- 消息模型、MQTT 认证 ACL、状态机与时序：`docs/message-model.md`
- Feature 清单、依赖与开发顺序：`docs/features.md`
