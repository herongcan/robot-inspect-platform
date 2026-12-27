# 机器人分配、评分与恢复

当前版本 v1。适用范围 手动与自动分配、多机巡检及恢复。优先级 P0。所属 Feature F005。

## 已接受的规则

- 候选设备须在目标地图、在线、空闲、未被占用，电量达标并具备全部非 GENERAL 点位要求的能力。在线水位和电量须属于当前凭证代次。无候选时任务保持 PENDING。
- Q5 默认按距离、电量、能力、负载分别加权 0.35、0.25、0.25、0.15，权重可配置。距离分为 1/(1+最近一次成功巡检终点至首点的欧氏距离)，位置未知计零。其余依次用电量比例、能力覆盖率、1/(1+最近一小时任务量)。同分按 deviceId 升序。
- 同一任务和同一设备各只能有一份有效占用。并发争抢或锁失效不得重复分配。任务分配、占用及指令须同时生效。
- 按任务和指令 ID 关联巡检结果，最终结果按路线顺序包含位置、行程和采样。核对点位并确认终态后释放占用。断线或确认耗尽且执行结果未知时保留占用。
- 重启可恢复待调度和已分派任务。重连补交未确认结果，重复接令按 commandId 复用结果。
- 沿用 MQTT 3.1.1、设备 ACL、状态矩阵及职责边界。
- 范围外 独立实时进度流和遥测持久化。

## 验收

| 编号 | 场景 | 预期 | 验证与结果 |
| --- | --- | --- | --- |
| AC-01 | 固定样本与无候选 | 分数及并列结果可复算，无候选保持待调度 | 通过。`dispatch_acceptance.py`、`DefaultRobotDispatchStrategyTest` |
| AC-02 | 多任务争抢同一设备，Redis 锁中途失效 | MySQL CAS 与唯一占用约束只允许一次分配 | 通过。`dispatch_acceptance.py`、`PatrolDispatchTest`（未直接注入 Redis TTL 到期） |
| AC-03 | 多机导航、点位采集、任务终态 | 按任务与指令 ID 关联进度，可靠释放占用 | 通过。`dispatch_acceptance.py` |
| AC-04 | 模拟器断线及平台重启 | 不因断线认定任务结束，重连同步且待执行记录可恢复 | 通过。`dispatch_acceptance.py`（未单独注入 Redis TTL 到期或模拟器执行中掉电） |

复现入口：见 `deploy/README.md`；脚本 `deploy/tests/dispatch_acceptance.py`。命令、计数与证据索引见
[CHG-F005 归档](../archive/CHG-F005.md)。

## 实现与交接

- 涉及文件 DefaultRobotDispatchStrategy.java、PatrolDispatch.java、DefaultRobotDispatchStrategyTest.java。
- Redis 只协调扫描，数据库 CAS 和唯一占用约束防重复分配。
- [原始变更及验收记录](../archive/CHG-F005.md)
