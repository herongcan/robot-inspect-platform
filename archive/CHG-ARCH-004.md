# CHG-ARCH-004 Patrol 资源、路线、计划与任务迁移

主规格 `docs/architecture.md`、`docs/constitution.md`、`specs/F003-map-point-route.md`、`specs/F004-plan-task.md`，相关规格 `specs/F005-dispatch.md`。历史基线 `aec95d7` 与 CHG-ARCH-001/002/003 当前工作树快照。当前阶段 已验收、已归档。优先级 P0。负责 Agent 主 Agent（单 Agent）。

## 变更范围

- 原因与目标：Device 批次已通过。将 Patrol 资源、路线、计划和任务迁入新增 `robot-application/patrol-application`，SQL/JDBC 迁入 `infrastructure-mysql`，`PatrolResourceController` 迁入 `rest-api`，`robot-platform` 只保留 `PatrolModule` 等组合根接线。因 `PatrolDispatch`（F005 调度）构造参数包含 `PatrolTasks` 持久化诊断键，`PatrolTasks` 换包会给旧类新增 Ratchet 键；按只减不增要求，同时把 `PatrolDispatch` 的 JDBC/SQL 抽到 `PatrolDispatchRepository`，保留其在平台内的 `@Transactional` 编排，并在同一事务内继续调用 `DeviceCommands.enqueue`，不拆散调度分配与指令 Outbox 的原子事务。
- 新增与删除：新增 `robot-application/patrol-application/`（服务、状态机、Repository 端口、`TaskDispatch` 端口）、`MySqlPatrolRepository`/`MySqlPatrolConfiguration`、`PatrolResourceController`/`PatrolWebConfiguration`、`PatrolModule`；删除平台的 `PatrolResources`/`PatrolRoutes`/`PatrolTasks`/`PatrolTimer`/`PatrolState`/`PatrolResourceController` 旧实现；抽取 `PatrolDispatch` 的 SQL/JDBC；更新 `DeviceCommands`/`CommandOutcomes` 必要 import；仅删除迁移后消失的精确 Ratchet 键。
- 边界：允许修改 `changes/`、根 `pom.xml`、`patrol-application`、`infrastructure-mysql`、`rest-api`、`robot-platform`（装配与删除旧实现）、`robot-architecture/` Ratchet、`docs/progress.md`。`patrol-application` 不得依赖 JDBC/SQL/MyBatis/Mapper/Redis/Infrastructure/Interfaces/Platform/Gateway；Infrastructure 不调用应用用例；平台不得新增 Patrol Controller/JDBC/SQL 或引用具体 Patrol 仓储；不得删除失败测试、放宽断言或扩展 Ratchet。不处理 F011/F012、不迁移 `DispatchTicker`/`DeviceCommands`/`CommandDelivery` 等后续 Command/Dispatch 类（仅编译所需 import）。
- 保留项：F003/F004 的地图/区域/点位/路线 CRUD、引用删除 409、输入校验与分页、计划 UTC cron、同计划同毫秒去重、任务创建与点位快照原子提交、状态矩阵、暂停/恢复/取消/跳过分支、定时器扫描上限；F005 的候选评分、在线/电量/能力/占用过滤、设备/任务行锁、占用插入、任务进入 DISPATCHING 与 `DeviceCommands.enqueue` 同事务原子生效。

## 验收

| 编号 | 场景 | 预期 | 实际结果 |
| --- | --- | --- | --- |
| AC-01 | 架构归属与独立符合性 | Patrol 资源/路线/计划/任务/定时器/状态在 Application，Controller 在 rest-api，SQL/JDBC 在 infrastructure-mysql；`PatrolDispatch` 不再直接持久化但保留同事务调用 Outbox；依赖方向无环 | 通过。`PatrolResources`/`PatrolRoutes`/`PatrolTasks`/`PatrolTimer`/`PatrolState`、四类 Repository 端口与 `TaskDispatch` 在 `patrol-application`；`PatrolResourceController`/`PatrolWebConfiguration` 在 `rest-api`；`MySqlPatrolRepository`/`MySqlPatrolConfiguration` 在 `infrastructure-mysql`；`PatrolDispatch` 仅保留平台事务编排并实现 `TaskDispatch`，通过 `PatrolDispatchRepository` 访问 SQL。定向架构门禁 16/16 且无环。 |
| AC-02 | Patrol 与分配原子行为 | F003/F004 行为保持，`patrol_acceptance.py` 通过；F005 分配占用、任务状态与指令 Outbox 同事务原子生效，`dispatch_acceptance.py` 通过；无 API/DB/MQ 变化 | 通过。`PatrolResourcesTest` 3/3、`PatrolRoutesTest` 2/2、`PatrolTasksTest` 1/1、`PatrolStateTest` 2/2、`PatrolDispatchTest` 1/1、`DefaultRobotDispatchStrategyTest` 1/1；真实 `patrol_acceptance.py` 1/1（34.108s，`/tmp/chg-arch-004-patrol-acceptance-after-fixture.log`）、`dispatch_acceptance.py` 1/1（112.969s，`/tmp/chg-arch-004-dispatch-acceptance.log`）通过；无 API/DB/MQ 变化。 |
| AC-03 | 精确 Ratchet | 只删除迁移后实际消失的 Patrol 字节码键；`PatrolDispatch` 保留平台 Bean 历史键；不新增、扩大或放宽 | 通过。缩小前生产门禁 137 项 STALE、0 ADDED/EXPANDED/SHRUNK（`/tmp/chg-arch-004-gate-before-shrink.log`），Maven 门禁差异 0；仅删除 137 条 Patrol 旧键（236→99），保留 `PatrolDispatch` 平台 Bean 历史键；定向门禁 16/16（`/tmp/chg-arch-004-arch-green.log`）。 |
| AC-04 | TDD、回归、真实联验与全量构建 | 先保留红灯再修复转绿；受影响回归、真实 `patrol_acceptance.py`、`dispatch_acceptance.py` 及全量 `mvn clean verify` 通过 | 通过。红灯 `/tmp/chg-arch-004-patrol-tdd-red.log` 保留；Patrol 定向单元 10/10；`patrol_acceptance.py` 首次夹具失败日志 `/tmp/chg-arch-004-patrol-acceptance.log` 保留，最小修正后 1/1 通过；最终 `mvn -o -B -ntp clean verify -DargLine=...` 18 个 reactor、42 个 Surefire XML、177 项测试全通过（0 失败/错误/跳过，51.482s，`/tmp/chg-arch-004-full-verify.log`），含 `EmqxDeviceBrokerTest` 20/20 与架构门禁 16/16。 |
| AC-05 | 进度与停止点 | 回填 CHG 与 `docs/progress.md`；按批次边界停止 | 通过。已回填；Patrol 批次完成执行方独立复验后停止，未进入 Command/Dispatch。 |

## 设计

- 模块边界：`patrol-application` 定义 `PatrolResourceRepository`、`PatrolRouteRepository`、`PatrolTaskRepository`、`PatrolDispatchRepository` 与 `TaskDispatch` 端口；`MySqlPatrolRepository` 在 `infrastructure-mysql` 实现四个持久化端口；`PatrolModule` 导入 `MySqlPatrolConfiguration`、扫描应用层并启用调度；`PatrolDispatch` 留在平台作为 F005 事务编排器。
- 接口契约/数据模型/消息模型不变：REST 路径、请求/响应字段、表结构、RabbitMQ/指令消息均未改；Jackson 快照与响应投影保持原格式；`PatrolState` 保留原任务/点位转换矩阵与错误码。
- 并发与幂等：保留 `patrol_task`/`patrol_route`/`robot_device`/`robot_task_occupancy` 的 `FOR UPDATE` 与 `patrol_plan` 唯一任务键毫秒去重；任务、点位快照与计划更新保持原事务；`PatrolDispatch.assign` 仍在单个 `@Transactional` 中依次执行任务行锁、候选锁、占用插入、任务 DISPATCHING 更新与 `DeviceCommands.enqueue`；定时器仍每轮最多 30 条。
- 设计模式：持久化与用例之间采用端口/适配器；`TaskDispatch` 让 rest-api 只依赖应用端口，具体 `PatrolDispatch` 由平台装配；无新业务策略。已加载 `java-spring-patterns`、`distributed-microservice-architect`。

## 批次与回滚

- 批次范围：Patrol F003/F004 全部直接持久化类、定时器、状态机、Controller，以及 `PatrolDispatch` SQL 抽取（保留平台事务编排与 DeviceCommands 原子链路）。
- 回滚边界：原始 Patrol 文件、`DeviceCommands`/`CommandOutcomes`、POM 与 Ratchet 备份在 `/tmp/chg-arch-004-patrol-backup.KSKwRB/`；回滚只恢复本 CHG 触碰文件，不清理其他在途改动，不删除失败测试或改写红灯证据。无 schema 变更。

## 实现计划（Tasks）

- [x] T01 建立独立 CHG、备份 Patrol 文件/POM/Ratchet，复核 F003/F004/F005 与原子事务边界 → 覆盖：AC-01、AC-05
- [x] T02 先写 Patrol Application 端口/行为测试与 `PatrolDispatch` 原子顺序测试并保留红灯 → 覆盖：AC-02、AC-04
- [x] T03 迁移 Patrol 服务/端口/状态/定时器/Controller 与 MySQL 适配器并接线 → 覆盖：AC-01、AC-02
- [x] T04 仅删除迁移后消失的 Patrol Ratchet 键并使架构门禁转绿 → 覆盖：AC-03
- [x] T05 受影响回归、真实 `patrol_acceptance.py`/`dispatch_acceptance.py`、全量构建与文档回填 → 覆盖：AC-04、AC-05

## 实施记录（压缩，完整过程见 [progress-history.md](progress-history.md)）

- TDD 红灯：新增 `PatrolResourcesTest`、`PatrolRoutesTest`、`PatrolTasksTest`、`PatrolDispatchTest` 后因新端口与构造签名未实现编译失败（`/tmp/chg-arch-004-patrol-tdd-red.log`），修复后定向单元 10/10（`/tmp/chg-arch-004-patrol-green.log`）；Spring 装配测试 2/2（`/tmp/chg-arch-004-context-wiring.log`）。
- 阶段限制记录：沙箱外执行审批曾返回 `content-blocked`，替代性全量（排除 `EmqxDeviceBrokerTest`）为 18 个 reactor、41 个 XML、157 项通过（`/tmp/chg-arch-004-clean-verify-sandbox.log`）；该结果不作为最终验收，后续已补真实 `EmqxDeviceBrokerTest` 后重跑全量。
- 夹具失败与修正：`patrol_acceptance.py` 首次复跑因 `PatrolAcceptance` 未继承 `DeviceAcceptance.raw_api` 在登录前报 `AttributeError`（`/tmp/chg-arch-004-patrol-acceptance.log`），且 `PatrolTransitionScenario.java` 需引用 `com.robot.inspect.patrol.application.PatrolTasks`；做最小修正，未删除或弱化断言，复跑通过（34.108s）。
- 最终验收：`dispatch_acceptance.py` 1/1（112.969s）；全量 18 个 reactor、42 个 XML、177 项测试通过（51.482s，`/tmp/chg-arch-004-full-verify.log`），`EmqxDeviceBrokerTest` 20/20；测试 Compose 项目 `robot-g106arch004a` 已清理（5672/6379/8883/18083 关闭）；Ratchet 保留 99 条字节码键与 5 条 Maven 键；AC-01 至 AC-05 通过，按边界停止。
