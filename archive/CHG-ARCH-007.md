# CHG-ARCH-007 平台字节码债务清零

基线 `aec95d7` 与已验收 ARCH-006 工作树。单 Agent。 当前阶段 已验收、已归档。

## 范围与方案

- 迁移六个类对应的 9 条精确键：DispatchTicker Bean 与定时方法、PatrolDispatch Bean、AlarmDelivery.consume、CommandAuthorization.authorize、CommandDelivery.feedback/send、UplinkConsumer.consume/lookup。
- 消息入口与定时适配归 `uplink-api`；跨域分配编排归 `patrol-application`，仅调用 CommandDispatcher 端口。平台仅装配。保留分配和 Outbox 在同一 REQUIRED 事务、原 API/MQ、启用开关和调度周期。仅移动 Alarm 消费入口。
- 允许修改 Patrol application、uplink-api、平台装配及定向测试、字节码 Ratchet、此 CHG 和进度。禁止反向依赖及新增豁免。Maven 债务清单不动。
- 仅在门禁报告已消失的精确键后删除。回退使用本批文件快照，不动其他在途改动。遵循 Java/Spring 事务与分布式交付技能。
- AC-01 9 条字节码债务清零且无新增，Maven 5 条不变。AC-02 分配、Outbox 和原消息／定时行为保持。AC-03 红绿证据、真实依赖联验及全量构建。

## 当前交接

- AC-01 通过。字节码 9→0；Maven 5 不变。现场备份 `/tmp/arch007-qP96Inf5`，保留全部在途改动。
- 红测：`mvn -o -B -ntp -pl robot-platform -am -Dtest=PatrolDispatchTest -Dsurefire.failIfNoSpecifiedTests=false test` 缺少新应用类（`/tmp/arch007-red.log`）。
- `mvn clean verify` 收缩前 9 条 STALE、无新增或扩大（`/tmp/arch007-before.log`）；首次零债务自检失败（`/tmp/arch007-full.log`），改为校验生产字节码导入完整性，精确比对保持。
- AC-02 通过。`python3 -B deploy/tests/uplink_acceptance.py -v` 1/1（`/tmp/arch007-uplink.log`）；`python3 -B deploy/tests/alarm_handling_acceptance.py -v` 1/1（`/tmp/arch007-alarm-adapter.log`）；`python3 -B deploy/tests/dispatch_acceptance.py -v` 1/1（`/tmp/arch007-dispatch.log`）。
- AC-03 通过。Java 21 `mvn -o -B -ntp clean verify -DargLine="-javaagent:$HOME/.m2/repository/org/mockito/mockito-core/5.17.0/mockito-core-5.17.0.jar"` 184/184，门禁 16/16（`/tmp/arch007-independent.log`）；`git diff --check` 通过。
- 已停止，复验环境已回收；下一批 ARCH-008（5 条 Maven 债务）。未提交、推送、合并或归档。
