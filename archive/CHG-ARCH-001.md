# CHG-ARCH-001 架构漂移治理与第一批迁移

主规格 `docs/architecture.md`、`docs/constitution.md`。基线 `aec95d7`（历史债务快照）及受保护当前工作树。当前阶段 已验收、已归档。优先级 P0。负责 Agent 主 Agent（单 Agent）。

## 变更范围

- 原因与目标：建立可执行的架构符合性门禁与存量债务 Ratchet，随后只迁移第一批 `UserManagement` 与 WebSocket 违规实现；不开发新功能、不启动 Phase 4、不改冻结决策、不改写历史 CHG 验收事实。
- 历史基线：HEAD `aec95d7` 已存在的违规进入精确 Ratchet；当前工作树新增类（`UserManagement`、`LiveWebSocket` 等）不进入豁免；在途改动受保护，不执行 `reset`、`checkout --`、清理或 `commit`/`push`。
- 允许修改：治理批次 `changes/`、根 `pom.xml`、新增 test-only `robot-architecture/`、`docs/progress.md`；UserManagement 批次 `robot-platform/`、`robot-application/user-application/`、`robot-infrastructure/infrastructure-mysql/`、`robot-interfaces/rest-api/`；WebSocket 批次 `robot-platform/`、新增 `robot-interfaces/websocket-api/`、共享契约。
- 目标包：Controller 仅位于 `robot-interfaces/rest-api` 的 `com.robot.inspect.*.rest`；用户管理用例位于 `robot-application/user-application`，持久化位于 `robot-infrastructure/infrastructure-mysql`；WebSocket 协议/会话/握手/撤权/慢连接隔离位于 `robot-interfaces/websocket-api`；`robot-platform` 仅保留启动、配置与组合根装配。
- 禁止依赖：`robot-platform` 不得出现生产 `@RestController`、`JdbcTemplate`、SQL、`@Mapper`、`@MapperScan`、具体业务持久化实现或 WebSocket 协议/会话处理；Application、Domain、平台不得直接依赖 SQL/JDBC/MyBatis/Mapper；Infrastructure 不得依赖接口层或调用应用用例；Application 不得依赖具体 MySQL 实现；内部模块依赖无环；平台 POM 不得新增持久化框架依赖。
- 保留项：现有 REST 响应语义、用户管理并发/事务/审计行为、WebSocket 握手/撤权/慢连接行为及 `docs/constitution.md` 第十条冻结决策。

## 验收

| 编号 | 场景 | 预期 | 实际结果 |
| --- | --- | --- | --- |
| AC-01 | 治理边界与历史保护 | 独立 CHG 明确模块、目标包、禁止依赖、批次与回滚；不修改历史 CHG 验收事实、冻结决策和在途文件 | 通过。独立 CHG 已落盘；历史 CHG、冻结决策与受保护在途文件未改写。 |
| AC-02 | 自动架构门禁 | 门禁接入根 reactor，检查生产字节码、Maven 依赖方向与无环、持久化依赖 | 通过（经 CHG-ARCH-002 解除 Alarm 阻塞后）。首次全量验证因受保护 Alarm 的 10 项精确 Ratchet 差异 `BUILD FAILURE`（`/tmp/t04-full-verify-escalated.log`）；2026-12-27 复跑 16 个 reactor 项目、164 项测试全通过，`ProductionArchitectureGateTest` 16/16、Maven 门禁 1/1、Ratchet 5/5、fixture 9/9（`/tmp/chg-arch-002-full-verify.log`）。 |
| AC-03 | 精确 Ratchet 与门禁反例 | 债务按精确键登记，只允许删除或缩小；人工违规 fixture 能打红且不被宽泛豁免 | 通过。TSV Ratchet 与门禁落盘；9 个字节码/Maven fixture、5 个 Ratchet 测试通过；旧类同方法新增 JDBC 调用真实样例报 `EXPANDED baseline=1, actual=2`。 |
| AC-04 | UserManagement 迁移 | Controller 在 rest-api；事务、最后管理员保护、安全版本与成功审计编排在 user-application；MySQL 实现在 infrastructure-mysql；变更与审计同事务 | 通过。`UserManagementService`、端口与异常在 `user-application`，`MySqlUserRepository`/`UserMapper`/`MySqlUserConfiguration` 在 `infrastructure-mysql`，`UserModule` 仅装配；应用 7/7、MySQL 10/10、REST 18/18、platform 7/7；真实联验 1 组（20.806s）；Ratchet 删除 4 条旧键（379→375）。 |
| AC-05 | WebSocket 迁移 | 协议、会话、握手、撤权与慢连接隔离归 websocket-api；平台仅装配；行为保持 | 通过。`LiveConfiguration`/`LiveWebSocket`/`LiveHandshakeInterceptor`/`LiveDelivery` 在 `websocket-api`，`LiveEvent` 在 `common-core`；`PlatformApplication` 仅 `@Import(LiveConfiguration.class)`；WebSocket starter 移入 `websocket-api`；单元 9/9 与真实联验通过。 |
| AC-06 | TDD 与完整验证 | 保留红灯证据后修复转绿；受影响回归、真实依赖联验与全量 `mvn clean verify` 通过 | 通过（前次失败证据保留）。见实施记录；全量构建经 CHG-ARCH-002 后 164/164 通过。 |
| AC-07 | 进度与剩余债务 | 回填进度并记录剩余 Ratchet 债务和后续停止点 | 通过。CHG-ARCH-002 删除 Alarm 旧键 43 条（375→332）；第一里程碑复验通过后停止，未进入 Device。 |

## 设计

- 新增 test-only `robot-architecture`（置于 reactor 末尾）：ArchUnit 导入生产 `target/classes`，精确清单比较“当前违规集合”与 `aec95d7` 允许集合；另以真实 POM 图校验模块方向与环。
- 规则编号：`AR-01` 平台组合根边界；`AR-02` REST 归属；`AR-03` 持久化归属；`AR-04` WebSocket 归属；`AR-05` Maven 方向和无环；`AR-06` 端口/实现依赖方向。
- 不改外部 API、数据库模式或消息契约；仅 `LiveEvent` 提升为共享契约。
- 保留用户管理行锁/最后管理员保护/安全版本/审计原子提交；保留 WebSocket 有界队列、发送超时、过载断开和令牌复核。
- 设计模式：门禁采用“规则集 + 精确快照比较”；应用持久化采用端口/适配器；无新业务策略。已加载 `java-spring-patterns`、`distributed-microservice-architect`。

## 批次与回滚

- 治理批次回滚只撤回 `robot-architecture/` 与根 reactor 条目，不动在途业务文件。
- UserManagement 批回滚边界：完成独立验收前不删除原实现，保留原文件可恢复，不以 Mock 替代真实 MySQL 联验。
- WebSocket 批回滚边界：按端点行为逐项对照原实现，保留红灯与验收证据，不留下半迁移类。
- 后续批次仅在本里程碑验收并获明确继续指令后按 `Device -> Patrol -> Command/Dispatch -> Telemetry/Alarm` 分别建 CHG；不得拆散调度分配与指令 Outbox 的原子事务。

## 实现计划（Tasks）

- [x] T01 建立独立 CHG、规则编号、债务清单格式与批次边界 → 覆盖：AC-01
- [x] T02 先写架构门禁红灯与人工违规 fixture 并接入 `mvn clean verify` → 覆盖：AC-02、AC-03、AC-06
- [x] T03 首次红灯基线后迁移 UserManagement，保持事务与审计原子性 → 覆盖：AC-04、AC-06
- [x] T04 迁移 WebSocket 协议/会话与握手/撤权/慢连接隔离 → 覆盖：AC-05、AC-06
- [x] T05 受影响回归、真实依赖联验、全量构建与进度回填（CHG-ARCH-002 解除 Alarm 阻塞后 164/164 通过） → 覆盖：AC-06、AC-07

## 实施记录（压缩，完整过程见 [progress-history.md](progress-history.md)）

- 2026-12-26 治理批次：从 `git archive aec95d7` 编译重建基线 `bytecode-ratchet-aec95d7.tsv`（477 命中、379 精确键）与 `maven-ratchet-aec95d7.tsv`（6 键）；接入门禁后 16 项中 14 通过、2 项按设计红灯（字节码差 88 项 = 83 ADDED + 5 STALE，Maven 差 1 项 ADDED，`/tmp/arch-gate-red-final.log`）；未新增豁免或删除失败测试。
- 2026-12-26 T03：先落 `UserManagementServiceTest` 保留编译红灯（缺端口/服务，`/tmp/t03-user-management-red.log`）；最后管理员禁用保护先失败后转绿；删除 4 条 `UserModule` 旧键（379→375）；受影响回归 11 个 reactor（`/tmp/t03-affected-regression.log`）；真实 `user_management_acceptance.py` 1 组（20.806s，`/tmp/t03-user-management-acceptance.log`）。
- 2026-12-26 T04：`LiveHandshakeInterceptorTest`/`LiveWebSocketTest` 编译红灯（1.775s，`/tmp/t04-websocket-behavior-red.log`），迁移后 9/9 转绿（3.650s，`/tmp/t04-websocket-unit-green.log`）；迁移前门禁红灯（生产差 56 项、Maven 差 1 项，`/tmp/t04-websocket-red.log`），迁移后仅剩受保护 Alarm 的 10 项差异保持红灯（`/tmp/t04-arch-after-websocket.log`）；受影响回归 12 个 reactor（36.186s，`/tmp/t04-affected-regression.log`）；`websocket_acceptance.py` 无 RabbitMQ 时失败（20.040s，`Connection refused`/`AmqpConnectException`，`/tmp/t04-websocket-acceptance-no-rabbitmq.log`），补真实 RabbitMQ 后 1 组通过（21.908s，`/tmp/t04-websocket-acceptance-after-rabbitmq.log`）；全量构建因 Alarm 差异 `BUILD FAILURE`（`/tmp/t04-full-verify-escalated.log`）。
- 2026-12-27 经独立 CHG-ARCH-002 迁移 Alarm 收口：先以 43 项 STALE 红灯保留（`/tmp/chg-arch-002-gate-before-shrink-2.log`），删除 43 条旧键（375→332），定向门禁 16/16（`/tmp/chg-arch-002-arch-green.log`）；全量 `mvn -o -B -ntp clean verify -DargLine=...` 16 个 reactor、164 项测试全通过（35.743s，`/tmp/chg-arch-002-full-verify.log`）；第一里程碑执行方独立复验通过，按边界停止。
