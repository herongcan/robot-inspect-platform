# 项目宪法（Constitution）

项目：智能巡检机器人管理平台（robot-inspection-platform）。依据：PRD + SRS V1.1。

本文件长期有效；后续每份变更的设计与审查均须对照相关条款。修改本文件须获得用户明确授权并记录变更依据。

主规格是已接受功能行为的事实源，不得违反本文件的冻结决策。发现规范冲突时先指出，不得通过修改主规格或代码绕过宪法约束。

## 第一条 技术栈与版本

- 现用：Java 21、Spring Boot 3.x、Maven 多模块、Spring Web、Spring Security + JWT（jjwt）、Spring WebSocket、Spring AMQP（RabbitMQ）、Spring Data Redis、Spring JDBC（JdbcTemplate）、MyBatis-Plus（仅 `infrastructure-mysql` 的 user 认证与审计仓储）、MySQL 8.x（mysql-connector-j）、Flyway（core/mysql）、Redis 7.x、RabbitMQ 3.13、TDengine 3.3（经 HTTP REST 接口访问，无 JDBC 驱动依赖）、EMQX 5.8.8（MQTT 3.1.1，Paho 客户端）、Docker Compose、SLF4J + Logback、Actuator + Prometheus、JUnit 5 + Mockito。
- 预留（尚未引入）：XXL-Job、Springdoc OpenAPI、Testcontainers。预留项不构成待办任务或架构债务，引入前按本节依赖治理要求说明必要性并获授权。
- 技术栈事实依据：Java 依赖以根及各模块 `pom.xml` 为准，基础设施版本以 `deploy/compose.yaml` 与部署配置为准；发现与宪法冲突时报告，不自动覆盖冻结决策。
- 使用稳定版本，不追新；依赖版本集中管理（`dependencyManagement`），避免重复依赖、版本冲突与无必要的技术栈扩张。
- 新增第三方依赖或中间件须说明必要性、替代方案及影响，并取得用户授权；不得为解决局部问题随意引入新框架。
- 所有基础设施必须提供 Docker Compose 本地启动方案；EMQX 版本固定并写入配置。

## 第二条 架构边界

- MVP 为模块化单体：`robot-platform`（核心业务）+ `robot-gateway`（设备接入）+ `robot-simulator`（模拟器）；WebSocket 集成在 `robot-platform`。
- 分层：Controller 只做协议转换与校验 → Application 编排 → Domain 规则 → Infrastructure 实现。领域层定义必要的抽象，基础设施层提供实现；依赖方向遵循领域边界。
- Controller 不写业务逻辑，不直接访问 Mapper、Repository 或数据库；Domain 不依赖 HTTP/MQ 类型及具体基础设施实现。
- SQL 与持久化实现集中在 Infrastructure 层，禁止在 Controller、Application 或 Domain 层直接拼接 SQL。
- 跨模块、跨领域调用必须通过公开接口或明确约定的事件契约，不得直接访问其他领域内部实现、Mapper 或持久化对象。
- 禁止循环依赖、跨模块直接访问他域 Mapper、在业务 Service 中通过 if/else 判断厂商或协议。
- 禁止为目录结构过度抽象；不得无理由拆分微服务。

## 第三条 设计模式纪律

- 无变化点不套模式，单一稳定实现用普通方法。
- 有变化点才选型；存在 CHG 时记录在「设计模式选型」小节（变化点 → 模式 → 装配 → 放弃的替代方案）。无 CHG 的 L0/L1 无需专门记录。
- 设备适配按 `protocolType` 走策略 + 注册表（`List` 注入按 `type()` 建索引，启动期拒绝重复/缺失）；评分策略同理，MVP 仅 `DefaultRobotDispatchStrategy`，权重配置注入。
- 状态流转（任务、指令、告警人工处理）用显式状态机校验，禁止在多处 Service 直接改状态字段。
- 未知类型/未知编码必须显式失败，不返回 null、空结果或原始敏感值。

## 第四条 数据规范

- 主键统一 `BIGINT`；业务 ID（deviceId、taskId、commandId 等）与主键分离。
- 统一 `created_at` / `updated_at`；需并发控制的表带 `version`。
- 状态字段用明确字符串枚举值，禁止 MySQL ENUM；高频查询字段建索引；重要业务关联建唯一约束。
- 时间统一 UTC 存储，API 明确时间格式；数据库变更一律走 Flyway，表结构由设计文档与迁移脚本共同管理，不得手工修改数据库结构绕过迁移。
- 已应用的版本化迁移脚本不得擅自修改；后续结构变更通过新的迁移脚本完成。
- MySQL 存业务数据，TDengine 存高频遥测；禁止把高频遥测全部写进 MySQL。
- 多步写入在事务内；不假设本地事务覆盖远程调用或 MQ；缓存必须 TTL、写后失效。
- SQL 使用参数绑定，避免 SQL 注入；列表查询必须有合理的分页或数量边界，避免无界查询与不必要的 N+1 查询。

## 第五条 可靠性与一致性

- 消息：重要消息持久化、消费 ACK、有限重试、死信队列、消费者幂等。
- 调度：Redis 锁只做协调，数据库最终一致性兜底（CAS 乐观锁 + 状态机 + 唯一约束 + 资源占用状态）。
- 指令：先持久化再发送，Outbox / 可靠发布；`commandId` 全局唯一；发布结果不确定时用原 `commandId` 重试，禁止无条件新建指令；过期指令不重放。
- 采用 Outbox 保证业务变更与消息记录原子性时，两者必须在同一本地事务内提交，不得在事务提交后另行写入 Outbox。
- 告警：持续时间与恢复判定必须有持久化依据，不得只靠本地内存；同一次活动告警防重由数据库唯一约束或可靠并发控制保证。
- 设备状态更新必须防乱序（sequence / 事件时间比较）；服务重启后关键状态可恢复。
- 外部调用必须有合理的超时与失败处理；重试须有明确边界，并考虑幂等性，不得无限重试。
- 线程池、队列、连接及其他长期占用资源必须有合理边界和生命周期管理，避免资源泄漏与无界积压。

## 第六条 安全

- API：JWT 访问令牌 + Spring Security；ADMIN / OPERATOR / VIEWER 三种固定角色，接口级权限校验；BCrypt 存密码，禁止明文；管理员账号通过环境变量或初始化脚本创建，不写默认密码。
- 设备：MQTT 3.1.1 + TLS；EMQX 内置数据库 + 用户名/密码认证；`username = clientId = deviceId`；随机高强度密钥，仅注册/轮换时展示一次；数据库只存凭证元数据；支持轮换与吊销；停用即阻断连接。
- Topic ACL 严格隔离：设备只能发布自己的 heartbeat/telemetry/status/event/command/ack/command/result，只能订阅自己的 command；平台使用独立凭证，不复用设备凭证。
- 密钥、令牌、密码不进代码库、不进日志；所有输入在边界校验；错误响应不暴露堆栈。
- 不信任客户端或设备传入的身份与权限声明，服务端依据已认证身份执行授权校验。

## 第七条 接口与编码规范

- RESTful，统一前缀 `/api/v1`；统一响应 `{code, message, data, traceId}`；分页 `pageNum/pageSize` → `{total, records}`。
- 接口契约以 `docs/api-contract.md` 为准，冻结后不得擅自改动；确需修改先改契约文档与对应变更。
- 错误码语义化，状态非法（如未恢复就 resolve）必须拒绝并给出明确原因。
- 遵循 Java 通用命名规范与仓库已有代码风格；类、方法、变量命名应准确表达业务含义，避免无意义缩写、魔法值与重复实现。
- 保持职责单一、逻辑清晰、依赖显式；优先复用已有公共能力，不为消除少量重复而引入不必要的抽象。
- 注释说明业务约束、设计原因及非显而易见的逻辑，不机械复述代码；修改行为时同步更新相关注释。
- 禁止静默吞异常、空 catch 或以默认成功结果掩盖失败；异常应按职责传播、转换、补偿或记录，保留必要的诊断上下文。
- 不得无关格式化、批量重命名或重构任务范围外的代码。

## 第八条 日志与可观测

- 结构化日志必须携带当前上下文中可用的 `traceId`、`deviceId`、`taskId`、`commandId`、`messageId`、`alarmId`；不记录密码、密钥、令牌与隐私数据。
- 日志级别与事件严重程度匹配，避免重复打印异常堆栈及高频无意义日志。
- 暴露 Actuator 健康检查与 Prometheus 指标；监控 MQTT 连接数、在线设备、接入 TPS、MQ 积压与失败、离线设备、任务成功率、指令超时率（PUBACK / 设备 ACK 分开）、告警数、WS 连接数。

## 第九条 测试与审查

- 测试先行、测试范围及独立验收按 `docs/workflow.md` 执行；单测可 mock 仓储；集成测试使用真实依赖（本项目为 Docker Compose 容器与 `deploy/tests` 验收脚本），不得用 mock 替代最终真实链路。
- 每个 Feature 完成需验证适用的编译、单测、集成测试、API 契约、迁移脚本、异常场景、状态机合法性、幂等与并发测试；最终全量 Maven 构建通过。
- 架构边界、依赖方向、循环依赖、Java 版本及其他可机械检查的工程约束，优先通过自动化测试或构建门禁执行；复用已有检查，新增工具遵循第一条。
- 已有自动化门禁必须执行，不得通过放宽规则、扩大豁免范围或排除失败模块掩盖违规；历史架构债务单独治理。
- 不能执行的检查写「未验证」；禁止删除或跳过失败测试、弱化断言、编造结果。
- Review 清单：符合 Spec / 不破坏模块边界 / 无循环依赖 / 无并发与重复消费问题 / 无资源泄漏 / 无 SQL 性能问题 / 无不必要抽象 / 异常场景覆盖 / 文档与契约已更新 / 无越界修改。
- 禁止虚假实现（固定返回值冒充业务、内存 Map 冒充持久化、本地线程模拟 MQTT、假 ACK、TODO 代替核心功能）。

## 第十条 冻结决策（任何 Agent 不得擅改）

1. MQTT 协议固定 3.1.1（业务模块不得依赖具体报文结构，差异封装在接入层）。
2. 设备认证：EMQX 内置数据库 + 用户名/密码 + Topic ACL + TLS；不用自定义 JWT，不建独立 HTTP Auth 服务。
3. 设备身份：`deviceId` + 随机密钥；凭证与用户账号凭证完全分离。
4. 设备 Topic 严格 ACL 隔离；平台服务独立凭证。
5. Broker PUBACK 与设备应用层 ACK 分开处理、分字段记录。
6. 任务 `DISPATCHED` = Broker PUBACK 已确认；`ACCEPTED` = 设备应用层 ACK 已确认；发布失败不得标记 `DISPATCHED`。
7. 告警采用 `conditionStatus`（系统维护）与 `handlingStatus`（人工驱动）双状态维度；自动恢复不覆盖人工处理；`RESOLVED` 需 `conditionStatus = RECOVERED`，`CLOSED` 需 `RESOLVED`；恢复后再次触发创建新告警实例。
8. 巡检记录查询属于 P0；基础用户认证与三种固定角色属于 P0。
9. 复杂权限（动态权限点、菜单/字段/数据范围、多租户）与统计报表属于 P1，不阻塞 P0。
10. 机器人导航由机器人端/模拟器负责，平台只做任务编排、指令下发与状态管理。

## 第十一条 变更纪律

- Spec 是已接受功能行为的唯一事实源；行为变更先建/改 `changes/CHG-*.md`，禁止先改代码后补规范。
- 变更分级、主规格合并、归档、提交与推送遵循 `AGENTS.md`。
- 变更不自动生效；同一变更同一时刻只允许一个写入者；修订需求后清除受影响的旧结论。
- 不改变既有规格的技术变更不得借重构之名修改业务行为或外部契约。

## 变更记录

| 日期 | 变更 | 依据 |
|---|---|---|
| 2026-12-17 | 初版建立 | PRD + SRS V1.1，Phase 0 |
| 2026-12-27 | 校准技术栈（区分现用与预留）、补强工程约束与编码规范、消除与 workflow 的重复规则 | 项目治理完善，用户明确授权；十项冻结决策保持不变 |
