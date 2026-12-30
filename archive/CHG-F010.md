# CHG-F010 巡检记录查询

> 已按单站单平台实例 MVP 合并并归档。生效规格见 [F010 v1](../specs/F010-patrol-record.md)，验收及生产上线前置条件见 [G6-03](../docs/g6-03-acceptance.md)。以下保留变更和验收记录。
主规格拟建 `specs/F010-patrol-record.md`。基线 新建。当前阶段 已按 MVP 合并归档。优先级 P0。单 Agent。

## 变更范围

- R-01 已确认且通过路线点位校验的 PATROL 成功结果，包含数值 `sample` 的每个点位生成一条采集记录。沿用已有 V1，不从在线遥测或历史数据回填；缺少采集值不造记录。
- R-02 沿用全角色只读契约。列表可按 taskId、deviceId、routeId、pointId、metric、start、end 筛选。start/end 各自可选，采用 ISO-8601 时刻及左闭右开 UTC 时间窗；同时提供时 start 必须早于 end。pageNum/pageSize 沿用全局标准。按 detectedAt、记录内部主键降序，稳定分页。
- R-03 详情按 recordId 定位；不存在 404，非法时间、分页或筛选值 400。保持统一响应及既有权限。
- 仅 G5-03，不涉及全接口验收、主规格合并或归档。

## 验收

| 编号 | 场景 | 预期 | 实际结果 |
| --- | --- | --- | --- |
| AC-01 | 两台设备真实执行及重连重投 | 记录关联任务、设备、路线和点位，数值与原始结果一致，重投无重复 | 通过。对照两设备的任务、点位原始样本；经 MQTT 重投原结果、平台重启和续派后每任务仍一条记录。[G6-02 故障矩阵](../deploy/README.md#g6-02--故障恢复) 复验平台重启后保留待调度任务，恢复执行后可查询唯一记录。 |
| AC-02 | 过滤、分页、详情及时间边界 | 稳定排序、正确总数；包含 start、排除 end；未知详情 404 | 通过。实测任务筛选、两页不重叠、详情及 start/end 等号边界，未知记录 404。 |
| AC-03 | 匿名、三角色与非法参数 | 匿名 401，三角色可读，错误参数 400 | 通过。三角色真实 JWT、匿名 401、非法起始时刻 400。 |

## 设计

- 接口归 rest-api，查询用例及端口归 patrol-application，SQL 归 infrastructure-mysql。指令结果适配已有完成点位事务内写入；`detectedAt` 为平台接收后完成点位的 UTC 时刻，原报文没有采集时间。metric 为 `sample`，result 为 COMPLETED。
- V1 record_id 唯一键使用任务、点位及指标确定性组合派生。锁定反馈指令及任务状态沿用原流程，写入失败整体回滚。同键重投维持首条记录。
- 不引入额外设计模式。已核对 Java/Spring 与可靠交付技能；先扩展真实模拟器联验，再实现。回退保留新增业务数据，旧版本仍可启动。

## 实现计划

- [x] T01 写入及查询 → 文件：应用、MySQL、REST ｜ 依赖：G3-04、G4-02 ｜ 覆盖：AC-01–03 ｜ 联验：dispatch_acceptance.py。

## 当前交接

- G5-03 验收通过。基线 `6757799` 加本批巡检记录差异。
- 红测：复用真实 HTTP 夹具请求旧 JAR 的巡检记录列表，403≠200（`/tmp/g503-route-red.log`）。保留夹具失败（`/tmp/g503-red4.log`、`/tmp/g503-final.log`）；修复显式编译及 EMQX 管理映射。
- Java 21 `mvn -o -B -ntp clean verify`（Mockito javaagent）：184 项通过，零失败／错误／跳过（`/tmp/g503-full.log`）。
- `python3 -B deploy/tests/dispatch_acceptance.py -v`：真实独立 EMQX/RabbitMQ/Redis/MySQL 8，1/1 通过（`/tmp/g503-independent.log`）。同一执行者独立复跑；`git diff --check` 通过。
- G6-03 复验 `dispatch_acceptance.py` 及 P0 权限矩阵通过。G6-02 的恢复切片见 [G6-02 故障矩阵](../deploy/README.md#g6-02--故障恢复)。F010 主规格 v1 已生效。

- MVP 交接：AC-01–03 的真实双机记录、重投幂等、分页时间边界及读权限均有证据。 见 [总验收](../docs/g6-03-acceptance.md)。等待单独合并授权。
