# 可靠指令

当前版本 v1。适用范围 平台向双协议设备下发指令并接收确认和结果。优先级 P0。所属 Feature F006。

## 已接受的规则

- 任务不存在或设备归属不符时拒绝提交，指令和 Outbox 均不新增。任一写入失败时整体回滚。同键同参返回原 commandId，异参返回 409。
- 已过期的新请求返回 400。待发送指令过期进入 TIMEOUT，过期或租约失效不得发布。重启后可恢复过期认领，发布结果未知时沿用原 commandId。
- 两种协议均以 Broker PUBACK 推进 DISPATCHED，合法设备 ACK 推进 ACCEPTED。早到的应用反馈须等 PUBACK，重复结果不得重复写入终态。
- Q2 设备 ACK 默认等待 15 秒，超时后按原 commandId 指数退避重试，首次发送后最多重试 3 次，耗尽进入 TIMEOUT。等待时间和重试次数可配置。
- 沿用 MQTT 3.1.1、设备 ACL、状态矩阵及职责边界。
- 范围外 调度评分及遥测持久化。

## 验收

| 编号 | 场景 | 预期 | 测试或手工验证证据 |
| --- | --- | --- | --- |
| AC-01 | 任务与设备不匹配时提交指令 | 拒绝，指令与 Outbox 均无新增 | 通过。真实 MySQL/HTTP 验证未知任务 404、任务设备不匹配 409。 |
| AC-02 | 提交合法指令并注入 Outbox 插入故障 | 整体回滚，无孤儿记录 | 通过。MySQL CHECK 拒绝 Outbox 写入，返回 500，指令表未多出记录。 |
| AC-03 | 同键并发重试及同键异参 | 同参返回原 commandId，异参 409 | 通过。同键并发返回相同 commandId，异参 409。有效期已过的新请求 400。 |
| AC-04 | 两种协议真实下发，延迟或丢弃确认 | PUBACK 和应用 ACK 分开记录，有限重试沿用原 ID，过期不再发布 | 通过。真实双协议 PING、独立 PUBACK/设备 ACK、无 ACK 时原 ID 重投三次后 TIMEOUT、重连接续及早到反馈经真实依赖验证；过期与租约失效由 `OutboxClaimScenario` 验证禁止发布。 |

复现命令或步骤 Java 21 下执行 `mvn -o -B -ntp clean verify`、`python3 -B deploy/tests/command_acceptance.py -v`。

## 实现与交接

- 涉及文件 DeviceCommands.java、deploy/tests/OutboxClaimScenario.java。
- 指令与 Outbox 同事务提交，两级确认分开记录。
- [原始变更及验收记录](../archive/CHG-F006.md)
