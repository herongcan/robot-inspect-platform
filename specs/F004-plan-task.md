# 巡检计划、任务与状态机

当前版本 v1。适用范围 计划触发、任务生成及任务和点位状态转换。优先级 P0。所属 Feature F004。

## 已接受的规则

- R-01 G2-03 计划按 UTC cron、手动触发或任务创建生成待调度任务。启用计划和有效路线是触发前提。固定到毫秒的调度键用于合并同一计划同一时刻的并发触发。
- R-02 保存有序点位快照并与任务原子提交。Q4 删除未引用的计划，已有任务引用则返回 409，禁用不影响既有快照。
- R-03 G2-04 按全局任务状态矩阵及点位转换约束拒绝非法转移。设备状态转换由内部可信事件驱动。预调度任务可取消；需要设备确认的控制只能由后续指令链路确认。
- R-04 Q3 按保守口径，只有已上报失败且任务策略明确允许时可跳过。默认不允许。完成任务前检查全部点位完成或获准跳过。
- 范围外 设备指令传输。需设备确认的 HTTP 控制当前返回 409。

## 验收

| 编号 | 场景 | 预期 | 验证与结果 |
| --- | --- | --- | --- |
| AC-01 | 手动创建、触发计划及到时触发 | 三种入口生成 PENDING，路线快照顺序一致 | 通过。`patrol_acceptance.py`、`PatrolTasksTest` |
| AC-02 | 并发触发同一计划同一时刻、停用、删除被引用计划 | 仅一项任务，停用不生成，删除 409 | 通过。`patrol_acceptance.py` |
| AC-03 | 任务和点位合法、非法转换，并发改写 | 仅合法转换成功，冲突拒绝且无部分写 | 通过。`patrol_acceptance.py`、`PatrolStateTest` |
| AC-04 | 暂停、恢复、取消及跳过边界 | 保留设备确认语义，未获准跳过不满足完成条件 | 通过。`patrol_acceptance.py`、`PatrolStateTest` |

复现入口：见 `deploy/README.md`；脚本 `deploy/tests/patrol_acceptance.py`。命令、计数与证据索引见
[CHG-F004 归档](../archive/CHG-F004.md)。

## 实现与交接

- 涉及文件 PatrolTimer.java、PatrolTasks.java、PatrolState.java、V7__patrol_schedule_and_snapshot.sql。
- 同计划同毫秒去重。
- [原始变更及验收记录](../archive/CHG-F004.md)
