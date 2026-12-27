# CHG-ARCH-006 Telemetry 与上行收据归属

基线 `aec95d7` 及 ARCH-005 已验收工作树。当前阶段 已验收、已归档。单 Agent。

## 范围

- 遥测查询移入 rest-api；应用接口与用例归 telemetry-application；TDengine 与 Redis 存储适配归 infrastructure-telemetry。批量监听和标准上行收据监听移至 uplink-api；收据 SQL 归 infrastructure-mysql。平台仅保留相关装配。
- 冻结原 REST、队列、消息、SQL 数据形状、幂等边界与缓存判序。保留先写 TDengine、再更新 Redis 的顺序。不迁移已验收 Alarm 或其他业务消费者；不修改规则或扩大债务清单。
- 允许修改上述模块、平台装配、根 POM、验收夹具、精确债务表和交接文档。端口在 Application，接口不能依赖持久化实现；基础设施只能实现应用端口。使用现有架构门禁及真实依赖复验。
- 回退只恢复本批文件和对应债务行，保留其余在途成果。无 schema 迁移。技能：Java/Spring、分布式可靠交付。

## 验收

| AC | 条件 | 实际 |
| --- | --- | --- |
| AC-01 | 查询、消费和持久化归属正确，模块无环，门禁只删除已消失条目 | 通过。原门禁仅报 15 条唯一 STALE，未报新增或扩大。仅删除 TelemetryStore、TelemetryController、TelemetryDelivery、NormalizedUplinkConsumer 的消失条目；字节码 24→9，Maven 5 不变。门禁 16/16。 |
| AC-02 | 真实 Redis/TDengine/RabbitMQ 查询、批写、重投与顺序保持 | 通过。telemetry_acceptance.py 1/1（19.065s），保留 HTTP 查询、批写、重投、TTL、乱序及窗口聚合。 |
| AC-03 | 真实 MQTT 上行去重、死信及队列隔离得到保留 | 通过。uplink_acceptance.py 1/1（30.433s），保留 MQTT 六类上行、收据幂等、消费故障进死信及心跳隔离。 |
| AC-04 | 失败基线、独立联验和 Java 21 clean verify | 通过。前序应用缺少 TelemetryService 红测，迁移后同一夹具通过。Java 21 全量 184 项通过，零失败、错误、跳过。 |

先用真实遥测验收夹具断言目标应用入口缺失，迁移后复跑同一场景。通过后更新进度并停止。

证据：工作区快照 /tmp/arch006-1jjqHQHA（已跟踪差异与未跟踪文件）。红测 /tmp/arch006-red.log、门禁收缩前 /tmp/arch006-before.log、全量 /tmp/arch006-full.log。验收命令见最新交接。本批未修改 Alarm 和其他业务流程。
