# CHG-F006 可靠指令

主规格 `specs/F006-command.md`。基线 新建。当前阶段 待验收。优先级 P0。负责 Agent C。

## 变更范围

- 目标：G3-01 指令持久化，G3-02 双协议收发与两级确认。
- 保留项：MQTT 3.1.1、设备 ACL、已接受的状态矩阵及职责边界。遥测持久化留 Phase 4。

## 验收与交接

| 编号 | 场景 | 预期 | 实际结果 |
| --- | --- | --- | --- |
| AC-01 | 任务与设备不匹配时提交指令 | 拒绝，指令与 Outbox 均无新增 | 通过。真实 MySQL/HTTP 验证未知任务 404、任务设备不匹配 409。 |
| AC-02 | 提交合法指令并注入 Outbox 插入故障 | 整体回滚，无孤儿记录 | 通过。MySQL CHECK 拒绝 Outbox 写入，返回 500，指令表未多出记录。 |
| AC-03 | 同键并发重试及同键异参 | 同参返回原 commandId，异参 409 | 通过。同键并发返回相同 commandId，异参 409。有效期已过的新请求 400。 |
| AC-04 | 两种协议真实下发，延迟或丢弃确认 | PUBACK 和应用 ACK 分开记录，有限重试沿用原 ID，过期不再发布 | 通过。真实双协议 PING、独立 PUBACK/设备 ACK、无 ACK 时原 ID 重投三次后 TIMEOUT、重连接续及早到反馈经真实依赖验证；过期与租约失效由 `OutboxClaimScenario` 验证禁止发布。 |

## 设计（Plan，按需填写）

- 指令和 Outbox 同 MySQL 事务提交。按记录租约认领发送，重启恢复已过期租约。结果不确定按原 commandId 重试。Broker PUBACK 才推进 DISPATCHED，合法设备 ACK 才推进 ACCEPTED。早到 ACK 必须等待 PUBACK 证据后应用。Q2 已确认，应用 ACK 默认 15 秒，首次后最多重试 3 次，指数退避，可配置。
- 测试策略：先写失败反例，再在隔离环境以真实依赖独立复跑。

## 实现计划（Tasks）

- [x] T01 持久化与幂等反例 ｜ 文件：`robot-platform/`、`deploy/mysql/migration/` ｜ 覆盖：AC-01、AC-02 ｜ 先写失败测试：outboxFailureRollsBackCommand
- [x] T02 双协议联验与恢复 ｜ 文件：`robot-platform/`、`robot-gateway/`、`robot-simulator/`、`deploy/tests/` ｜ 依赖：T01 ｜ 覆盖：AC-03、AC-04 ｜ 先写失败测试：applicationAckCannotSubstitutePuback

独立复验（2026-12-24 收口）：Java 21 `mvn -o -B -ntp clean verify`，112 项通过，零失败、错误或跳过；隔离 EMQX、RabbitMQ、Redis 与一次性 MySQL 8 下，`python3 -B deploy/tests/command_acceptance.py -v` 通过（1 组，14.399s），`dispatch_acceptance.py -v` 通过（1 组，78.581s），`git diff --check` 通过。第一层 PUBACK 与第二层设备 ACK 分字段记录，无 ACK 重投沿用原 commandId。未合并主规格。

### G3-01 发送前认领验收

真实 MySQL 场景先以缺少 `claim()` 失败，再验证过期信号和并发认领。过期 `CREATED` 行事务内进入 `TIMEOUT`，只认领已到可用时间且未过期的行，认领后进入 `SENDING`，仍未发布。G3-02 必须在真实发布前再次检查有效期，并补齐租约、确认和重试。没有为此认领方法启动后台消费者。

### G3-02 实现

- 启用指令后，平台轮询认领，经 RabbitMQ RPC 调用网关。网关在 Paho QoS 1 发布前向平台复核租约版本和设备资格，复核后再比较时钟。同步 QoS 1 发布完成才回报 PUBACK。
- 模拟器以独立协议字段解码，按 commandId 原子落盘接受与执行结果。ACK 和结果经独立上行 Topic 投递，并由 RabbitMQ 确认。平台分字段记录，先到的应用反馈等 PUBACK 后再推进业务状态。同一 commandId 的重复结果不会重复写终态。
- 无设备 ACK 时仍以原 commandId 重试。认领、状态和恢复时间持久化。Q2 由 `robot.command.ack-seconds` 与 `robot.command.max-retries` 控制，默认 15 秒和 3 次，ACK 超时后附指数退避。结果不明的 MQTT 发布依靠发送租约恢复。
