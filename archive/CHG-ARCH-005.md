# CHG-ARCH-005 Command/Dispatch 持久化与调度协调收口

主规格 `docs/architecture.md`、`docs/constitution.md`、`specs/F005-dispatch.md`、`specs/F006-command.md`。历史基线 `aec95d7` 与 CHG-ARCH-001/002/003/004 当前工作树快照。当前阶段 已验收、已归档。优先级 P0。负责 Agent 主 Agent（单 Agent）。

## 变更范围

- 原因与目标：Patrol 批次已验收通过。将 `DeviceCommands`、`CommandOutcomes`、`DefaultRobotDispatchStrategy` 的业务编排、状态机与调度评分迁入新增 `robot-application/command-application`；指令/Outbox 与投递结果 SQL/JDBC 迁入 `infrastructure-mysql`；`DeviceCommandController` 迁入 `robot-interfaces/rest-api`；`CommandDelivery`、`CommandAuthorization` 只保留平台 MQ 适配与装配；`DispatchTicker` 的 Redis 协调锁迁入 `infrastructure-redis`，平台只保留定时装配。`PatrolDispatch` 留在平台作为跨 Patrol/Command 的分配事务编排器，通过 Application 端口与 `CommandDispatcher` 协作，不拆散任务占用、任务 `DISPATCHING`、`device_command` 与 `device_command_outbox` 的同事务写入。
- 新增与删除：新增 `command-application`（命令服务、投递结果服务、调度策略接口、Command/Outbox 端口、任务状态推进端口、`CommandDispatcher` 端口）、`MySqlCommandRepository`/`MySqlCommandConfiguration`、`RedisDispatchCoordinator` 及配置、`DeviceCommandController`/`CommandWebConfiguration`、`CommandModule`；更新 `CommandDelivery`、`CommandAuthorization`、`DispatchTicker`、`PatrolDispatch` 与必要 POM/import；删除旧平台业务类；仅删除已消失的精确 Ratchet 键。
- 边界：允许修改 `changes/`、根 `pom.xml`、`command-application`、`infrastructure-mysql`、`infrastructure-redis`、`rest-api`、`robot-platform`（组合根、MQ 适配、`PatrolDispatch` 事务编排、必要 import 与 POM）、`robot-architecture/` Ratchet、`docs/progress.md`、`deploy/tests/OutboxClaimScenario.java`。`command-application` 不得依赖 JDBC/SQL/MyBatis/Mapper/Redis/Infrastructure/Interfaces/Platform/Gateway；Infrastructure 只实现 Application 端口；平台不得出现新的 Controller/JDBC/SQL/Redis 业务实现或引用具体适配器；不得删除失败测试、放宽断言、新增宽泛包豁免或扩大 Ratchet。不迁移巡检任务业务、MQTT 网关协议适配，不改变 REST、数据库模式、MQ 契约、确认时序或分配/Outbox 原子边界。
- 保留项：F006 的 `Idempotency-Key`、同键同参重放/异参 409、任务设备匹配校验、过期 400、指令与 Outbox 同事务、`claim` 的 `FOR UPDATE SKIP LOCKED` 与租约、`canPublish` 版本/设备资格、PUBACK 与设备 ACK 分离、早到反馈缓冲、有限重试/TIMEOUT、重连与重启恢复；F005 的候选筛选/评分/并列规则、设备/任务行锁、占用唯一、任务状态与 Outbox 同事务；`DispatchTicker` 的 Redis 锁获取/释放与数据库 CAS 兜底；`CommandDelivery`/`CommandAuthorization` 的 RabbitMQ 队列、RPC、监听与错误隔离。

## 验收

| 编号 | 场景 | 预期 | 实际结果 |
| --- | --- | --- | --- |
| AC-01 | 架构归属与独立符合性 | Command 业务编排与端口在 `command-application`，SQL/JDBC 在 `infrastructure-mysql`，Redis 调度锁在 `infrastructure-redis`，Controller 在 `rest-api`；平台仅保留组合根、MQ/定时适配与 `PatrolDispatch` 事务编排；模块无环 | 归属核查与 Spring 装配通过；Command Controller、Application、MySQL/Redis 适配归位。 |
| AC-02 | 命令、确认与恢复行为 | F006 的创建幂等/回滚/租约/两级确认/早到反馈/重试/超时恢复保持，`command_acceptance.py` 与 `OutboxClaimScenario` 通过；无 API/DB/MQ 契约变化 | 真实 `command_acceptance.py` 1/1（24.737s），含 `OutboxClaimScenario`。 |
| AC-03 | 调度与 Outbox 原子边界 | F005 评分、候选、占用与 `DispatchTicker` 协调保持；`PatrolDispatch.assign` 在同一事务内完成任务/设备锁、占用、任务 `DISPATCHING` 与命令/Outbox 写入，`dispatch_acceptance.py` 通过 | 真实 `dispatch_acceptance.py` 1/1（111.800s），分配与 Outbox 保持同事务。 |
| AC-04 | 精确 Ratchet 与门禁 | 只删除迁移后消失的 Command/Dispatch 旧键，保留仍需保留的历史键；不新增/扩大/放宽；生产字节码与 Maven Ratchet 差异为 0 且无环 | 门禁 16/16，无差异；只删除 75 条 STALE 字节码键（99→24）；Maven 5 条不变。 |
| AC-05 | TDD、回归、真实联验与全量构建 | 保留红灯后修复转绿；受影响单元回归、真实 MySQL/EMQX/RabbitMQ/Redis 联验及全量 `mvn clean verify` 通过 | Java 21 全量 `mvn clean verify` 184 项通过，零失败、错误、跳过。 |
| AC-06 | 进度与停止点 | 回填本 CHG 与 `docs/progress.md`；按批次边界停止 | 已回填 progress.md；停止在 ARCH-005。 |

## 设计

- 模块与类：`command-application` 含 `DeviceCommands`（创建/查询/认领/可发布校验）、`CommandOutcomes`（PUBACK/反馈/结果协调）、`DefaultRobotDispatchStrategy` 与端口 `CommandRepository`、`CommandOutcomeRepository`、`DispatchCoordinator`；`MySqlCommandRepository` 实现 Command 持久化与 Outbox 事务操作；`RedisDispatchCoordinator` 实现协调锁；`CommandDelivery`/`CommandAuthorization` 留平台作 RabbitMQ 适配；`DispatchTicker` 留平台作 `@Scheduled` 适配并调用 `DispatchCoordinator`；`PatrolDispatch` 留平台注入 `CommandDispatcher`（平台适配调用 `DeviceCommands.enqueue`），继续使用 `PatrolDispatchRepository` 与 `@Transactional`。
- 契约不变：不改变 REST 路径/响应、MySQL 表/列、`CommandDispatch`/`CommandFeedback` MQ 契约；端口以不可变记录承载 Command、Claim、Result 与租约操作；命令 JSON 序列化/解析留在 Application/基础设施边界；`CommandDelivery` 保留现有协议/请求构造与异常隔离。
- 并发与幂等：保留 `sys_user`/`patrol_task`/`robot_device` 的 `FOR UPDATE` 锁序、`device_command_outbox` 的 actor+key 唯一性、`FOR UPDATE SKIP LOCKED` 认领、过期/重试更新、`canPublish` 版本+设备有效性复核、PUBACK/ACK 分字段与早到反馈缓冲、任务状态推进与占用释放；`PatrolDispatch.assign` 的单方法 `@Transactional` 继续覆盖任务锁、占用插入、任务更新与 Outbox 写入。
- 设计模式：持久化与 Redis 协调采用端口/适配器；`CommandDispatcher` 为窄接口隔离 Patrol 与 Command 事务边界；MQ 监听/发送与 `@Scheduled` 仅作平台适配器；无新增策略注册表、事件总线或额外抽象。已加载 `java-spring-patterns`、`distributed-microservice-architect`。

## 批次与回滚

- 批次范围：`DeviceCommands`、`CommandOutcomes`、`DefaultRobotDispatchStrategy`、`CommandDelivery`、`CommandAuthorization`、`DeviceCommandController`、`DispatchTicker` 及必要的 `PatrolDispatch` 端口接线。风险为事务回滚、锁序、两级确认、早到反馈、租约/重试、幂等键与 Redis 协调失效，以 `command_acceptance.py`、`dispatch_acceptance.py`、`OutboxClaimScenario` 与单元测试复核。
- 回滚边界：原始 Command/Dispatch 文件、POM、Ratchet、`OutboxClaimScenario` 备份在 `/tmp/chg-arch-005-command-backup.v5ug9p/`；回滚只恢复本 CHG 触碰文件，不清理其他在途改动，不删除失败测试或改写门禁红灯证据。无 schema 变更。

## 实现计划（Tasks）

- [x] T01 建立独立 CHG、备份 Command/Dispatch 文件/POM/Ratchet 并复核 F005/F006 与原子事务边界 → 覆盖：AC-01、AC-06
- [x] T02 先写 Command Application 端口/行为测试、Outbox 适配测试与 PatrolDispatch 原子顺序测试并保留红灯 → 覆盖：AC-02、AC-03、AC-05
- [x] T03 迁移 Command 业务/端口/MySQL 适配/Redis 协调/Controller，接线平台 MQ、定时与 PatrolDispatch 事务边界 → 覆盖：AC-01、AC-02、AC-03
- [x] T04 仅删除已消失的精确 Ratchet 键并使门禁转绿 → 覆盖：AC-04
- [x] T05 受影响回归、真实 `command_acceptance.py`/`dispatch_acceptance.py`、`OutboxClaimScenario`、全量构建与文档回填 → 覆盖：AC-05、AC-06

## 实施记录（压缩，完整过程见 [progress-history.md](progress-history.md)）

- 续接修复：`CommandOutcomes` 统一使用注入构造器；定向红灯发现 `DispatchTickerTest` 未设置取得锁，修复夹具并补锁占用反例；真实指令夹具绑定 `raw_api`；保留红灯/接线日志 `/tmp/chg-arch-005-context-wiring.log`、`/tmp/arch005-wiring-green.log`。
- 独立复验：Java 21 `mvn -o -B -ntp clean verify -DargLine="-javaagent:$HOME/.m2/repository/org/mockito/mockito-core/5.17.0/mockito-core-5.17.0.jar"` 184 项通过（`/tmp/arch005-full.log`）；带设备模块定向装配及用例 10/10（`/tmp/arch005-target.log`）；指令与调度脚本各 1/1，真实 MySQL、EMQX、Redis、RabbitMQ；隔离资源已清理。
