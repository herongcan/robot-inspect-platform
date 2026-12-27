# 地图、区域、点位与路线

当前版本 v1。适用范围 管理员维护地图资源和路线，三角色查询。优先级 P0。所属 Feature F003。

## 已接受的规则

- G2-01 新增地图、区域和点位资源管理。沿用 `docs/api-contract.md` §4.3 的路径、统一响应、分页与三角色权限。ADMIN 可写，三个角色可读。拒绝访问不得产生业务写入。
- R-01 资源使用独立业务 ID。区域属于地图；点位属于地图，可关联同地图的区域。非法点位类型与跨地图关联拒绝。资源启停不物理删除数据。
- R-02 G2-02 新增有效路线。路线至少含一个点位，按请求顺序保存，同一地图内点位不重复。失效点位不可加入，整条路线和点位关联同事务提交。
- Q4 已由用户确认：允许删除未被引用的资源；被引用时返回 409；禁止级联删除。地图引用检查覆盖区域、点位、路线及设备；区域检查点位；点位检查路线及任务点位；路线检查计划及任务。删除接口使用各资源详情路径的 DELETE，仅 ADMIN 可调用。
- 范围外 计划和任务生成。

## 验收

| 编号 | 场景 | 预期 | 验证与结果 |
| --- | --- | --- | --- |
| AC-01 | ADMIN 创建、编辑、查询并启停地图、区域和点位 | 重启后字段、归属与状态保持，分页结果一致 | 通过。`patrol_acceptance.py`、`PatrolResourcesTest` |
| AC-02 | 错误点位类型、跨地图区域、目标不存在 | 拒绝，无部分更新 | 通过。`patrol_acceptance.py` |
| AC-03 | 匿名、VIEWER、OPERATOR 尝试写入 | 分别 401、403、403，无业务副作用，已登录三角色可读 | 通过。`patrol_acceptance.py` |
| AC-04 | 删除未引用资源，再请求删除被引用资源 | 前者删除成功；后者 409，资源、引用和关联均保留 | 通过。`patrol_acceptance.py` |
| AC-05 | 创建顺序明确的路线，另提交重复、跨地图或失效点位 | 正常路线按序读取；无效请求整笔拒绝 | 通过。`patrol_acceptance.py`、`PatrolRoutesTest` |

复现入口：见 `deploy/README.md`；脚本 `deploy/tests/patrol_acceptance.py`。命令、计数与证据索引见
[CHG-F003 归档](../archive/CHG-F003.md)。

## 实现与交接

- 涉及文件 PatrolResources.java、PatrolRoutes.java、PatrolResourceController.java。
- 引用冲突拒绝删除。
- [原始变更及验收记录](../archive/CHG-F003.md)
