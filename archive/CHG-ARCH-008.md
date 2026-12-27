# CHG-ARCH-008 平台 Maven 债务收口

基线 `aec95d7` 加 ARCH-007 已验收工作树。单 Agent。 当前阶段 已验收、已归档。

## 范围与方案

- 平台移除 JDBC starter、Redis starter、Flyway core/mysql、MySQL 驱动五个直接依赖。MySQL 相关运行能力由 infrastructure-mysql 提供；Redis 已由 infrastructure-redis 提供。
- 保留 Boot 装配、Flyway 资源路径、版本及现有运行契约。只改相关 POM、门禁清单与验收记录；无业务代码与迁移脚本改动。
- 先以现有精确门禁验证迁移仅产生已消失条目，再删除匹配的五条并复跑。回退只恢复本批 POM 和五条基线键。

## 验收

- AC-01 Maven 债务 5→0，字节码债务保持 0，门禁无新增。通过。
- AC-02 真实 MySQL 8 启动并迁移、登录；Redis 与遥测存储联验保持。通过。
- AC-03 Java 21 全量 clean verify 和门禁通过。通过。

## 当前交接

- HEAD `aec95d7` 加在途工作区；备份 `/tmp/arch008-PRMUyh4a`。已停止，待归档授权。
- `mvn -o -B -ntp -pl robot-architecture -am -Dtest=MavenDependencyGateTest -Dsurefire.failIfNoSpecifiedTests=false test`：预期红灯，5 条 STALE（`/tmp/arch008-before.log`）。
- Java 21 `mvn -o -B -ntp clean verify`（Mockito 显式 javaagent）：184 项通过，含门禁 16 项，零失败、错误、跳过（`/tmp/arch008-full.log`）。
- `python3 -B deploy/tests/auth_acceptance.py -v`：1/1，真实 MySQL/Flyway 登录与审计回滚（`/tmp/arch008-auth.log`）。
- `python3 -B deploy/tests/telemetry_acceptance.py -v`：1/1，真实 Redis/TDengine/RabbitMQ（`/tmp/arch008-telemetry.log`）。
- `git diff --check` 通过。独立 Docker 资源已回收。未提交或推送。
