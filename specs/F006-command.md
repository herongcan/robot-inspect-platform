# 可靠指令

当前版本 v1。适用范围 平台向双协议设备下发指令并接收确认和结果。优先级 P0。所属 Feature F006。

## 已接受的规则

- 任务不存在或设备归属不符时拒绝提交，指令和 Outbox 均不新增。任一写入失败时整体回滚。同键同参返回原 commandId，异参返回 409。
- 已过期的新请求返回 400。待发送指令过期进入 TIMEOUT，过期或租约失效不得发布。重启后可恢复过期认领，发布结果未知时沿用原 commandId。
- 两种协议均以 Broker PUBACK 将指令推进至 SENT、任务推进至 DISPATCHED。合法设备 ACK 将指令推进至 ACKED、任务推进至 ACCEPTED。早到的应用反馈须等 PUBACK，重复结果不得重复写入终态。
- Q2 设备 ACK 默认等待 15 秒，超时后按原 commandId 指数退避重试，首次发送后最多重试 3 次，耗尽进入 TIMEOUT。等待时间和重试次数可配置。
- 沿用 MQTT 3.1.1、设备 ACL、状态矩阵及职责边界。
- 范围外 调度评分及遥测持久化。

## 验收

| 编号 | 场景 | 预期 | 验证与结果 |
| --- | --- | --- | --- |
| AC-01 | 任务与设备不匹配时提交指令 | 拒绝，指令与 Outbox 均无新增 | 通过。`command_acceptance.py` |
| AC-02 | 提交合法指令并注入 Outbox 插入故障 | 整体回滚，无孤儿记录 | 通过。`command_acceptance.py` |
| AC-03 | 同键并发重试及同键异参 | 同参返回原 commandId，异参 409 | 通过。`command_acceptance.py` |
| AC-04 | 两种协议真实下发，延迟或丢弃确认 | PUBACK 和应用 ACK 分开记录，有限重试沿用原 ID，过期不再发布 | 通过。`command_acceptance.py`、`OutboxClaimScenario` |

复现入口：见 `deploy/README.md`；脚本 `deploy/tests/command_acceptance.py` 与 `deploy/tests/OutboxClaimScenario.java`。
命令、计数与证据索引见 [CHG-F006 归档](../archive/CHG-F006.md)。

## 实现与交接

- 涉及文件 DeviceCommands.java、deploy/tests/OutboxClaimScenario.java。
- 指令与 Outbox 同事务提交，两级确认分开记录。
- [原始变更及验收记录](../archive/CHG-F006.md)
