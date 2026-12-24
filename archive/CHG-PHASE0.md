# CHG-PHASE0 公共工程和集成环境

主规格 specs/phase0-foundation.md。基线 新建。当前阶段 开发中。优先级 P0。负责 Agent 主。

## 变更范围

- 按 docs/features.md 第 2 节建立公共工程。R-01 Java 21 多模块，平台与网关独立启动，模拟器独立构建。R-02 本机可启动五项依赖，固定 EMQX，默认仅本机映射端口，TLS、凭证不得进库。R-03 Flyway V1 建立 18 张表，V2 初始化固定角色。R-04 健康检查可访问，其余默认拒绝匿名。
- 保留宪法与全局契约。无业务实现、无生产部署。F001/F002 的管理面、设备证书与 ACL 行为另按对应 CHG 验收，F012 实现用户授权。单机验证不构成生产容量承诺。

## 验收与交接

| 编号 | 场景 | 预期 | 实际结果 |
|---|---|---|---|
| AC-01 | Java 21 全量 clean verify | Maven reactor 无循环且通过，三个部署单元均参与 | 8 个模块构建通过 |
| AC-02 | Compose 校验并启动 | 五项依赖真实可用，EMQX 版本固定，未开启匿名明文接入 | 五容器健康、匿名拒绝 |
| AC-03 | 空 MySQL 连续迁移两次 | 首次 18 张业务表、三角色、无默认用户，再次无重复变更 | 18 表、三角色、0 用户，二次无迁移 |
| AC-04 | 平台与网关启动 | 健康端点 200，未认证请求受保护，Prometheus 接入 | 健康 UP、匿名 401，授权读取未验证 |

## 设计

- 模块边界与类设计按 docs/architecture.md 第 3 节。父 POM 管理 BOM 和版本，按功能增加模块。公共引导不含领域规则。
- 迁移按 docs/data-model.md。统一 BIGINT 自增、单独业务键、UTC，显式索引。按序前滚修正，已运行迁移不回改。并发迁移由 Flyway 协调。初始化不写用户口令。
- 设计模式选型：无。已读取 java-spring-patterns、distributed-microservice-architect。单机依赖隔离，故障不放开认证，不连接生产资源。
- 测试策略：先运行结构与迁移约束检查，再运行 Maven、Compose、隔离实例复跑和 HTTP 探测。

## 实现计划

- [x] T01 Maven 和启动骨架 → pom.xml、各模块 POM、启动类 ｜ 依赖 无 ｜ AC-01/04 ｜ 失败测试 test_reactor、匿名端点测试
- [x] T02 Compose 配置 → deploy/ ｜ 依赖 无 ｜ AC-02 ｜ 失败测试 test_compose
- [x] T03 初始化迁移 → deploy/mysql/migration/ ｜ 依赖 数据模型 ｜ AC-03 ｜ 失败测试 test_schema

涉及文件、命令、结果与下一步见后续执行记录。未合并。

## 2026-12-20 实施证据

- 首次 python3 -B deploy/tests/test_foundation.py 三项均因相应文件不存在而失败。加入父子 POM、测试后，首次 Maven 测试因缺少 SpringBootConfiguration 失败。后续补齐启动类、部署和迁移。文件范围为根与模块 pom.xml、robot-{platform,gateway}/src、deploy/ 下的测试、脚本、文档、EMQX、Compose 与迁移。运行材料不入库。
- AC-01 在 Java 21.0.9、Maven 3.9.9 执行 mvn clean verify，8 个 reactor 项目成功，两个启动边界测试通过。模拟器与安全功能独立验收。
- AC-02 Docker Compose 的五个容器均 healthy。EMQX 5.8.8 来自 docker.m.daocloud.io/emqx/emqx，原 CLI 探针在容器内无法 ping，改用容器 /status 确认运行并由外部真实 TLS 客户端复测。TLSv1.2 下匿名 MQTT 3.1.1 CONNECT 被拒绝，CONNACK 20020004。
- AC-03 平台连续启动两次，空库应用两次迁移，第二次 No migration necessary。MySQL 独立查询确认 UTC +00:00、18 张业务表、三角色、0 个用户，版本 1/2 成功。
- AC-04 两次平台及一次网关实体进程的健康结果均 UP，匿名访问 /actuator/prometheus 和 /api/v1/devices 各返回 401。受权访问 Prometheus 待 F012。
- 复现见 deploy/README.md。待主工程复跑及独立交接，不写主规格。未验证部分不作为业务验收证据。
- 集成脚本复跑：显式设 JAVA_HOME 后执行 bash deploy/tests/smoke.sh 成功，包含 3 个结构检查、实际 TLS 握手、匿名拒绝、三次进程启动与重启幂等检查。运行时生成的本地凭据、证书与日志不交付。
