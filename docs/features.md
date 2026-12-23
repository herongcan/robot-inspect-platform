# Feature 清单、依赖与开发顺序（Phase 0）

依据：PRD + SRS V1.1 §11.2、§13、§15。每个 Feature 的正式规格在 `changes/CHG-Fxxx.md` 中起草，验收合并后进入 `specs/Fxxx-<name>.md`。

## 1. Feature 清单

默认单 Agent 按目标执行。负责 Agent 列仅供按需协作时划分领域，非人员依赖。

| 编号 | 名称 | 优先级 | 负责 Agent | 依赖 | 里程碑 | 主规格（合并后） |
|---|---|---|---|---|---|---|
| F001 | 设备管理（档案、启停、状态、凭证接口） | P0 | B | F012（鉴权可后置联调，接口先冻结） | Phase 1 | `specs/F001-device-management.md` |
| F002 | 设备接入与协议适配（MQTT 3.1.1、EMQX 认证/ACL、DeviceAdapter） | P0 | A | F001（设备档案与凭证） | Phase 1 | `specs/F002-device-access.md` |
| F003 | 地图、区域、点位、路线管理 | P0 | B | F012 | Phase 2 | `specs/F003-map-point-route.md` |
| F004 | 巡检计划与任务管理（含任务状态机、任务点位） | P0 | C | F003 | Phase 2 | `specs/F004-plan-task.md` |
| F005 | 机器人任务调度（筛选、评分、并发控制、恢复） | P0 | C | F002、F004、F006 | Phase 3 | `specs/F005-dispatch.md` |
| F006 | 设备指令管理（指令状态机、PUBACK/ACK、超时重试、Outbox） | P0 | C（领域）+ A（接入） | F002 | Phase 3 | `specs/F006-command.md` |
| F007 | 实时数据采集与存储（RabbitMQ 消费、Redis、TDengine） | P0 | D | F002 | Phase 4 | `specs/F007-telemetry.md` |
| F008 | 告警引擎（规则、持续时间、去重、自动恢复、双状态、人工处理） | P0 | D | F007 | Phase 4 | `specs/F008-alarm.md` |
| F009 | WebSocket 实时推送 | P0 | D | F007、F008、F012 | Phase 5 | `specs/F009-websocket.md` |
| F010 | 巡检记录查询 | P0 | B/C | F004、F007 | Phase 5 | `specs/F010-patrol-record.md` |
| F011 | 机器人模拟器（多机器人、真实 MQTT、故障注入、两种协议） | P0 | E | F002（协议约定） | Phase 1 起并行 | `specs/F011-simulator.md` |
| F012 | 基础认证与权限（登录、JWT、三角色、用户管理、审计） | P0 | F | 无 | Phase 0/5 | `specs/F012-auth-rbac.md` |
| F013 | 统计报表 | P1 | D | F004、F007、F008 | Phase 7 | `specs/F013-report.md` |

> 说明：F012 虽列 Phase 5 验收，但安全基线（`common-security` 骨架）在 Phase 0/1 就要就位，否则其余接口无法加鉴权注解；F011 与 F002 同步起步用于验证接入闭环。

## 2. 推荐开发顺序（按 Phase）

1. **Phase 0（规范 + 基础工程）**：Constitution、架构/数据/API/消息契约、Maven 多模块骨架、Docker Compose（MySQL/Redis/EMQX/RabbitMQ/TDengine）、Flyway V1、Actuator、common-security 骨架。→ 基础设施一键起、空工程可编译。
2. **Phase 1**：F001 → F002 + F011（并行验证 MQTT 认证、ACL、心跳、在线状态、Redis 最新状态）。→ 真实 MQTT 接入闭环，认证失败/越权 Topic 被拒。
3. **Phase 2**：F003 → F004（任务状态机与点位记录）。
4. **Phase 3**：F006 → F005（指令先于调度：先有可靠指令通道，再做分配；DISPATCHED=PUBACK、ACCEPTED=应用层 ACK 可测）。
5. **Phase 4**：F007 → F008（遥测链路 → 告警双状态）。
6. **Phase 5**：F009、F010、F012 验收（WS 推送、巡检记录、三角色越权测试）。
7. **Phase 6**：质量与稳定性回归（重复/乱序/离线/超时/重启恢复/状态机/越权）。
8. **Phase 7（P1）**：F013 报表与更细权限。

## 3. 自动化验收计划（汇总）

- 每个 Feature：`mvn -pl <module> -am test` + 对应 AC 映射的测试类；集成测试用 Testcontainers（MySQL/Redis/RabbitMQ）；MQTT 用容器化 EMQX 或嵌入式 broker 验证真实 publish/subscribe（不得用本地线程伪造）。
- 状态机测试：任务/指令/告警人工处理所有合法与非法流转（非法返回 409）。
- 幂等/并发测试：重复 messageId、重复 ACK、重复调度同一任务/机器人、并发告警创建。
- 乱序测试：旧 sequence/旧时间戳不覆盖新状态。
- 恢复测试：服务重启后 PENDING/DISPATCHING 任务可恢复；指令发布结果不确定时按原 commandId 重试。
- 安全测试：无 Token 401、角色越权 403、设备越权 Topic 被 EMQX 拒绝、密钥不出现在日志与查询接口。
- 端到端：F011 模拟器多机器人 → 创建计划 → 调度 → 指令 PUBACK → ACK → 遥测 → 告警触发/恢复/人工处理 → WS 收到 → 巡检记录可查。
- 最终：全量 `mvn clean verify` 通过。

## 4. 尚待确认（不阻塞 Phase 0，写入对应 CHG 的未决问题并在定稿时拍板）

| # | 问题 | 归属 CHG | 建议默认 |
|---|---|---|---|
| Q1 | 设备离线判定超时阈值（心跳周期 × N） | CHG-F001 / F002 | 心跳 10s，30s 无心跳判离线，可配置 |
| Q2 | 指令 ACK 超时、重试次数、重试间隔 | CHG-F006 | ACK 超时 15s，重试 3 次，指数退避，可配置 |
| Q3 | 任务允许跳过的点位策略（SKIPPED 的判定条件） | CHG-F004 | 仅当设备上报点位失败且策略允许跳过时标记 SKIPPED |
| Q4 | 删除地图/点位/路线/计划时的级联限制 | CHG-F003 / F004 | 被路线/任务/计划引用的资源禁止删除（422/409） |
| Q5 | 调度评分权重与距离/电量/能力/负载各分数归一化公式 | CHG-F005 | 按 PRD 示例权重 0.35/0.25/0.25/0.15，配置化 |
| Q6 | 告警持续时间判定窗口（去抖、恢复阈值是否必须） | CHG-F008 | 按规则 `duration_seconds`；恢复阈值可选，缺省用触发阈值反向比较 |
| Q7 | 用户密码策略、JWT 过期与刷新策略 | CHG-F012 | 访问令牌 2h，不引入刷新令牌（MVP），密码最小长度 8 |
