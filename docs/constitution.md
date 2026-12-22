# 项目宪法（Constitution）

项目：智能巡检机器人管理平台（robot-inspection-platform）。依据：PRD + SRS V1.1。
本文件长期有效；后续每份变更的设计与审查都逐条对照本文件。修改本文件需主 Agent 审核并记录变更记录。

## 第一条 技术栈与版本
- Java 21、Spring Boot 3.x、Maven 多模块、MyBatis-Plus、MySQL 8.x、Redis 7.x、EMQX、RabbitMQ、TDengine、Spring WebSocket、XXL-Job、Springdoc OpenAPI、Flyway、Spring Security + JWT、Docker Compose、SLF4J + Logback、Actuator + Prometheus、JUnit 5 + Mockito + Testcontainers。
- 使用稳定版本，不追新；依赖版本集中管理（`dependencyManagement`）；无理由不得引入额外中间件或依赖。
- 所有基础设施必须提供 Docker Compose 本地启动方案；EMQX 版本固定并写入配置。

## 第二条 架构边界
- MVP 为模块化单体：`robot-platform`（核心业务）+ `robot-gateway`（设备接入）+ `robot-simulator`（模拟器）；WebSocket 集成在 `robot-platform`。
- 分层：Controller 只做协议转换与校验 → Application 编排 → Domain 规则 → Infrastructure 实现。Controller 不写业务，Domain 不依赖 HTTP/MQ 类型。
- 禁止循环依赖、跨模块直接访问他域 Mapper、在业务 Service 中 if/else 判断厂商或协议。
- 禁止为目录结构过度抽象；不得无理由拆分微服务。

## 第三条 设计模式纪律
- 无变化点不套模式，单一稳定实现用普通方法。
- 有变化点才选型，且必须写入变更的「设计模式选型」小节（变化点 → 模式 → 装配 → 放弃的替代方案）。
- 设备适配按 `protocolType` 走**策略 + 注册表**（`List` 注入按 `type()` 建索引，启动期拒绝重复/缺失）；评分策略同理，MVP 仅 `DefaultRobotDispatchStrategy`，权重配置注入。
- 状态流转（任务、指令、告警人工处理）用显式状态机校验，禁止在多处 Service 直接改状态字段。
- 未知类型/未知编码必须显式失败，不返回 null、空结果或原始敏感值。

## 第四条 数据规范
- 主键统一 `BIGINT`；业务 ID（deviceId、taskId、commandId 等）与主键分离。
- 统一 `created_at` / `updated_at`；需并发控制的表带 `version`。
- 状态字段用明确字符串枚举值，禁止 MySQL ENUM；高频查询字段建索引；重要业务关联建唯一约束。
- 时间统一 UTC 存储，API 明确时间格式；数据库变更一律走 Flyway，表结构由设计文档与迁移脚本共同管理。
- MySQL 存业务数据，TDengine 存高频遥测；禁止把高频遥测全部写进 MySQL。
- 多步写入在事务内；不假设本地事务覆盖远程调用或 MQ；缓存必须 TTL、写后失效。

## 第五条 可靠性与一致性
- 消息：重要消息持久化、消费 ACK、有限重试、死信队列、消费者幂等。
- 调度：Redis 锁只做协调，数据库最终一致性兜底（CAS 乐观锁 + 状态机 + 唯一约束 + 资源占用状态）。
- 指令：先持久化再发送，Outbox / 可靠发布；`commandId` 全局唯一；发布结果不确定时用原 `commandId` 重试，禁止无条件新建指令；过期指令不重放。
- 告警：持续时间与恢复判定必须有持久化依据，不得只靠本地内存；同一次活动告警防重由数据库唯一约束或可靠并发控制保证。
- 设备状态更新必须防乱序（sequence / 事件时间比较）；服务重启后关键状态可恢复。

## 第六条 安全
- API：JWT 访问令牌 + Spring Security；ADMIN / OPERATOR / VIEWER 三种固定角色，接口级权限校验；BCrypt 存密码，禁止明文；管理员账号通过环境变量或初始化脚本创建，不写默认密码。
- 设备：MQTT 3.1.1 + TLS；EMQX 内置数据库 + 用户名/密码认证；`username = clientId = deviceId`；随机高强度密钥，仅注册/轮换时展示一次；数据库只存凭证元数据；支持轮换与吊销；停用即阻断连接。
- Topic ACL 严格隔离：设备只能发布自己的 heartbeat/telemetry/status/event/command/ack/command/result，只能订阅自己的 command；平台使用独立凭证，不复用设备凭证。
- 密钥、令牌、密码不进代码库、不进日志；所有输入在边界校验；错误响应不暴露堆栈。

## 第七条 接口规范
- RESTful，统一前缀 `/api/v1`；统一响应 `{code, message, data, traceId}`；分页 `pageNum/pageSize` → `{total, records}`。
- 接口契约以 `docs/api-contract.md` 与 OpenAPI 为准，冻结后不得擅自改动；确需修改先改契约文档与对应变更。
- 错误码语义化，状态非法（如未恢复就 resolve）必须拒绝并给出明确原因。

## 第八条 日志与可观测
- 结构化日志必须携带可用的 `traceId`、`deviceId`、`taskId`、`commandId`、`messageId`、`alarmId`；不记录密码、密钥、令牌与隐私数据。
- 暴露 Actuator 健康检查与 Prometheus 指标；监控 MQTT 连接数、在线设备、接入 TPS、MQ 积压与失败、离线设备、任务成功率、指令超时率（PUBACK / 设备 ACK 分开）、告警数、WS 连接数。

## 第九条 测试与审查
- 先写能发现错误的测试，再改代码；单测 mock 仓储，集成测试用真实依赖（Testcontainers / 容器）；不得用 mock 替代最终真实链路。
- 每个 Feature 完成需：编译、单测、集成测试、API 契约、迁移脚本、异常场景、状态机合法性、幂等与并发测试；最终全量 Maven 构建通过。
- 不能执行的检查写「未验证」；禁止删除失败测试或编造结果。
- Review 清单：符合 Spec / 不破坏模块边界 / 无循环依赖 / 无并发与重复消费问题 / 无资源泄漏 / 无 SQL 性能问题 / 无不必要抽象 / 异常场景覆盖 / 文档与契约已更新。
- 禁止虚假实现（固定返回值、内存 Map 冒充持久化、本地线程模拟 MQTT、假 ACK、TODO 代替核心功能）。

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
- Spec 是唯一真相源：行为变更先建/改 `changes/CHG-*.md`，验收通过且任务包含合并才写回 `specs/` 升版本并归档；禁止先改代码后补规范。
- 变更不自动生效；同一变更同一时刻只一个写入者；修订需求后清除受影响的旧结论。

## 变更记录
| 日期 | 变更 | 依据 |
| --- | --- | --- |
| 2026-12-17 | 初版建立 | PRD + SRS V1.1，Phase 0 |
