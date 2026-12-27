# CHG-ARCH-003 Device 持久化与状态缓存归属收口

主规格 `docs/architecture.md`、`docs/constitution.md`、`specs/F001-device-management.md`，相关变更 `changes/CHG-F002.md`、`changes/CHG-F011.md`。历史基线 `aec95d7` 与 CHG-ARCH-001/002 当前工作树快照。当前阶段 已验收、已归档。优先级 P0。负责 Agent 主 Agent（单 Agent）。

## 变更范围

- 原因与目标：CHG-ARCH-001 第一里程碑通过后，用户明确指示继续 Device 批次并建立独立 CHG。`device-application` 的 `DeviceStore`/`DeviceStatus` 直接依赖 `JdbcTemplate`、`java.sql` 与 SQL（87 条精确字节码键），POM 还声明 `spring-jdbc`；`robot-platform` 的 `RedisDeviceStatus` 直接实现设备状态 Redis 缓存（9 条键）。本 CHG 将持久化与缓存边界收口到端口与基础设施：Application 只保留用例、端口与业务判断，SQL/JDBC 归 `infrastructure-mysql`，Redis 缓存适配归新增 `infrastructure-redis`，`robot-platform` 只保留装配。
- 新增与删除：`DeviceStore` 改为 Application 端口，新增 `MySqlDeviceStore`/`MySqlDeviceConfiguration`；`DeviceStatus` 的 SQL 拆为 `DeviceStatusRepository` 端口与 `MySqlDeviceStatusRepository`；`RedisDeviceStatus` 迁入 `infrastructure-redis` 并由条件配置装配；从 `device-application` POM 删除 `spring-jdbc`；`DeviceService` 装配事件发布位置并做必要接线；仅删除迁移后消失的 Ratchet 键。
- 边界：允许修改 `changes/`、根 `pom.xml`、`device-application`、`infrastructure-mysql`、新增 `infrastructure-redis`、`robot-platform`（装配与删除旧实现）、`robot-architecture/` Ratchet、`docs/progress.md`。`device-application` 不得直接依赖 JDBC/SQL/MyBatis/Mapper/Redis 或 Infrastructure/Interfaces/Platform/Gateway；Infrastructure 只实现 Application 端口；平台不得引用具体仓储/缓存实现或新增 JDBC/SQL/Redis 业务实现；不得用宽泛包豁免、通配符白名单、删除失败测试或降低断言让门禁通过。不迁移 `DispatchTicker`、`DeviceCommands`、`CommandDelivery`、`CommandOutcomes`、`Patrol*`、`Telemetry*` 等后续类；因 `DispatchTicker` 仍为历史债务，平台 `spring-boot-starter-data-redis` 直接依赖保留到 Dispatch 批次。
- 保留项：注册/编辑/启停/轮换/吊销与恢复的幂等、事务边界、行锁、幂等键摘要、补偿状态机与 `AccessChanging` 事件；心跳/遥测接收的 `FOR UPDATE`、去重收据、水位判定、状态版本、Redis 缓存 TTL/失效与离线判定；失败阻断、租约 120 秒与退避策略；REST、数据库模式与 MQ 契约不变。

## 验收

| 编号 | 场景 | 预期 | 实际结果 |
| --- | --- | --- | --- |
| AC-01 | 架构归属与独立符合性 | `DeviceStore`/`DeviceStatus` 不再直接持久化；JDBC/SQL 在 `infrastructure-mysql`，Redis 适配在 `infrastructure-redis`，平台只装配；依赖方向无环 | 通过。`DeviceStore` 为 Application 端口，`MySqlDeviceStore`/`MySqlDeviceStatusRepository`/`MySqlDeviceConfiguration` 在 `infrastructure-mysql`；`RedisDeviceStatus`/`RedisDeviceConfiguration` 在 `infrastructure-redis`；`DeviceService` 与 `DeviceStatus` 无 JDBC/SQL/Redis 直接引用；`DeviceModule`/`PlatformApplication` 仅装配。定向门禁 16/16 且无环。 |
| AC-02 | 设备与状态行为保持 | 设备管理、凭证生命周期、幂等重放、唯一键、补偿与阻断状态机；心跳/遥测接收、去重、水位、缓存与事务后失效语义保持；无 API/DB/MQ 契约变化 | 通过。`device-application` 21/21（`DeviceStatusBehaviorTest` 4、`DeviceServiceTest` 14 含 `AccessChanging`）、`RedisDeviceConfigurationTest` 1/1、Spring 装配通过；真实 `device_acceptance.py` 1/1（187.371s，覆盖 M1-01/04/05 与 F001 AC-02/09/10/11）、`heartbeat_acceptance.py` 1/1（78.668s，含预期 RabbitMQ 中断异常注入）、`websocket_acceptance.py` 1/1（21.622s）通过；无契约变化。 |
| AC-03 | 精确 Ratchet | 只删除迁移后消失的三类字节码键与 `device-application:spring-jdbc` Maven 键；不新增/扩大/放宽；定向门禁生产与 Maven 差异为 0 且无环 | 通过。缩小前生产 96 项 STALE、0 ADDED/EXPANDED/SHRUNK（`/tmp/chg-arch-003-gate-before-shrink.log`），Maven 1 项 STALE；仅删除 96 条字节码键（332→236）与 1 条 Maven 键（6→5）；定向门禁 16/16（`/tmp/chg-arch-003-arch-green.log`）。 |
| AC-04 | TDD、回归与真实联验 | 保留红灯后修复转绿；受影响回归、真实 MySQL/EMQX/RabbitMQ/Redis 联验及全量 `mvn clean verify` 通过 | 通过。TDD 编译红灯与环境性 Mockito 失败已保留（`/tmp/chg-arch-003-device-tdd-red.log`、`/tmp/chg-arch-003-device-red.log`）；修复后 device-application 21/21、infrastructure-redis 1/1；三项真实联验全部通过并清理测试 Compose；最终 `mvn -o -B -ntp clean verify -DargLine=...` 17 个 reactor、38 个 Surefire XML、170 项测试全通过（53.154s，`/tmp/chg-arch-003-full-verify.log`），含 `EmqxDeviceBrokerTest` 20/20 与门禁 16/16。 |
| AC-05 | 进度与停止点 | 回填本 CHG 与 `docs/progress.md`，记录证据与剩余债务；按批次边界停止 | 通过。已追加最终验收记录，剩余历史债务保留在精确 Ratchet；按边界停止，未进入 Patrol。 |

## 设计

- 模块与类：`DeviceStore` 保留为 `com.robot.inspect.device` 应用端口，由 `MySqlDeviceStore` 实现；`DeviceStatus` 保留为应用服务，依赖新增 `DeviceStatusRepository` 端口，SQL/JDBC 由 `MySqlDeviceStatusRepository` 实现；`DeviceStatus.Cache` 仍是应用缓存端口，`RedisDeviceStatus` 迁入 `infrastructure-redis` 并由 `RedisDeviceConfiguration` 配置；`DeviceService` 接收 `ApplicationEventPublisher`，在成功 `store.reserve(...)` 后发布 `DeviceStatus.AccessChanging`（替代原 `DeviceStore` 内事件发布）；`DeviceModule` 导入 `MySqlDeviceConfiguration`，`PlatformApplication` 导入 `RedisDeviceConfiguration`。
- 契约不变：不改变 REST API、MySQL 表结构、RabbitMQ 队列或 Uplink 契约；`DeviceModels.Operation` 提升为端口可用公开记录；`DeviceStatusRepository` 用不可变记录传递注册、门控、状态与心跳快照；SQL 列、锁、更新条件逐条保持。
- 并发与幂等：保留设备行锁、操作行锁、`FOR UPDATE`、`claim` 顺序、`pending_operation_id`/expectedVersion 保护；保留 `device_uplink_receipt` 唯一键去重与 `DuplicateKeyException` 语义；保留 `@Transactional`、心跳水位与缓存 generation/revision 校验；`AccessChanging` 仍在事务提交后由 `@TransactionalEventListener` 失效 Redis 缓存；Redis 过载/异常降级语义不变。
- 设计模式：持久化/缓存实现与用例解耦采用端口/适配器，由组合根显式导入 MySQL/Redis 配置；无新增策略注册表、事件总线或工厂；不保留平台内具体 Redis/MySQL 实现。已加载 `java-spring-patterns`、`distributed-microservice-architect`。

## 批次与回滚

- 批次范围：`DeviceStore`、`DeviceStatus`、`DeviceStatus.Cache` 的实现边界，`DeviceService` 事件发布时间，`DeviceModule`/`PlatformApplication`/POM 接线与精确 Ratchet 删除。风险为设备幂等/补偿、心跳水位、Redis 失效、事务提交顺序或启动条件回归，以真实设备、心跳与 WebSocket 联验复核。
- 回滚边界：原始 Device 文件、POM、Ratchet 与 `RedisDeviceStatus` 备份在 `/tmp/chg-arch-003-device-backup.OkBWPK/`；回滚只恢复本 CHG 触碰文件，不清理其他在途改动，不删除失败测试或改写既有门禁证据。无 schema 变更。

## 实现计划（Tasks）

- [x] T01 建立独立 CHG、备份原始文件与 Ratchet，核对 Device 行为基线 → 覆盖：AC-01、AC-05
- [x] T02 先写 DeviceStatus 端口行为测试与 DeviceService 事件测试并保留红灯 → 覆盖：AC-02、AC-04
- [x] T03 迁移 DeviceStore/DeviceStatus 持久化与 Redis 缓存适配并接线 → 覆盖：AC-01、AC-02
- [x] T04 仅删除已消失的精确 Ratchet 键并使门禁转绿 → 覆盖：AC-03
- [x] T05 受影响回归、真实依赖联验、全量构建与文档回填 → 覆盖：AC-04、AC-05

## 实施记录（压缩，完整过程见 [progress-history.md](progress-history.md)）

- TDD 红灯：`DeviceStatusBehaviorTest` 要求 `DeviceStatus` 使用新端口、`DeviceServiceTest` 要求 `AccessChanging` 在 `reserve` 成功后发布；模块因缺少 `DeviceStatusRepository` 与构造签名不匹配编译失败（`/tmp/chg-arch-003-device-tdd-red.log`）；另保留沙箱 Mockito self-attach 环境失败 `/tmp/chg-arch-003-device-red.log`。
- 单元与装配：`device-application` 21/21（`/tmp/chg-arch-003-device-green.log`）；`RedisDeviceConfigurationTest` 1/1（`/tmp/chg-arch-003-redis-config-test.log`）；`EMQX_DASHBOARD_PASSWORD=test-only` 下 `PlatformBoundaryTest` 2/2 验证 DeviceModule 与 MySqlDeviceConfiguration 装配（`/tmp/chg-arch-003-device-context-wiring.log`）。
- 阶段限制记录：沙箱内替代全量（排除需回环端口的 `EmqxDeviceBrokerTest` 20 项）为 17 个 reactor、37 个 XML、150 项通过（21.101s，`/tmp/chg-arch-003-clean-verify-sandbox-2.log`），不作为最终通过证据；随后真实联验尝试因 `content-blocked` 未执行并如实记录，用户放行后复跑。
- 最终验收：独立 Compose 项目 `robot-g106arch003a` 上 `device_acceptance.py` 1/1（187.371s）、`heartbeat_acceptance.py` 1/1（78.668s，`AmqpConnectException`/`ConnectException` 为主动中断恢复的预期故障注入）、`websocket_acceptance.py` 1/1（21.622s）全部通过；Compose `down -v` 清理并复核 5672/6379/8883/18083 关闭。全量 `mvn -o -B -ntp clean verify -DargLine=...` 17 个 reactor、38 个 XML、170 项测试通过（53.154s），`EmqxDeviceBrokerTest` 20/20，架构门禁 16/16（fixture 9、Production 1、Maven 1、Ratchet 5）。AC-01 至 AC-05 通过，按边界停止。
