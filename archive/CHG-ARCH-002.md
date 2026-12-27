# CHG-ARCH-002 Alarm 应用与持久化归属收口

主规格 `docs/architecture.md`、`docs/constitution.md`。历史基线 `aec95d7` 与 CHG-ARCH-001 当前工作树债务快照。当前阶段 已验收、已归档。优先级 P0。负责 Agent 主 Agent（单 Agent）。

## 变更范围

- 原因与目标：CHG-ARCH-001 T04 完成后，全量 `mvn clean verify` 仍被受保护在途 `AlarmEngine` / `AlarmHandling` 的 10 项精确 Ratchet 差异阻塞（5 STALE + 5 ADDED：构造参数、`queryForList` 重载与 SQL 字面量）。用户明确选择独立 CHG 收口 Alarm 归属：业务编排迁入 `robot-application/alarm-application`，JDBC/SQL 迁入 `robot-infrastructure/infrastructure-mysql`，REST Controller 迁入 `robot-interfaces/rest-api`，`robot-platform` 只保留装配。因 `AlarmController` 的 `AlarmHandling` 构造参数随迁移变型会新增一个 Ratchet 成员键，按只减不增要求同时移除其直接 JDBC/SQL 并归位到 `rest-api`。
- 新增与删除：新增 Alarm Application 端口与服务、MySQL 适配器与配置；`AlarmController`/`AlarmWebConfiguration` 归位 `rest-api`；删除 `robot-platform` 内 `AlarmEngine`/`AlarmHandling`/`AlarmController` 旧实现；仅做受影响调用方的类型/异常接线；只删除已消失的精确 Ratchet 键，不新增、扩大或放宽债务。
- 边界：允许修改 `changes/`、根 `pom.xml`、`alarm-application`、`infrastructure-mysql`、`rest-api`、`robot-platform`（装配与删除旧实现）、`deploy/tests/AlarmScenario.java`、`robot-architecture/` Ratchet、`docs/progress.md`。`alarm-application` 不得依赖 JDBC/SQL/MyBatis/Mapper/Redis/Infrastructure/Interfaces/Platform/Gateway；Infrastructure 只能实现 Application 端口；平台不得引用具体 `MySqlAlarmRepository` 或新增 JDBC/SQL/业务 Bean；不得新增豁免、通配符白名单或降低断言。不迁移 `AlarmDelivery`、`TelemetryStore`，不改数据库模式、MQ 协议或 REST 语义。
- 保留项：`conditionStatus` / `handlingStatus` 双状态与合法转换；行锁与 `FOR UPDATE` 顺序；活跃告警唯一键；事件时间、持续时间、迟到/重复样本处理；成功操作与审计同事务；`LiveEvent` 在业务事务提交后由 WebSocket 适配层推送。

## 验收

| 编号 | 场景 | 预期 | 实际结果 |
| --- | --- | --- | --- |
| AC-01 | 架构归属 | `AlarmEngine`/`AlarmHandling` 不在 `robot-platform`；业务编排与规则校验在 `alarm-application`，SQL/JDBC 在 `infrastructure-mysql`，`AlarmController` 在 `rest-api` 且无直接持久化；平台仅装配；依赖方向合规 | 通过。`AlarmEngine`、`AlarmHandling`、`AlarmManagementService` 与三个 Repository 端口在 `alarm-application`；`MySqlAlarmRepository`/`MySqlAlarmConfiguration` 在 `infrastructure-mysql`；`AlarmController`/`AlarmWebConfiguration` 在 `rest-api`；`AlarmModule` 仅导入基础设施配置并装配应用 Bean。定向架构门禁 16/16，模块图无环。 |
| AC-02 | 精确 Ratchet | 只删除迁移后消失的三类历史键；不新增豁免或债务；生产字节码与 Maven Ratchet 差异为 0，无模块环 | 通过。缩小前 43 项 STALE、0 ADDED/EXPANDED/SHRUNK（`/tmp/chg-arch-002-gate-before-shrink-2.log`）；仅删除三个旧类的 43 条键（375→332）；定向门禁 16/16（`/tmp/chg-arch-002-arch-green.log`），全量 verify 内 Production/Maven/Ratchet/fixture 全部通过。 |
| AC-03 | 告警行为与事务 | 阈值、持续时间、恢复、迟到/重复、双状态、审计与事件发布语义保持；角色/状态与审计同事务，审计失败回滚并阻止提交后推送 | 通过。`AlarmEngineTest` 4/4、`AlarmHandlingTest` 3/3、`AlarmManagementServiceTest` 3/3；真实 `alarm_acceptance.py` 2/2（17.008s）、`alarm_handling_acceptance.py` 1/1（22.613s，含审计失败回滚）、`websocket_acceptance.py` 1/1（17.778s，含提交后告警推送）。 |
| AC-04 | TDD 与完整验证 | 保留红灯后修复转绿；受影响回归、真实 MySQL/RabbitMQ/WebSocket 联验及全量 `mvn clean verify` 通过 | 通过。行为红灯 `/tmp/chg-arch-002-app-red.log`、`/tmp/chg-arch-002-management-red.log` 保留；修复后 alarm-application 10/10；受影响回归 13 个 reactor（27.043s，`/tmp/chg-arch-002-affected-regression-agent-escalated.log`）；全量 `mvn -o -B -ntp clean verify -DargLine=...` 16 个 reactor、36 个 Surefire XML、164 项测试全通过（35.743s，`/tmp/chg-arch-002-full-verify.log`）。 |
| AC-05 | 进度与停止点 | 回填本 CHG、`CHG-ARCH-001` 阻塞解除证据与 `docs/progress.md`；第一里程碑验收后按单目标边界停止 | 通过。已回填本 CHG、`CHG-ARCH-001` 与 `docs/progress.md`；按边界停止，未进入 Device。 |

## 设计

- 模块与类：`AlarmEngine` 依赖 `AlarmEvaluationRepository` 端口，保留规则比较、持续时间、恢复与事件发布决策；`AlarmHandling` 依赖 `AlarmHandlingRepository` 端口，保留状态转换、审计编排与事件发布；`AlarmManagementService` 依赖 `AlarmRuleRepository` 端口，承担规则校验、CRUD 与分页编排；`MySqlAlarmRepository` 实现三个端口；`MySqlAlarmConfiguration` 仅返回适配器 Bean；`AlarmController`/`AlarmWebConfiguration` 只做 HTTP 解析、调用应用服务与错误码映射；`AlarmModule` 为组合根。
- 契约不变：不改变 REST、数据库表或 RabbitMQ 消息；端口用不可变记录传递规则行、状态水位、告警插入/恢复与人工处理状态；`AlarmHandlingException.Kind` 映射原有 400/404/409；继续发布 `LiveEvent.alarm(...)`。
- 并发与幂等：保留设备行、规则行、状态行、活动告警行的 `FOR UPDATE` 锁顺序与唯一键；保留 generation/sequence/event 水位判定；`@Transactional` 应用边界与 `@TransactionalEventListener` 提交后推送；审计失败时事务回滚且不发布提交后事件。
- 设计模式：持久化实现与用例解耦采用端口/适配器；单一稳定 MySQL 实现，不引入策略注册表或工厂；不保留平台内直接 JDBC。已加载 `java-spring-patterns`、`distributed-microservice-architect`。

## 批次与回滚

- 批次范围：`AlarmEngine`、`AlarmHandling`、`AlarmManagementService` 及端口、MySQL 适配器、`AlarmController` 归位与组合根接线。风险为事务边界、行锁顺序、提交后事件语义或 400/404/409 映射回归，以真实告警与 WebSocket 联验复核。
- 回滚边界：原始平台实现与 Ratchet/POM/调用文件备份在 `/tmp/chg-arch-002-alarm-backup.NpuULR/`；回滚只恢复本 CHG 触碰文件，不清理其他在途改动，不改写门禁红灯证据。无 schema 变更。

## 实现计划（Tasks）

- [x] T01 建立独立 CHG、范围边界与原始文件备份 → 覆盖：AC-01、AC-05
- [x] T02 先写 Alarm Application 端口/行为测试并保留红灯（`AlarmEngineTest`、`AlarmHandlingTest`、`AlarmManagementServiceTest`） → 覆盖：AC-03、AC-04
- [x] T03 迁移业务到 Application、SQL/JDBC 到 Infrastructure、Controller 到 rest-api 并接线 → 覆盖：AC-01、AC-03
- [x] T04 仅删除已消失的精确 Ratchet 键并使门禁转绿 → 覆盖：AC-02
- [x] T05 受影响回归、真实依赖联验、全量构建与文档回填 → 覆盖：AC-04、AC-05

## 实施记录（压缩，完整过程见 [progress-history.md](progress-history.md)）

- TDD 红灯：`AlarmEngineTest`、`AlarmHandlingTest` 因缺少端口、服务与异常类编译失败（`/tmp/chg-arch-002-app-red.log`）；`AlarmManagementServiceTest` 因缺少服务、端口与异常编译失败（`/tmp/chg-arch-002-management-red.log`）；修复后同模块 10/10（`/tmp/chg-arch-002-management-green.log`）。
- 迁移接线：新增 `AlarmModule` 并删除平台内三个旧实现；更新 `PlatformApplication`、`AlarmDelivery`、`AlarmOperatorTest`、`AlarmScenario` 必要引用；未改动 `AlarmDelivery`、`TelemetryStore` 的历史债务边界。
- 环境性失败保留：默认 JDK 下 Mockito self-attach 与沙箱内回环端口 `SocketException: Operation not permitted` 的失败日志保留在 `/tmp/chg-arch-002-platform-red-or-green.log`、`/tmp/chg-arch-002-affected-regression.log`、`/tmp/chg-arch-002-affected-regression-agent.log`，未改业务断言；切换 Java 21、显式 Mockito agent 并授权沙箱外复跑后通过。
- 真实依赖联验在独立 Compose 项目 `robot-g106arch002a` 执行（EMQX、RabbitMQ、Redis，脚本自建一次性 MySQL 8），完成后 `docker compose ... down -v` 清理；全量构建结果见 AC-04；第一里程碑执行方独立复验通过，未进入 Device。
