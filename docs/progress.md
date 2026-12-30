# 机器人巡检平台开发进度

当前会话维护。本文件只维护**当前状态索引**：阶段/目标状态、活跃 CHG、阻塞、待合并或归档事项、下一步入口。  
已接受行为见 `specs/`，变更细节见 `changes/CHG-*.md`；2026-12-27 之前的完整历史交接见 [archive/progress-history.md](../archive/progress-history.md)。

## 当前接管方式

默认单 Agent。新会话读 `AGENTS.md` → 本页索引 → `docs/goals.md` 目标行 → 对应 CHG「当前交接」；开始开发或验收前读 `docs/workflow.md`。历史交接与完整日志仅在追溯时读取。

## 阶段与目标状态

| 范围                  | 状态                             | 证据 / 备注                                                                            |
| ------------------- | ------------------------------ | ---------------------------------------------------------------------------------- |
| Phase 0 工程基线        | 已通过，已合并                        | `specs/phase0-foundation.md`、`specs/common-web.md`                                 |
| Phase 1 M1 设备接入     | G1-01–G1-06 通过                 | F001、F002、F011 已合并归档                                          |
| Phase 2 地图与巡检任务     | G2-01–G2-04 通过，已合并             | `specs/F003-map-point-route.md`、`specs/F004-plan-task.md`                          |
| Phase 3 可靠指令与调度     | G3-01–G3-04 通过，已合并             | `specs/F005-dispatch.md`、`specs/F006-command.md`                                   |
| Phase 4 遥测与告警       | G4-01–G4-04 通过                 | F007、F008 已合并归档                              |
| Phase 5 用户/推送/记录    | G5-01 至 G5-04 通过 | F009、F010、F012 已合并归档                                              |
| Phase 6–7 交付验收 / P1 | G6-01 通过，G6-02 故障恢复独立复验通过，G6-03 单站单平台实例 MVP 已收口，生产上线待验证 | [G6-03 功能矩阵与复验入口](g6-03-acceptance.md) |
| 架构纠偏 ARCH 系列        | ARCH-001–ARCH-008 验收通过、已归档     | 字节码与 Maven 债务均为 0；见 [ARCH-008](../archive/CHG-ARCH-008.md#当前交接)                    |
| SDD 文档治理 / 存量清理     | 已完成（2026-12-27）                | 治理三件套校准为单独授权变更，见 `docs/constitution.md` 变更记录；存量清理结果见 `archive/progress-history.md` |

## 活跃变更

当前无活跃 Feature CHG。F002、F007–F012 已按单站单平台实例 MVP 合并至 `specs/` 并归档至 `archive/`。

## 阻塞与待决策

[生产上线前置条件](g6-03-acceptance.md#生产上线前置条件)仍待验证，包括生产规模存量、收据淘汰与边界去重、部署级长稳切换。

## 下一步入口

G6-03 MVP 已验收并完成规格归档。交付排除项见[总验收记录](g6-03-acceptance.md#交付收尾核对)。生产上线和 P1 待另行授权。
