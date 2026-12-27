# 机器人巡检平台开发进度

当前会话维护。仅记录分工、依赖与进度。已接受行为见 specs/，变更草稿见 changes/。

## 当前接管方式

默认单 Agent。最新状态见文末。下方按日期保留历史记录，旧窗口分工、暂停说明和下一步仅代表当时状态，不再作为派工或恢复指令。

## 当前里程碑

| 范围 | 进度 | 下一项检查 |
|---|---|---|
| Phase 0 | 已完成 | 真实五容器、V1/V2、启动与 smoke 验收已有记录 |
| Phase 1 / M1 | 已通过（G1-01–G1-06） | G1-06 与 M1-01–M1-05 全部通过；Phase 2 沿用相关验收证据 |
| Phase 2 | 已通过（G2-01–G2-04） | 地图、路线、计划与任务状态机验收通过；`patrol_acceptance.py` 一组通过 |
| Phase 3 | 已通过并收口 | 112 项构建测试与两组真实依赖联验通过，覆盖边界与恢复证据见 2026-12-24 收口记录；G4-01 尚未启动 |
| Phase 4–7 | 未启动 | 按 `docs/features.md` 的依赖顺序推进；P1 不阻塞 P0 |

## 主 Agent 验收记录

- 起始基线仅有设计、约定和模板。未初始化 Git 或创建工作树。
- Maven 3.9.9 默认使用 Java 23。构建进程使用 `JAVA_HOME="/Applications/IntelliJ IDEA.app/Contents/jbr/Contents/Home" mvn -v`，已确认 Java 21.0.9。未改系统默认值。
- Docker Compose v5.1.3 可执行。已启动 Docker Desktop，隔离环境下全部五项依赖健康。
- 规格审核与功能验收分开记录。实现前核对基线、匹配技能，先写失败测试。验收时独立重跑用例并按 AC 核对证据。仅当验收通过且任务包含合并时更新 specs/ 并归档。

## M1 集成验收设计

主 Agent 使用全新测试数据，在隔离环境独立复跑。保留脱敏的命令结果、测试报告和关联标识。下表是测试计划，具体预期以宪法、契约和审核后的 CHG 为准。

| 编号 | 涉及功能 | 操作与观测点 | 状态 |
|---|---|---|---|
| M1-01 | F012、F001 | 匿名、VIEWER、OPERATOR 依次注册设备，核对 401/403 和无设备副作用。ADMIN 注册两台，检查仅首次返回密钥，读接口、日志、审计和平台库不含明文密钥。 | 通过。匿名注册 401，OPERATOR/VIEWER 注册、编辑和凭证写 403，管理端调用计数为零；三角色可读档案。状态接口另验。 |
| M1-02 | F001、F002、F011 | 两台模拟器经 TLS 真实连接。分别尝试错误密码、身份不一致、跨设备发布、通配符订阅。检查代理拒绝、目标无越权收发；以合法发布和接收为阳性对照。 | 通过。平台签发的双机凭证经 TLS 接入，错密、错配、跨设备发布、通配订阅拒绝；对照连接 PING 与双机状态正例通过。 |
| M1-03 | F002、F011、F001 | 两种协议各发心跳，检查 Redis 与状态 API。注入重复、乱序，停止心跳后按 Q1 已审阈值检查离线。清缓存后验证回源不会恢复陈旧在线状态。 | 通过。双协议真实心跳、重复乱序、仅电量遥测、绝对 TTL、清缓存、重启与重连、故障恢复后不延寿均通过。 |
| M1-04 | F001、F002 | 保留真实会话，依次在独立样本上轮换、吊销、停用。验证轮换后旧密钥不可重连，吊销与停用后既有会话不能继续发布、新连接被拒，另一设备不受影响。 | 通过。并发停用返回 409；轮换清退原会话，旧密钥拒绝，新密钥通过；吊销、停用和恢复签发均实测，对照设备正常。 |
| M1-05 | F001、F002、F012 | 分别在代理写入前、代理已变更但平台未提交时模拟故障。按两边审核一致的补偿设计核对失败响应、残留授权、重试和审计，不允许用单侧成功证明全链路成功。 | 通过。写前中断、认证成功但 ACL 失败、代理改密后 MySQL 终态提交失败、阻断时管理端断开均未交付密钥。未知签发隔离；平台重启后阻断重试成功。 |

## 编码前交接

- 项目要求的技能已定位于本机 `~/.workbuddy/skills/java-spring-patterns/SKILL.md`、`~/.workbuddy/skills/distributed-microservice-architect/SKILL.md`。开发者按任务读取匹配技能并在变更单如实记录。当前仅确认文件可读。
- 联调时使用同一套脱敏场景编号 M1-01 至 M1-05。开发 2 提供管理 API 的前置状态和断言，开发 1 提供协议样本、代理侧观测和故障开关，主 Agent 独立复跑。
- 联调前先对齐设备标识、凭证版本、旧会话处理和失败后的可重试条件。按 docs/features.md 的 Q1 区分建议值和已接受值。Q7 在 F012 审核。未通过的候选方案不写入主规格。

## 2026-12-20 首轮审核与实现边界

四份 CHG 已交接，共 47 条 AC。首轮确认下列工程约定；不代表功能验收或主规格生效。

| 范围 | 审核意见与分工 | 验收前仍需证据 |
|---|---|---|
| F001 × F002 | B 保管操作意图、版本预占、对账及审计，A 负责 EMQX 管理适配和清退。未确认阻断不得报成功。重新启用不复活已吊销凭证。 | 对同设备迟到操作隔离、旧连接清退和管理面不可达的故障测试。注册、轮换的幂等键及恢复迁移须先补齐双方契约。 |
| F002 × F011 | 实现范围先限心跳。MQTT_VENDOR_A 按消息模型原字段，MQTT_VENDOR_B 按顺序映射 mid、id、kind、ts、seq、trace、v、body、protocol。版本字符串 1.0，心跳体为空对象。独立编解码，序号跨重启递增。 | 真实 TLS 双设备及两种报文交叉验证，拒绝错身份与越权。仅匿名拒绝不足以通过。 |
| F001 × F002 × F007 | Q1 采用默认每 10s 心跳、达到 30s 判离线，均可配置。以接入侧对最新有效心跳的 UTC 接收时刻计时，消息序号及事件时间防倒退，重复包、遥测、队列重投不可续命。 | D 单写状态水位，B 查询。记录首次接入时间的来源、持久化与缓存回源证据，不能将处理重投的时刻当接收时间。 |
| F012 | F 独占 common-security/src，本批仅做密码、授权及 JWT 校验规则。Q7 采用最少 8 个 Unicode 码点、最多 72 个 UTF-8 字节，令牌 2h，无刷新。每次复核用户启用、角色与安全版本。 | 角色变更与最后管理员保护需数据库并发验证。JWT 规则测试不代替 REST、审计和真实用户仓储验收。 |

Phase 0 已在隔离环境成功执行 deploy/tests/smoke.sh。27 个文件核对后集成，未复制任何运行材料。原项目再次执行 Java 21 的 mvn -B -o -ntp clean verify 和 python3 -B deploy/tests/test_foundation.py 成功。可复现步骤在 deploy/README.md，详细证据在 changes/CHG-PHASE0.md。

## M1 · F002 代理侧独立验收（2026-12-20）

本次仅调整 deploy/ 和主验收记录。开发 1 交接 CHG-F002 时引用下表，不提前归档。命令见 deploy/README.md。五组真实客户端测试通过，另执行 probe_tls.py 确认匿名 CONNECT 被拒绝。

| F002 AC | 实测结果与边界 |
|---|---|
| AC-01 | 5.8.8 容器，真实证书信任链、TLS、MQTT 3.1.1；不可信 CA、主机名不符、明文失败。账号由测试管理接口临时创建。 |
| AC-02 | 初次 username 单键查找时错配客户标识导致原会话掉线。改为 clientid 查询并在认证前对不一致身份使用禁止注册的保留名。错密钥、未知身份、错配、匿名、空用户名和空标识均被拒绝，原在线客户仍可 PING。 |
| AC-04 | 代理侧改密、清退、旧密钥失败、新密钥成功、吊销清退、对照设备收发通过。F001 停用、平台元数据、网关及补偿未验证。 |
| AC-06 | 两个临时设备各六种上行与单独的平台账号完成 QoS 1 双向收发，指令只到目标。平台反向发布和订阅均被拒。 |
| AC-07 | 默认拒绝 + 内置数据库逐用户名规则。跨设备、越权指令、未知路径与通配订阅被拒绝。检查 CONNACK、SUBACK 或连接清退、对照目标 PING 与代理拒绝日志。 |
| 其余 | 未验证。尚需 F001 注册、F002 网关、F011 模拟器、F012 审计共同验收。 |

F001/F002 注册及导入必须排除保留名 __rejected_identity__，设备与平台身份分开分配。授权失败不返回签发成功。测试基线使用隔离容器，未迁移其他环境的认证用户。

## F012 · 安全规则与工程交接（2026-12-20）

- 开发 2 已交付的安全代码快照由主 Agent 独立构建。10 项令牌测试、14 项密码与权限测试通过。复核过期等号边界、身份查询期间过期、停用/安全版本变化、角色并集、管理员保护规则。真实并发事务、REST 和审计仍未验证，不能据此判定整条 AC 通过。
- 在原有工程上增加 user-application、infrastructure-mysql、rest-api 的 POM 和平台装配依赖。依赖方向为 REST 与基础设施依赖应用层，应用层依赖 common-security。MyBatis-Plus 版本由父工程统一管理。业务实现待开发 2 交付。
- 下一批 U1/U2/U3。V3__user_security_audit.sql 归开发 2，补充 sys_user.security_version 及独立的 sys_audit_log，按 CHG-F012 的审计字段、幂等策略与脱敏规则实施。角色变更先锁定 ADMIN 角色，事务中复核。采用环境变量初始化管理员，无默认值。V1/V2 保持不变。

## 2026-12-21 M1 交接

- F011 已从开发 1 接管本批交接。真实 EMQX 下双协议心跳、失败释放、两次独立进程序号恢复通过。真实 F001 注册、网关解析、平台状态回源和任务执行仍待验证。见 changes/CHG-F011.md 与 deploy/README.md。
- F012 已集成首批 24 项安全规则测试及对应交接。开发 2 继续用户持久化和审计，下一次交接只应用增量。
- 公共 Web 组件与平台拒绝响应已验证。隔离副本 Maven 全量 36 项测试通过。另有模拟器 3 项真实 MQTT 用例和两次独立 JAR 验证，未计入 36 项。五项依赖均健康，平台两次启动和网关一次启动的 smoke.sh 通过。
- 开发 1 已进入 F002 T03。下一次交叉验收对比模拟器真实输出与网关独立标准化结果。上述进度不等于 M1 已通过。

## 2026-12-21 G1-03 · 通过并停止

- 主 Agent 复用开发 1 的 T03a 补丁，审查 Spring 注册表、严格解析、可信身份和精确 Topic 校验。原项目新增 robot-gateway/src 下 6 个生产类及 3 个测试类，更新 deploy/tests/simulator_acceptance.py 与 F002 AC-08、F011 AC-03 的心跳结果。
- Java 21 隔离副本执行 `mvn -B -ntp -o -pl robot-gateway -am test`，12 项全部通过，含重复、缺失、未知适配器及错误版本、身份、Topic、畸形载荷反例。
- 按 deploy/README.md 初始化隔离 EMQX 5.8.8 后执行 `python3 -B deploy/tests/simulator_acceptance.py --gateway`。DualProtocolMqttIT 3 项和 CapturedHeartbeatIT 1 项均通过，无跳过。本轮新生成的 Surefire 报告通过时间与非零执行数检查。两台模拟器各启动两次，经 TLS 实收四帧；A/B 九字段逐项一致，每台序号递增，四个消息 ID 唯一，交换登记身份与伪造载荷归属均拒绝。登记来自测试配置，尚未联接 F001。清理前核对临时账号和授权各剩 0，已移除专用容器、网络和卷。
- 集成后原项目执行 `mvn -B -ntp -o clean verify`，47 项通过，失败、错误、跳过均为 0。显式运行的 4 项 IT 不计入 47 项。未合并主规格，未归档完整 Feature。
- 下次明确授权后建议执行 G1-04。本轮未启动该目标。

## 2026-12-21 G1-04 · 通过并停止

开发 2 交付用户应用、MyBatis-Plus 仓储、V3 和 REST 安全链。主 Agent 完成平台装配、审查和独立验收。原项目 Java 21 全量 Maven 64 项通过，无失败、错误或跳过；另有 3 项结构检查与真实 MySQL 8 / HTTP 集成场景通过。复现步骤见 deploy/README.md，逐条结果见 changes/CHG-F012.md。

无口令无默认账号，首次管理员初始化与审计原子提交，重启不覆盖；登录、本人、过期和停用拒绝、三角色指标权限、错误响应脱敏、审计故障回滚与恢复均通过。已存在的本地环境需按部署说明补 ROBOT_JWT_SECRET。测试账号及故障只存在于临时数据库。

下一候选 G1-05，未启动。G5-01 用户管理与 G5-04 全接口权限回归未执行。未合并主规格，未发布。

### G1-05 主 Agent 交接 · 2026-12-22

开发补丁已复审集成。执行 deploy/README.md 的 device_acceptance.py，真实 MySQL 8、EMQX 5.8.8、MQTT TLS 与平台 HTTP 通过，故障由仅限测试的本地管理面转发器和临时库约束注入。旧实现清退后 150ms 即放弃，真实空闲连接约 5.1s 才消失，补失败反例后采用最长 8 秒、最多 20 次复核，超时仍不确认。原项目 mvn -B -ntp -o clean verify 共 101 项通过，认证回归通过。详见 docs/progress.md。只验本批，未合并主规格。

- F001 / F002 及 F012 权限联验见 M1-01、04、05。新增 device-application、infrastructure-mqtt、公共 DeviceBroker、平台装配、V4 操作表、REST 权限及 deploy/tests/device_acceptance.py。V4 已纳入认证迁移检查。
- 不确定写入无法排除迟到风险时，保留 QUARANTINED 隔离，需人工核实，不自动重签。管理面仅支持回环环境。未做状态回源、全链路 M1 验收和发布。
- G1-05 已通过并停止。下一候选 G1-06 未启动。

## 2026-12-22 单 Agent 接管 · 当前停止

**最近通过 G1-05，下一候选 G1-06（未启动）**。交接时本会话无活动 Goal，两个原开发窗口均 idle、末轮 completed，没有待收补丁或在途派工，均未关闭。以项目根目录为准，交接前 Git 基线 master / 548310f。仅在用户明确授权后执行。

### 最小读取集合

1. 根目录 AGENTS.md、本文本节及 M1 验收表、goals.md 使用方法与 G1-06。无需读取旧聊天。
2. 执行时读 changes/CHG-F001.md、CHG-F002.md、CHG-F011.md，检查对应 specs/ 是否新增。按需读取 constitution.md 第五、六、九至十一条、message-model.md §1–3/8、data-model.md §3、api-contract.md §4.2、deploy/README.md、涉及的源码和测试。遵守 AGENTS.md 的技能要求。

### 已核实的交付与证据

- 开发 1（g105a）交付 EMQX 适配器及清退返工，20 项测试通过。开发 2（g105b）交付设备、权限、审计和恢复，离线 55 项含设备新增 17 项。两份补丁合计 10 个 Java/SQL 文件已逐字节比对一致。CHG 以项目内验收回填版为准，不重放旧补丁。
- 既有 Surefire 报告共 101 项，失败、错误、跳过均为零。原项目首次构建曾找不到已编译的用户仓储类，干净复跑通过，首次原因未定。既有认证回归与设备联测日志均 OK；认证日志中审计故障注入的启动异常属预期。命令与细项见 G1-03 至 G1-05 记录及 deploy/tests/。本次只核对既有证据，未运行测试。
- 现有六份 CHG 均未归档。PHASE0 基线已验证，COMMON-WEB 待验收收口；F001、F002、F011、F012 分批开发中。F012 后续完整用户管理与权限矩阵留 G5-01/G5-04。specs/ 仅模板，archive/ 仅说明，未把局部验收当作完整规格合并。

### 决策与剩余风险

- 双协议心跳已在真实 EMQX 交叉验证，尚须接正式注册档案和状态链路。身份严格绑定，禁止注册 __rejected_identity__；密钥仅首次交付。旧会话清退最长复核 8 秒；结果不确定时隔离、补偿，仍有迟到风险的 QUARANTINED 记录需人工复核。管理面仅限回环。V1–V4 不回改。JWT 签名密钥由外部配置，禁止把运行材料带入新会话。
- Q1 默认心跳 10 秒，距最后有效心跳达到 30 秒离线，均可配置。采用接入侧首次有效接收 UTC 时刻；普通遥测、重复和乱序不得延寿。状态单写、TTL、持久水位、清缓存回源与重连恢复未闭环。M1-01/04/05 已有分项证据，M1-02/03 仍需正式链路验证。按 G1-06 复验全部五项并停止。

## 2026-12-22 G1-06 单 Agent 交接（阻塞，M1 未通过）

- 前置 G1-03/G1-05 沿用历史证据，按用户要求不重验前序目标。仅本会话实施和独立复跑，无异人验收。未合并、未启动下一目标。变动见 CHG-F001/002/011 文末。保留接手前已有改动。
- Java 21.0.9（IntelliJ IDEA 内置 JBR），Maven 3.9.9。先运行 mvn -o -fae -pl robot-simulator,robot-application/device-application -am test、mvn -o -pl robot-gateway -am test 及设备模块 -Dtest=DeviceStatusTest -Dsurefire.failIfNoSpecifiedTests=false，按预期缺少 HeartbeatWatermark、telemetry、decodeUplink、DeviceStatus。Mockito 自挂载受限，后续设置 JAVA_TOOL_OPTIONS="-javaagent:$HOME/.m2/repository/org/mockito/mockito-core/5.17.0/mockito-core-5.17.0.jar"。
- mvn -o -fae -pl robot-simulator,robot-gateway,robot-interfaces/rest-api -am test 通过 78 项。同一执行者新进程 mvn -o -pl robot-simulator,robot-gateway,robot-interfaces/rest-api -am clean test 再通过 78 项，零失败、错误和跳过。新增 5 项覆盖超时、乱序、凭证代次、双协议遥测编码及 B 协议主题反例；未实际测缓存和重启。git diff --check 通过。
- mvn -o clean verify 先通过 64 项，infrastructure-mqtt 的 EmqxDeviceBrokerTest 20 项绑定本地端口时报 SocketException: Operation not permitted，后续模块未完成。docker ps 访问 Docker socket 被拒；本机未缓存 Boot 3.5.16 的 AMQP 和 Redis starter，repo.maven.apache.org 无法解析。临时日志 /tmp/g106-{mod,verify,independent}.log，恢复不依赖这些文件。
- M1-01、04、05 有历史分项证据，本次未做正式链路复验。M1-02、03 未验证。第九条审查未闭环：V5 SQL、事务并发、权限、TLS、消息消费与缓存均缺真实证据。当前状态 API 仅读 MySQL，acceptHeartbeat 尚无生产调用者；无水位时离线。仅比较最后消息 ID，仍需历史去重。暂勿上线。
- 恢复入口仍为 G1-06。在能绑定回环端口、访问 Docker 和 Maven 依赖的工作区重读三份 CHG。先补测试和正式档案校验、TLS 订阅及接收 UTC 时间，串联 RabbitMQ 确认/重试/死信、消费去重、MySQL 8 与 Redis TTL 和回源，核对状态接口与档案一致性。再用隔离资源逐条验 M1-01 至 05，独立全量构建和审查后停止。

## 2026-12-23 G1-06 单 Agent 交接（通过，M1-01 至 M1-05 全部通过，已停止）

- 用户指定仅本目标，无额外额度上限。沿用 G1-03、G1-05 和 Q1 及本表前序证据。未派工。开发与验收为同一执行者分阶段独立运行，非第三方。范围和逐条结果见 CHG-F001 AC-01–11、F002 AC-02–05/07–10/12、F011 AC-01–06 的本批部分。未修改 specs、未合并或发布，不启动下一目标。
- 改动：三份 CHG、本文和 deploy/README.md；device-application 状态/档案、REST 状态和授权、common-mq、gateway 订阅/适配/接收记录、platform 消费和 Redis、simulator 故障注入、相关 POM、配置和测试；deploy/mysql/migration/V5、V6 及 deploy/tests 下 device_acceptance.py、heartbeat_acceptance.py、HeartbeatScenario.java。保留接手时其他在途差异。
- 环境：授权后 Docker socket、回环绑定和 Maven 缓存可用；Java 21.0.9、Maven 3.9.9，在线 package 补齐依赖，镜像仓库超时改用本机缓存 --pull never。开发项目 robot-g106x22。首次心跳红测正式注册后仍离线；unittest 初次发现同时带入 5 条代理测试，已限制默认入口。平台边界测试曾因测试专用配置遗漏默认关闭的依赖健康开关返回 503，已对齐，不关闭真实接入检查。
- TDD：RabbitMQ 恢复时旧心跳误上线，修正未确认包接收时间持久化并测试重启；轮换后旧缓存仍有 4697ms，改为预占事务提交后失效。mvn -o -B -ntp -pl robot-platform,robot-gateway,robot-simulator -am package：107 项通过，开发两套联测通过。
- 独立验收：按 deploy/README.md G1-06，停止开发容器，确认新项目 robot-g106v23 无原容器和卷，启动 EMQX 5.8.8、Redis 7、RabbitMQ 3.13，每套脚本独立创建 MySQL 8、应用进程及新凭证。mvn -B -ntp -o clean verify：BUILD SUCCESS，107 项，0 失败/错误/跳过，报告在各模块 target/surefire-reports，临时摘要来源 /tmp/g106v23-verify.log。git diff --check 通过。
- python3 -B deploy/tests/device_acceptance.py -v：1 项 OK，57.976s。M1-01 角色及脱敏（含状态 GET），M1-04 轮换、吊销、停用、原会话清退和对照设备，M1-05 写前、部分授权、终态提交故障、重启对账和补偿审计通过。
- G106_PROJECT=robot-g106v23 python3 -B deploy/tests/heartbeat_acceptance.py -v：1 项 OK，68.095s。M1-02/03 见表。默认 10s/30s，单测 29999/30000ms；实测 1s/5s。RabbitMQ 停止超过 6s 的连接异常为预期，重投不延寿；MySQL 拒写回滚并死信增一；网关、代理、平台分别重启验证；换代清缓存与序号重启通过。两组专用容器、网络、测试卷均已回收，运行材料不入库。
- 第九条审查：复核实际代码与保留规则、模块依赖、事务行锁与唯一键、提交后缓存、授权、TLS、确认/重试、SQL 关联、资源关闭和脱敏。无本目标阻塞项。边界：仅两协议心跳及电量，不代表整项 Feature 完成；未做生产规模压测，收据保留周期和容量需上线前评估，QoS0 不保证重投。恢复位置为本次交接，等待用户新指令。

## 2026-12-23 Phase 2 交接

- 按用户授权顺序执行 G2-01 至 G2-04。Q4 已确认，允许删除未引用资源、引用冲突 409、禁止级联。Q3 使用保守口径，设备点位失败且任务策略显式允许方可跳过。沿用 Phase 1 验收证据。
- G2-01 通过。以 ADMIN 地图写入 403 作为红测；实测地图、区域、点位写入与启停、匿名和三角色读写边界、跨图校验与引用保护。G2-02 通过。以路线入口 403 为红测；实测有序路线、重复与失效点位拒绝、无半条路线及点位删除冲突。
- G2-03 通过。以计划入口 403 为红测；手动、触发、定时、并发唯一键、停用和快照真实验证。G2-04 通过 Phase 2 范围。状态矩阵红测缺失类，后验证所有状态边；真实库验证旧版本冲突、并发取消、内部暂停/恢复、跳过和完成门槛。HTTP 待调度取消已实现；需要后续设备指令的控制返回 409。
- 修改 CHG-F003、CHG-F004、API 契约、平台 Patrol 组件、REST 安全配置、Flyway V7、平台状态测试与 deploy/tests 的隔离验收夹具。现有 Phase 1 变更保留。
- Java 21 单执行者独立复验。新建 MySQL 8 和应用进程，执行 `mvn -o -B -ntp clean verify`（109 项通过，0 失败、0 错误、0 跳过）、`python3 -B deploy/tests/patrol_acceptance.py -v`（1 组通过，32.283s）及 `git diff --check`。临时 MySQL 随夹具关闭。逐项结果在两份 CHG。
- Phase 2 停止。未进入 Phase 3，未合并主规格。

## 2026-12-23 Phase 3 接续记录

- Q2、Q5 用户已确认，沿用 Phase 1/2 验收证据。新增 F005/F006 CHG、V8 Outbox、平台指令读写和权限、API 契约、MySQL/HTTP 验收脚本。
- G3-01 持久化路径通过：先红测返回 403，接通后隔离 MySQL 8 验证归属拒绝、同键并发、异参冲突、过期创建拒绝及约束失败整体回滚。第一次注入使用触发器，夹具无建触发器权限，改用 CHECK 约束重跑。
- Java 21 执行 `mvn -o -B -ntp clean verify`，109 项通过，零失败/错误/跳过。`python3 -B deploy/tests/command_acceptance.py -v` 一组通过；`git diff --check` 通过。此处为当前持久化增量证据，未完成 Phase 3 阶段验收。
- 续接 G3-02 前先验证到期 Outbox 不被认领；再实现真实双协议下发、独立确认和超时重试。G3-02 至 G3-04 仍待实现，未进入 Phase 4。

### G3-01 补齐过期认领

- `DeviceCommands.claim()` 增加事务内过期过滤和并发认领。过期的 CREATED 行转 TIMEOUT，不可被选出；有效行以行锁认领后转 SENDING。当前无后台调用，发送前二次有效期验证、租约回收与确认重试留 G3-02。
- `OutboxClaimScenario.java` 经 `command_acceptance.py` 在隔离 MySQL 8 验证过期行及同一有效行的双线程争抢。红测为缺少 claim 方法，模块打包后绿测通过。另以新进程跑 Java 21 `mvn -o -B -ntp clean verify`（109 项通过，零失败、错误、跳过）及 `python3 -B deploy/tests/command_acceptance.py -v`（1 组通过）。
- G3-02 至 G3-04 和 Phase 3 阶段联验尚未完成。未进入 Phase 4。

### G3-02 租约与发布资格验证

- V9 增加 `lease_until`；旧租约过期后可按原 commandId 重领，递增版本和重领计数。发布资格检查同时校验版本、SENDING 状态、租约和指令有效期。尚未连接实际 MQTT 发送端，也尚未实现 Q2 的设备 ACK 超时退避。
- 扩展 `OutboxClaimScenario.java`，红测缺少 canPublish；真实 MySQL 8 绿测验证可重领、旧版本被挡、到期不可再认领。Java 21 `mvn -o -B -ntp clean verify` 109 项通过，零失败、错误、跳过。随后 `python3 -B deploy/tests/command_acceptance.py -v` 一组通过。前序验收沿用。

### G3-02 网关下行入口增量

- 增加 RabbitMQ 下行入口和资格校验入口，默认关闭。网关构造两种协议帧，调用平台复核版本、租约、有效期和设备资格，核准返回后再次检查有效期，再执行 Paho QoS 1 发布。发布抛错不产生 PUBACK 回复。
- `CommandPublicationTest` 红测缺少发布守卫，绿测覆盖到期、资格拒绝及发送失败。Java 21 全量 `mvn -o -B -ntp clean verify` 110 项通过，零失败、错误、跳过。本轮尚未跑双协议真实下行，后台认领发送接线、应用 ACK、重试、调度闭环仍待完成。

## 2026-12-24 Phase 3 交接

- 交付 G3-02 至 G3-04 的后台指令发布、双协议模拟器接令、两级确认、有限重试、机器人筛选评分与分配、多机巡检终态及重启恢复主路径。沿用 G3-01、Phase 1 和 Phase 2 已验收证据。
- 变更：F005/F006、API 和运行手册；V10、common-mq 指令消息、网关 MQTT、平台指令及调度组件、模拟器本地执行记录和 deploy/tests 下的 Phase 3 联验。
- 全新 Compose 项目 robot-g3final 使用 EMQX 5.8.8、RabbitMQ 3.13 和 Redis 7。各脚本启动新 MySQL 8 和进程。Java 21 执行 `mvn -o -B -ntp clean verify`，111 项通过，零失败、错误或跳过。执行 `python3 -B deploy/tests/command_acceptance.py -v`（1 组通过，15.509s）、`python3 -B deploy/tests/dispatch_acceptance.py -v`（1 组通过，79.441s）、`git diff --check`。同一执行者分阶段独立复跑。
- 实测双协议 PING，设备无 ACK 时原 commandId 重投三次后超时，迟到、乱序应用信号不能替代 PUBACK。匹配两类能力分别执行巡检，并发请求绕过 Redis 协调与自动扫描争抢同一设备，数据库只保留一份占用。平台和网关重启后，已派发和待调度任务恢复，并在终态释放占用。
- 边界：未模拟 Redis 锁 TTL 中途失效和模拟器中途掉电的完整组合；点位采样随结果回传，未实现独立实时进度流。执行结果未知时保留占用，防止误分配。未进入 Phase 4、未合并主规格、未提交。

## 2026-12-24 Phase 3 收口记录

- 收口范围：G3-01 至 G3-04，关联 `CHG-F005`、`CHG-F006`。Q2、Q5 已确认；沿用 Phase 1、Phase 2 的既有验收证据。本轮只做 Phase 3 收口，不启动 G4-01。
- 本地记录提交：`feat(dispatch): 完成 Phase 3 可靠指令与机器人调度`。主规格 `specs/` 未合并，未推送远端；提交排除 `.DS_Store`。
- 变更文件：F005/F006 变更单、API 契约、部署手册、V8/V9/V10 迁移、common-mq 指令消息、网关下行与资格校验、平台指令 Outbox/两级确认/分配/调度、模拟器本地执行记录、`SimulatedCommandsTest`、`OutboxClaimScenario`、两组真实依赖验收脚本及本进度记录。
- 全量验证：固定 Java 21 执行 `JAVA_HOME='/Applications/IntelliJ IDEA.app/Contents/jbr/Contents/Home' mvn -o -B -ntp clean verify`，112 项通过，0 失败、0 错误、0 跳过；构建覆盖 13 个 Maven 模块。
- 真实依赖联验：使用全新 Compose 项目 `robot-g106g3close`（EMQX、RabbitMQ、Redis），脚本各启动一次性 MySQL 8 与应用进程。`G106_PROJECT=robot-g106g3close python3 -B deploy/tests/command_acceptance.py -v`：1 组通过，14.399s；`G106_PROJECT=robot-g106g3close python3 -B deploy/tests/dispatch_acceptance.py -v`：1 组通过，78.581s。验收后已执行 `docker compose -p robot-g106g3close ... down -v` 清理容器、网络和测试卷。
- 证据结果：真实双协议 PING；PUBACK 与设备 ACK 分字段记录；无 ACK 时按原 commandId 有限重试并进入 TIMEOUT；迟到、乱序应用信号不替代 PUBACK；匹配两类能力的设备分别执行巡检；并发争抢同一设备时数据库只保留一份占用；平台与网关重启后已派发和待调度任务恢复，终态释放占用；模拟器按 commandId 保留接受与结果文件，重复接令和重启后不重复执行。
- 未验证边界：未直接注入 Redis 锁 TTL 中途失效，数据库 CAS 与唯一占用约束作为独立兜底已验；未做模拟器执行中掉电的完整组合故障；点位采样随最终结果回传，未实现独立实时进度流；执行结果未知时保留占用，防止误分配。
- 状态结论：Phase 3 已通过并收口，可进入 Phase 4 的 G4-01（尚未启动）。主规格未合并，未推送远端。

## 2026-12-24 Phase 0–3 主规格合并归档交接

单 Agent 依据既有验收记录合并，以下均为 v1。原 CHG 内容不变，头部阶段保留历史值。本次仅核对文档，未重跑测试，未启动 Phase 4。

- [archive/CHG-PHASE0.md](../archive/CHG-PHASE0.md) → [specs/phase0-foundation.md](../specs/phase0-foundation.md)
- [archive/CHG-F003.md](../archive/CHG-F003.md) → [specs/F003-map-point-route.md](../specs/F003-map-point-route.md)
- [archive/CHG-F004.md](../archive/CHG-F004.md) → [specs/F004-plan-task.md](../specs/F004-plan-task.md)
- [archive/CHG-F005.md](../archive/CHG-F005.md) → [specs/F005-dispatch.md](../specs/F005-dispatch.md)
- [archive/CHG-F006.md](../archive/CHG-F006.md) → [specs/F006-command.md](../specs/F006-command.md)

Phase 0 按 G0-02 核对指标受保护，AC-04 授权读取未验证，归 F012。F004 AC-04 保留 HTTP 控制边界。F005 AC-02 按 Phase 3 收口采用绕过锁的并发争抢证据，未直接注入 TTL 到期，AC-04 未注入模拟器执行中掉电。F005、F006 原文无 R 编号，沿用无编号规则。

未合并项留在 changes/。

- CHG-F001.md 的 G1-06 仅确认 M1 子集，AC-09 耗尽转人工仅单测，AC-10 未模拟真实跨节点迟到写。
- CHG-F002.md 的 AC-01、06、11 实际结果为未验证，AC-08、09 等只覆盖部分报文。
- CHG-F011.md 仅有心跳、接令等分项证据，AC-07 至 AC-10 仍标未验证。
- CHG-F012.md 的完整用户管理、业务权限矩阵及审计联验待 G5。
- CHG-COMMON-WEB.md 待验收，AC-04 授权链路另验。

后续合并前须核对对应 Feature 的完整验收证据。本次到归档为止。

## 2026-12-24 Phase 4 前 SDD 遗留验收收口交接

- 范围：仅收口 `CHG-COMMON-WEB`、`CHG-F001`、`CHG-F002`。默认单 Agent；未启动 Phase 4，未处理 F011、F012 后续开发，未修改冻结决策，未 commit/push。
- `CHG-COMMON-WEB`：前序轮次已完成独立复验，生成 `specs/common-web.md` 并归档为 `archive/CHG-COMMON-WEB.md`；本轮未重复执行。
- `CHG-F001`：逐条核对 AC-01 至 AC-11，复用既有有效证据并补齐 AC-09（管理端超时、保活迟到写、清退失败重试、三次 BLOCK 耗尽转人工、远端未清退事实保留）与 AC-10（真实迟到注册、同键并发注册、轮换/停用双向及同时竞争、失败方无 Broker 调用）的真实依赖验收。实测：`python3 -B deploy/tests/device_acceptance.py -v` 1 项通过（170.692s）；`python3 -B deploy/tests/heartbeat_acceptance.py -v` 1 项通过（66.404s，`Gateway exception types: []`）；Java 21 全量构建 13 个 Maven 模块、22 个 Surefire XML、112 项测试，0 失败、0 错误、0 跳过（命令为 `env JAVA_HOME='/Applications/IntelliJ IDEA.app/Contents/jbr/Contents/Home' mvn -o -B -ntp clean verify -DargLine="-javaagent:$HOME/.m2/repository/org/mockito/mockito-core/5.17.0/mockito-core-5.17.0.jar"`）。完整验收通过，生成 v1 主规格 `specs/F001-device-management.md`，变更归档为 `archive/CHG-F001.md`；`device_acceptance.py` 扩展故障注入与并发场景，`heartbeat_acceptance.py` 修复继承夹具 `raw_api` 绑定。
- `CHG-F002`：仅核对历史验收证据，重点核查 Phase 1 代理验收与 Phase 3 F006 联验记录，回填 AC-01 至 AC-12 实际结果。AC-01 至 AC-04、AC-09 通过；AC-05、AC-06、AC-07、AC-08、AC-10、AC-11、AC-12 为部分通过；Feature 未验收，不建主规格、不归档。剩余缺口：`G4-01` 完整六类上行（含独立 `status`、`event`）及异常包/去重/重试/死信/消费者隔离，`G4-02` 遥测存储，`G6-02` 完整故障矩阵与指标容量，`G6-03` F001–F012 P0 总验收。
- 真实依赖联验使用隔离 Compose 项目 `robot-g106f001close`（EMQX、RabbitMQ、Redis），脚本各自启动一次性 MySQL 8 与应用；验收后已执行 `docker compose -p robot-g106f001close --env-file deploy/runtime/local.env -f deploy/compose.yaml down -v` 清理容器、网络和测试卷。
- 状态：本轮收口到此停止，未提交、未推送。

## 2026-12-25 G4-01 交接

- 单 Agent 执行 G4-01，接手 HEAD 53def6a，仅有既存未跟踪 .DS_Store；工作树和进程检查未发现冲突。沿用 Phase 0–3 验收证据。
- 改动包括 F002/F007/F011 变更记录、协议适配、网关发布确认、独立消费队列与 V11 去重收据、模拟器完整上行及联验脚本。完整模式显式启用。既有短反馈与原业务队列保留。
- 红测：`FullUplinkTest` 在缺少独立 Topic 映射时失败。开发联验复用容器时死信累积为 4 条，验收改用新建隔离项目 robot-g401final，未修改断言。
- 同一执行者停止实现后独立复跑。Java 21 `mvn -o -B -ntp clean verify` 113 项通过，0 失败、错误、跳过（/tmp/g401-independent.log）。`G401_PROJECT=robot-g401final python3 -B deploy/tests/uplink_acceptance.py -v` 1 组通过（24.332s），实用 EMQX、RabbitMQ、Redis、一次性 MySQL 8 和模拟器。双格式 12 类样本归一化和路由、伪造身份拦截、重投去重、两个独立消费故障入死信且心跳继续、真实模拟器双协议完整指令反馈通过。此前 RabbitMQ 暂停恢复和合法重投沿用有效证据。
- G4-01 验收通过。F002 仍有完整故障、指标和容量矩阵，F011 仍有设备执行故障项，F007 尚无 G4-02 存储验收，因此保留 CHG、未合并主规格或归档。下一目标 G4-02 待授权，未启动。未 commit/push。

## 2026-12-25 G4-02 交接

- 单 Agent，接手 HEAD 53def6a。G4-01 未提交差异与前序交接一致；未发现本项目在途构建或写入。沿用前序证据。
- 新增 TelemetryStore、TelemetryDelivery、遥测 REST 查询及网关队列分发。Redis 最新值由 Lua 判序并赋 TTL，TDengine 批写电量、位置、环境指标，支持原始时间范围和窗口 AVG。沿用既有 MySQL 电量投影，不新增遥测明细写库。
- 红测 `telemetry_acceptance.py` 缺少 TelemetryStore；真实开发试跑发现 TDengine 3.3.0.0 的保留列名与监听容器工厂的 Bean 初始化环，修正后绿测通过。
- 同一执行者使用新的 robot-g402final 隔离环境独立复跑。`mvn -o -B -ntp clean verify`（Java 21，113 项、0 失败/错误/跳过，/tmp/g402-independent.log）；`python3 -B deploy/tests/telemetry_acceptance.py -v`（1 组通过）。真实 Redis、TDengine、RabbitMQ、一次性 MySQL 8，验证批写、重投、TTL、防倒退、窗口聚合及 HTTP 鉴权。未重做 G4-01 MQTT 联验。
- G4-02 验收通过。容量、完整故障矩阵及缓存过期后长期迟到数据的策略保留为后续风险。未授权合并主规格，本轮回填 F007 CHG。下一目标 G4-03 待授权；未启动、未提交、未推送。

## 2026-12-26 G4-03 接续（验收阻塞）

- 核对工作树及进程，既有 G4-01/G4-02 改动与交接一致，未发现其他在途写入。单 Agent 沿用 Phase 0–4 前序验收。
- 新增 CHG-F008、V12 告警水位、规则 API 和双状态读取、独立 RabbitMQ 监听与网关投递。Q6 采用建议口径，按事件时间持续期、可选反向恢复阈值。
- Java 21 平台及网关打包成功；`mvn -o -B -ntp -pl robot-platform -am -Dtest=AlarmOperatorTest -Dsurefire.failIfNoSpecifiedTests=false test` 两项通过；`git diff --check` 通过。
- Docker API 在沙箱内拒绝访问，自动权限审核多次超时，`alarm_acceptance.py` 的红测请求和真实联验均未执行。沙箱内全量 `clean verify` 在 EmqxDeviceBrokerTest 的 20 项回环端口测试遇到 SocketException: Operation not permitted。详见 /tmp/g403-sandbox.log。
- 恢复入口仍是 G4-03。授权后在独占 Compose 项目启动 RabbitMQ，Java 21 运行全量 `mvn -o -B -ntp clean verify`，然后 `python3 -B deploy/tests/alarm_acceptance.py -v`，夹具创建独立 MySQL 8。须实查重启、并发、复发、HTTP 和队列结果，之后逐条回填。未进入后续目标、未提交或推送。

## 2026-12-26 G4-03 验收交接

- 用户授权后启动隔离项目 robot-g403final 的 RabbitMQ，联验夹具创建一次性 MySQL 8。单执行者在此前实现的基础上以新进程独立复跑，沿用前序阶段证据。
- Java 21 `mvn -o -B -ntp clean verify`：115 项通过，零失败、错误、跳过（/tmp/g403-final.log）。`python3 -B deploy/tests/alarm_acceptance.py -v`：2 组通过（25.301s）。初次 API 用例的共享夹具绑定和分页基线缺陷已修复，整个联验复跑通过。
- AC-01 阈值、持续期等号、滞回通过；AC-02 同库重启恢复计时、旧序号拒绝、并发重投仅一条活动告警通过；AC-03 RabbitMQ 驱动复发、人工状态保留通过；AC-04 实际 HTTP 三角色、匿名、规则参数及并发版本保护通过。样本通过统一消息入口注入，未重复验证已验收的 MQTT 上行。
- G4-03 验收通过。完整人工处理及模拟器故障矩阵留 G4-04，未启动。未合并 F008 主规格，未提交或推送。

## 2026-12-26 G4-04 验收交接

- 单 Agent，仅 G4-04。保留既有差异，未发现本项目在途构建；沿用 G4-03 与前序验收。新增人工处理四个 REST 操作及权限、事务审计、模拟器设备级温度注入和真实联验，更新 F008、F011、API 契约及运行手册。
- 红测：`alarm_handling_acceptance.py` 中 OPERATOR 确认未知告警实际 403、预期 404。开发绿测通过后换用全新 robot-g404final 项目及一次性 MySQL 8，独立复验 EMQX、RabbitMQ、Redis 和两台模拟器。Java 21 `mvn -o -B -ntp clean verify` 115 项通过，0 失败、错误、跳过（/tmp/g404-independent.log）；`python3 -B deploy/tests/alarm_handling_acceptance.py -v` 1 组通过（29.825s），`git diff --check` 通过。
- F008 AC-05 至 AC-07 通过：四步人工状态、非法顺序、系统恢复保留人工状态、身份拒绝、审计回滚及温度复发。F011 AC-10 仅温度场景通过，其他故障项保持原状态。
- G4-04 验收通过，隔离容器、网络及卷已回收。未进入下一目标，未提交、推送或合并主规格。

## 2026-12-26 G5-01 验收交接

- 单 Agent，接手 HEAD aec95d7，只有既存未跟踪 .DS_Store，未发现本项目在途写入。沿用 Phase 0–4 证据。复用 V1–V3、JWT、安全审计；无需迁移。新增 UserManagement、UserManagementController 与用户路由权限，并更新 API 契约。
- 红测 `user_management_acceptance.py`：ADMIN 创建用户实际 403，预期 200。开发绿测通过，新增审计失败结果核验后停止实现。在一次性 MySQL 8 和新平台进程独立复跑。
- Java 21 `mvn -o -B -ntp clean verify` 115 项通过，0 失败/错误/跳过（/tmp/g501-independent.log）；`python3 -B deploy/tests/user_management_acceptance.py -v` 1 组通过（19.881s）；`git diff --check` 通过。
- F012 AC-04/05/07/08/10/13 的 G5-01 部分通过。角色并集、旧令牌撤销、管理员并发降权、角色与审计故障回滚、脱敏审计均实测。全接口矩阵、OpenAPI 比对和跨域完整证据仍留后续 G5-04。
- G5-01 验收通过后停止，未进入 G5-02，未合并主规格、提交或推送。

## 2026-12-26 G5-02 验收交接

- 单 Agent，HEAD aec95d7，保留未提交 G5-01 差异，未发现本项目在途构建。沿用前序证据。新增 Spring WebSocket 端点、独立 RabbitMQ 队列、提交后告警推送、会话隔离和持续鉴权；新增 F009 CHG、协议及部署说明和真实客户端夹具。
- 红测 `websocket_acceptance.py` 在旧应用管理员握手 403。开发真实联验验证三类推送，压力场景增加过载指标与健康订阅续收断言。完成开发后用全新 robot-g502final、一次性 MySQL 8、独立 RabbitMQ 和新应用进程复跑。
- Java 21 `mvn -o -B -ntp clean verify` 115 项全通过，零失败、错误、跳过（/tmp/g502-independent.log）；`python3 -B deploy/tests/websocket_acceptance.py -v` 1 组通过（20.607s）；`git diff --check` 通过。
- F009 AC-01 至 AC-04 分别通过身份和设备范围、状态/遥测/提交后告警及重连、慢连接隔离与业务消费不中断、有效期和数据库撤权。验收从真实 RabbitMQ 注入前序统一消息，未重跑 MQTT 上行。在线流不回放，规模与全接口权限复验留后续目标。
- G5-02 通过，测试容器、网络和卷已清理。未进入 G5-03，未合并主规格、提交或推送。

## 2026-12-26 CHG-ARCH-001 治理门禁批次（当前停止：门禁按设计红灯）

- 单 Agent，HEAD `aec95d7`（`master` 领先 `origin/master` 5 个提交）。现场存在 G5-01/G5-02、Mqtt、Alarm、UserManagement、WebSocket 等未提交在途改动和未跟踪 `.DS_Store`；全部保留，未执行 reset、checkout --、清理、覆盖、提交或推送。本批次未迁移任何业务实现。
- 独立治理 CHG 为 `changes/CHG-ARCH-001.md`。新增 test-only `robot-architecture` 聚合模块并接入根 reactor：ArchUnit 导入生产 `target/classes`，检查平台业务 Bean/消息流、REST 归属、JDBC/SQL/Redis/MyBatis 归属、WebSocket 归属与 Application/Infrastructure 方向；同时解析真实 POM，检查持久化依赖、WebSocket starter、模块方向及内部依赖环。
- 干净 `aec95d7` 导出重建的精确基线：`bytecode-ratchet-aec95d7.tsv` 为 477 次命中、379 个唯一键；`maven-ratchet-aec95d7.tsv` 为 6 个键。基线未包含当前工作树新增类、WebSocket starter 或 synthetic lambda 名。
- 当前债务盘点（HEAD）：`robot-platform` 有 4 个生产 Controller（Alarm/DeviceCommand/PatrolResource/Telemetry）；直接 JDBC/SQL 类为 AlarmController、AlarmEngine、AlarmHandling、CommandDelivery、CommandOutcomes、DeviceCommands、NormalizedUplinkConsumer、PatrolDispatch、PatrolResources、PatrolRoutes、PatrolTasks、TelemetryStore；另有 Redis 直接实现 RedisDeviceStatus、DispatchTicker，以及直建 MySqlUserRepository 并 `@MapperScan` 的 UserModule。`device-application` 的 JDBC 类是 DeviceStore、DeviceStatus。`rest-api` 合法 Controller 为 AuthController、DeviceController、DeviceStatusController。Maven 持久化违规 6 项：`device-application:spring-jdbc`，`robot-platform:mysql-connector-j/flyway-core/flyway-mysql/spring-boot-starter-data-redis/spring-boot-starter-jdbc`；未发现内部环，`infrastructure-mysql -> user-application` 端口实现合法。
- 实测证据：Java 21 `mvn -o -B -ntp clean compile` 14 个 reactor 项目 BUILD SUCCESS（`/tmp/arch-current-clean-compile.log`）。定向门禁 `mvn -o -B -ntp -pl robot-architecture -am -Dtest=ProductionArchitectureGateTest,MavenDependencyGateTest,RatchetGateTest,ArchitectureFixtureGateTest -Dsurefire.failIfNoSpecifiedTests=false test` 共 16 项、14 通过、2 红灯（`/tmp/arch-gate-red-final.log`）。其中 fixture 9/9、Ratchet 5/5 通过；`ArchitectureFixtureGateTest` 用真实编译字节码证明旧类同方法新增一次 JDBC 调用报 `EXPANDED baseline=1, actual=2`。
- 最终红灯：生产字节码 Ratchet 差 88 项（83 ADDED、5 STALE），Maven Ratchet 差 1 项 ADDED。新增项覆盖 `UserManagement`（17 持久化成员、13 SQL 字面量及各 @Service/@RestController）、`LiveWebSocket`/`LiveConfiguration`（WebSocket 归属与消息流）、`AlarmEngine`/`AlarmHandling` 的在途构造参数与 SQL 变化，以及 `robot-platform` 的 `spring-boot-starter-websocket`。这些均未写入豁免，未放宽断言或删除失败测试。
- 尚未执行：UserManagement/WebSocket 迁移、受影响业务回归、真实 MySQL/HTTP/WebSocket/RabbitMQ 联验及全量 `mvn clean verify`。当前不得宣称第一批里程碑或 AC-04 至 AC-07 通过。
- 停止点：治理 CHG 与自动门禁已可独立评审；等待用户明确确认并授权后，再进入 T03 UserManagement 小步迁移（先业务红灯与真实持久化回归）。Ratchet 只允许在对应违规已删除后收紧。


## 2026-12-26 CHG-ARCH-001 T03 UserManagement 迁移批次（当前停止：WebSocket 与全量 verify 待做）

- 单 Agent，HEAD `aec95d7`，`master` 领先 `origin/master` 5 个提交。现场 G5、Mqtt、Alarm、UserManagement、WebSocket 等在途改动与未跟踪 `.DS_Store` 全部保持原样；本批未执行 reset、checkout --、清理、覆盖、提交或推送。原平台实现删除前备份在 `/tmp/chg-arch-001-t03-backup/`。
- TDD 红灯与修复：`/tmp/t03-user-management-red.log` 保留 `UserManagementRepository`、`UserManagementService`、`UserManagementException` 缺失的编译失败；实现中最后管理员禁用保护用例先真实失败，修复后转绿，未删除或弱化测试。
- 迁移结果：Controller 已移到 `robot-interfaces/rest-api`；`UserManagementService`、管理端口和异常在 `robot-application/user-application`；`MySqlUserRepository`、`UserMapper` 与 `MySqlUserConfiguration` 留在 `robot-infrastructure/infrastructure-mysql`；`UserModule` 只 `@Import` 基础设施配置并装配应用 Bean，不再在平台直接引用 Mapper/具体 Repository。角色/状态/身份与安全版本更新、成功审计在应用事务内完成；并发最后管理员由 ADMIN 角色行锁串行化保护。
- 精确 Ratchet：只删除 4 条已消失的 `UserModule` 旧键（唯一键 379→375），未加入任何新违规。复跑 `/tmp/t03-arch-after-ratchet-shrink.log` 后生产字节码差 56 项（51 ADDED、5 STALE），均属未迁移的 AlarmEngine/AlarmHandling/LiveWebSocket/LiveConfiguration 在途债务；Maven 差 1 项 ADDED，为 `robot-platform` 的 `spring-boot-starter-websocket`。门禁按设计保持红灯，不豁免、不放松。
- 编译与回归：Java 21 `mvn -o -B -ntp clean compile` 通过（14 个 reactor 项目，`/tmp/t03-clean-compile.log`）。`mvn -o -B -ntp -pl robot-application/user-application,robot-infrastructure/infrastructure-mysql,robot-interfaces/rest-api,robot-platform -am test` BUILD SUCCESS（应用 7/7、MySQL 10/10、REST 18/18、platform 7/7，`/tmp/t03-affected-regression.log`）。
- 真实依赖联验：`JAVA_HOME=<JDK21> python3 -B deploy/tests/user_management_acceptance.py -v` 启动一次性 MySQL 8 与真实平台进程，1 组通过、20.806s（`/tmp/t03-user-management-acceptance.log`）。验证未认证 401、非管理员 403、重复/非法/弱密码、角色替换与撤权、禁用/改密后旧令牌 401、并发最后管理员仅一个 200/一个 409、角色与成功审计同事务回滚、响应与审计不含敏感值。
- CHG：`changes/CHG-ARCH-001.md` 已回填 AC-04 完成结果、T03 完成、AC-06 部分完成及本批证据；未改写历史 CHG 或冻结决策。
- 剩余债务与停止点：T04 WebSocket 尚未迁移；`mvn clean verify` 尚未全量执行且当前门禁按设计红灯，不能宣称第一里程碑验收通过。按批次边界停止在 UserManagement 完整可回滚边界，未进入 Device/Patrol/Command/Telemetry/Alarm 后续批次。

## 2026-12-26 CHG-ARCH-001 T04 WebSocket 迁移批次（当前停止：全量 verify 被受保护 Alarm 在途债务阻塞）

- 单 Agent，HEAD `aec95d7`，`master` 领先 `origin/master` 5 个提交。现场 G5、Mqtt、Alarm、UserManagement、WebSocket 等在途改动与未跟踪 `.DS_Store`、`robot-architecture/` 全部保持原样；本批未执行 `reset`、`checkout --`、清理、覆盖、提交或推送。
- T04 迁移：协议、会话、握手、撤权与慢连接隔离迁入 `robot-interfaces/websocket-api`（`LiveConfiguration`、`LiveDelivery`、`LiveHandshakeInterceptor`、`LiveWebSocket`）；`LiveEvent` 增至 `robot-common/common-core`；`robot-platform` 的 `PlatformApplication` 仅 `@Import(LiveConfiguration.class)` 装配，WebSocket starter 从平台 POM 移除并移入 `websocket-api`；平台主代码不再引用 `org.springframework.web.socket` 或 `jakarta.websocket`。未新增任何豁免。
- TDD 与门禁证据：行为法红灯为缺少 `LiveEvent`、`LiveWebSocket`、`LiveHandshakeInterceptor` 等导致编译失败（1.775s，`/tmp/t04-websocket-behavior-red.log`）；实现后同一批 9/9 通过（3.650s，`/tmp/t04-websocket-unit-green.log`）。迁移前定向门禁 16 项中 2 项失败（`BUILD FAILURE`，4.747s，生产 Ratchet 差 56 项 = 51 ADDED + 5 STALE，Maven 差 1 项 ADDED：`robot-platform:spring-boot-starter-websocket`，`/tmp/t04-websocket-red.log`）。迁移后 Maven 门禁通过，生产侧仅剩受保护 Alarm 的 10 项精确 Ratchet 差异；`ProductionArchitectureGateTest` 16 项中 1 项失败，`MavenDependencyGateTest` 1/1、`RatchetGateTest` 5/5、fixture 9/9 通过，最终 `BUILD FAILURE`（`/tmp/t04-arch-after-websocket.log`）。Alarm 的 10 项差异（5 STALE + 5 ADDED）保持红灯，未更新 Ratchet 或豁免。
- 受影响回归：`mvn -o -B -ntp -pl robot-platform -am test` 通过（12 个 reactor 项目，`BUILD SUCCESS`，36.186s，`/tmp/t04-affected-regression.log`；websocket-api 9/9、platform 7/7，其余相关模块通过）。
- 真实依赖联验：无 RabbitMQ 时 `python3 -B deploy/tests/websocket_acceptance.py -v` 保留失败输出（20.040s，`FAILED (failures=1)`，`Connection refused` / `AmqpConnectException`，`/tmp/t04-websocket-acceptance-no-rabbitmq.log`）。启动真实 MySQL、RabbitMQ、WebSocket 后，同脚本 21.908s 通过并输出 `OK`（`/tmp/t04-websocket-acceptance-after-rabbitmq.log`），覆盖握手拒绝、设备筛选、过期/撤权关闭、有界队列与过载隔离。
- 全量构建结果：已实际执行 `mvn -o -B -ntp clean verify`，约 1:01 min，前 14 个 reactor 项目成功，fixture 9/9、Maven 门禁 1/1、Ratchet 5/5 通过；最终 `BUILD FAILURE`（`/tmp/t04-full-verify-escalated.log`），唯一失败为受保护 `AlarmEngine` / `AlarmHandling` 的 10 项精确 Ratchet 差异。不得写成全量通过。
- CHG 与停止点：`changes/CHG-ARCH-001.md` 已回填 AC-02、AC-05、AC-06、AC-07、T04 完成与 T05 阻塞说明，并追加 T04 实施记录；第一里程碑尚未通过。按治理边界停止在 T04，不进入 Device/Patrol/Command/Telemetry/Alarm 后续批次。

## 2026-12-27 CHG-ARCH-002 Alarm 归属收口与第一里程碑复验

- 单 Agent，HEAD `aec95d7`，`master` 领先 `origin/master` 5 个提交。现场 G5、Mqtt、UserManagement、WebSocket、AlarmDelivery、Telemetry 等在途改动与未跟踪 `.DS_Store`、`robot-architecture/` 全部保持原样；未执行 `commit`、`push`、`reset`、`checkout --`、清理或覆盖。原始三份平台 Alarm 文件及 Ratchet/POM/调用文件备份在 `/tmp/chg-arch-002-alarm-backup.NpuULR/`。
- 独立 CHG：新增 `changes/CHG-ARCH-002.md`。用户明确选择独立 CHG 处理 Alarm 的 10 项精确差异；本 CHG 将 `AlarmEngine`、`AlarmHandling`、`AlarmManagementService` 与端口迁入 `robot-application/alarm-application`，将 JDBC/SQL 迁入 `infrastructure-mysql`，将 `AlarmController` 归位 `rest-api`，`robot-platform` 仅保留 `AlarmModule` 装配；`AlarmDelivery`、`TelemetryStore` 等未纳入本 CHG。
- TDD 红灯：新增 `AlarmEngineTest`、`AlarmHandlingTest` 后模块因缺少端口/服务/异常编译失败（`/tmp/chg-arch-002-app-red.log`）；新增 `AlarmManagementServiceTest` 后因缺少管理服务/规则端口/异常再次编译失败（`/tmp/chg-arch-002-management-red.log`）；修复后同一模块 10/10 通过（`/tmp/chg-arch-002-management-green.log`）。
- 精确 Ratchet：迁移后首次门禁为 43 项 STALE、0 ADDED/EXPANDED/SHRUNK（`/tmp/chg-arch-002-gate-before-shrink-2.log`），仅删除 `AlarmEngine` / `AlarmHandling` / `AlarmController` 的 43 条旧键（375→332）；未新增、扩大或放宽债务，定向架构门禁 16/16 通过（`/tmp/chg-arch-002-arch-green.log`）。
- 受影响回归：`mvn -o -B -ntp -pl robot-application/alarm-application,robot-infrastructure/infrastructure-mysql,robot-interfaces/rest-api,robot-interfaces/websocket-api,robot-platform -am test -DargLine="-javaagent:..."` 通过（13 个 reactor 项目，`BUILD SUCCESS`，27.043s，`/tmp/chg-arch-002-affected-regression-agent-escalated.log`）；alarm-application 10/10。环境性失败（默认 JDK 23 / 沙箱内 Mockito self-attach、回环端口拒绝）原始输出保留在 `/tmp/chg-arch-002-platform-red-or-green.log`、`/tmp/chg-arch-002-affected-regression.log`、`/tmp/chg-arch-002-affected-regression-agent.log`，切换 Java 21、Mockito agent 并在授权沙箱外复跑后通过，未修改断言。
- 真实依赖联验：独立 Compose 项目 `robot-g106arch002a` 启动 EMQX、RabbitMQ、Redis，脚本自建一次性 MySQL 8。`alarm_acceptance.py` 2/2（17.008s）、`alarm_handling_acceptance.py` 1/1（22.613s，含审计失败回滚）、`websocket_acceptance.py` 1/1（17.778s，含告警提交后推送）全部通过；验收后已执行 `docker compose ... down -v` 清理容器、网络和卷。
- 全量构建：Java 21 `mvn -o -B -ntp clean verify -DargLine="-javaagent:$HOME/.m2/repository/org/mockito/mockito-core/5.17.0/mockito-core-5.17.0.jar"` 通过，16 个 reactor 项目、36 个 Surefire XML、164 项测试，0 失败/错误/跳过，35.743s（`/tmp/chg-arch-002-full-verify.log`）；架构模块 16/16 通过。
- CHG 与停止点：`changes/CHG-ARCH-002.md` 已回填 AC-01 至 AC-05、T02 至 T05 与实施记录；`changes/CHG-ARCH-001.md` 已在保留前次失败证据的前提下回填 CHG-ARCH-002 解除阻塞与第一里程碑复验结果。第一里程碑执行方独立复验通过；按单目标边界停止，未进入 Device，后续批次需明确继续指令并单独建 CHG。

## 2026-12-27 CHG-ARCH-003 Device 迁移实施中（真实依赖与全量 verify 待授权执行）

- 单 Agent，HEAD `aec95d7`，`master` 领先 `origin/master` 5 个提交。现场 Mqtt、Alarm、UserManagement、WebSocket、AlarmDelivery、Telemetry 等在途改动与未跟踪 `.DS_Store`、`robot-architecture/` 保持原样；未执行 `commit`、`push`、`reset`、`checkout --`、清理或覆盖。原始 Device 文件、POM、Ratchet 与 `RedisDeviceStatus` 备份在 `/tmp/chg-arch-003-device-backup.OkBWPK/`。
- 独立 CHG：`changes/CHG-ARCH-003.md`。`DeviceStore` 改为 Application 端口，`DeviceService` 在成功 `reserve` 后发布 `DeviceStatus.AccessChanging`；`DeviceStatus` 通过 `DeviceStatusRepository` 端口访问状态/收据/心跳持久化；`MySqlDeviceStore`、`MySqlDeviceStatusRepository` 与 `MySqlDeviceConfiguration` 位于 `infrastructure-mysql`；`RedisDeviceStatus` 与 `RedisDeviceConfiguration` 迁入新增 `infrastructure-redis`，`DeviceModule`/`PlatformApplication` 只做组合根接线；`device-application` 移除 `spring-jdbc`。REST、数据库模式与 MQ 契约不变。
- TDD 红灯：新增 `DeviceStatusBehaviorTest` 与 `DeviceServiceTest` 事件断言后，缺少 `DeviceStatusRepository`/新构造函数导致编译失败（`/tmp/chg-arch-003-device-tdd-red.log`）；沙箱内 Mockito self-attach 环境失败保留于 `/tmp/chg-arch-003-device-red.log`。
- 精确 Ratchet：迁移后首次门禁为生产 96 项 STALE、0 ADDED/EXPANDED/SHRUNK，Maven 1 项 STALE（`device-application:spring-jdbc`，`/tmp/chg-arch-003-gate-before-shrink.log`）；仅删除 `DeviceStore`/`DeviceStatus`/`RedisDeviceStatus` 96 条字节码键（332→236）与 1 条 Maven 键（6→5），定向门禁 16/16 通过（`/tmp/chg-arch-003-arch-green.log`）。
- 单元与装配回归：`device-application` 21/21（`DeviceServiceTest` 14/14、`DeviceStatusBehaviorTest` 4/4、`DeviceStatusTest` 1/1、`HeartbeatWatermarkTest` 2/2，`/tmp/chg-arch-003-device-green.log`）；`infrastructure-redis` `RedisDeviceConfigurationTest` 1/1（`/tmp/chg-arch-003-redis-config-test.log`）；带 `EMQX_DASHBOARD_PASSWORD=test-only` 的 Spring 装配测试 2/2（`/tmp/chg-arch-003-device-context-wiring.log`）。
- 沙箱内替代全量构建：`mvn -o -B -ntp clean verify -Dtest='*Test,!EmqxDeviceBrokerTest' -Dsurefire.failIfNoSpecifiedTests=false -DargLine="-javaagent:..."` 17 个 reactor 项目、37 个 XML、150 项测试通过（0 失败/错误/跳过，21.101s，`/tmp/chg-arch-003-clean-verify-sandbox-2.log`）。显式排除 `EmqxDeviceBrokerTest`（20 项，需要回环端口）及不默认运行的 `*IT`，不得当作最终全量通过。
- 当前阻塞：真实 `device_acceptance.py`、`heartbeat_acceptance.py`、`websocket_acceptance.py` 和未排除测试的全量 `mvn -o -B -ntp clean verify` 尚待执行。沙箱外执行审批返回 `content-blocked`，命令未实际执行；需用户授予相应权限或手动执行后回填。当前停在可回滚的实现与门禁边界，未进入 Patrol。

## 2026-12-27 CHG-ARCH-003 Device 归属收口完成（同一执行者独立复跑通过）

- 现场保护：HEAD `aec95d7`，`master` 领先 `origin/master` 5 个提交。未提交在途改动与 `.DS_Store` 均保持原样；未 commit、push、reset、checkout -- 或清理工作区。备份 `/tmp/chg-arch-003-device-backup.OkBWPK/`。
- 实现与 Ratchet：`DeviceStore`/`DeviceStatus` 的 JDBC/SQL 迁入 `infrastructure-mysql` 端口实现；`RedisDeviceStatus` 迁入新增 `infrastructure-redis`；`DeviceService` 在成功 `reserve` 后发布 `DeviceStatus.AccessChanging`；`DeviceModule`/`PlatformApplication` 仅装配；`device-application` 移除 `spring-jdbc`。生产 Ratchet 96 条、Maven 1 条旧键仅删除（字节码 332→236，Maven 6→5），未新增或放宽；架构门禁 16/16。
- 单元与集成验证：device-application 21/21、infrastructure-redis `RedisDeviceConfigurationTest` 1/1、Spring 装配 2/2；真实 `device_acceptance.py` 1/1（187.371s，`/tmp/chg-arch-003-device-acceptance.log`）、`heartbeat_acceptance.py` 1/1（78.668s，`/tmp/chg-arch-003-heartbeat-acceptance.log`，含预期 RabbitMQ 中断异常注入）、`websocket_acceptance.py` 1/1（21.622s，`/tmp/chg-arch-003-websocket-acceptance.log`）全部通过。
- 最终全量：Java 21 `mvn -o -B -ntp clean verify -DargLine="-javaagent:$HOME/.m2/repository/org/mockito/mockito-core/5.17.0/mockito-core-5.17.0.jar"`，`BUILD SUCCESS`，17 个 reactor 项目、38 个 Surefire XML、170 项测试，0 失败/错误/跳过，53.154s（`/tmp/chg-arch-003-full-verify.log`）；`EmqxDeviceBrokerTest` 20/20、架构门禁 16/16。
- 验收与停止点：`changes/CHG-ARCH-003.md` 的 AC-01 至 AC-05 通过，Device 批次完成执行方独立复验。测试 Compose 项目 `robot-g106arch003a` 已清理，5672/6379/8883/18083 均关闭。按边界停止，未进入 Patrol；后续 `Patrol -> Command/Dispatch -> Telemetry/Alarm` 仍需明确继续指令并单独建 CHG。历史 Ratchet 保留 236 条生产字节码键与 5 条 Maven 键。

## 2026-12-27 CHG-ARCH-004 Patrol 迁移实施中（真实依赖与全量 verify 待执行）

- 单 Agent，HEAD `aec95d7`，`master` 领先 `origin/master` 5 个提交；在途改动、`.DS_Store`、`robot-architecture/` 保持受保护，未 commit/push/reset/checkout/清理。备份 `/tmp/chg-arch-004-patrol-backup.KSKwRB/`。
- 独立 CHG：`changes/CHG-ARCH-004.md`。新增 `patrol-application`（Patrol 服务、状态机、四类 Repository 端口、`TaskDispatch`）；`PatrolResourceController` 迁移 `rest-api`；`PatrolTimer` 由 `PatrolModule` 启用调度；`MySqlPatrolRepository`/`MySqlPatrolConfiguration` 位于 `infrastructure-mysql`；`PatrolDispatch` 保留平台事务编排，SQL 改经 `PatrolDispatchRepository`，仍与 `DeviceCommands.enqueue` 同方法同事务；旧平台 Patrol 业务类与 Controller 删除。
- TDD 红灯：`/tmp/chg-arch-004-patrol-tdd-red.log` 保留新端口/构造签名未实现的编译失败；修复后 Patrol 相关单元 10/10（`/tmp/chg-arch-004-patrol-green.log`），带 `EMQX_DASHBOARD_PASSWORD=test-only` 的 Spring 装配 2/2（`/tmp/chg-arch-004-context-wiring.log`）。
- 精确 Ratchet：缩小前生产门禁 137 项 STALE、0 ADDED/EXPANDED/SHRUNK（`/tmp/chg-arch-004-gate-before-shrink.log`），仅删除 Patrol 旧键使字节码 Ratchet 236→99，Maven Ratchet 保持 5；定向门禁 16/16 通过（`/tmp/chg-arch-004-arch-green.log`）。
- 沙箱替代构建：`mvn -o -B -ntp clean verify -Dtest='*Test,!EmqxDeviceBrokerTest' -Dsurefire.failIfNoSpecifiedTests=false -DargLine=...` 通过 18 个 reactor 项目、41 个 XML、157 项测试（0 失败/错误/跳过，37.820s，`/tmp/chg-arch-004-clean-verify-sandbox.log`）；`EmqxDeviceBrokerTest` 因沙箱禁回环端口被显式排除，不是最终全量通过证据。
- 当前阻塞：真实 `patrol_acceptance.py`、`dispatch_acceptance.py` 与未排除测试的最终全量 `mvn clean verify` 仍需在沙箱外执行；本次审批仍返回 `content-blocked`，命令未执行。当前停在可回滚边界，未进入 Command/Dispatch。

## 2026-12-27 CHG-ARCH-004 Patrol 真实联验进展（仅剩 patrol_acceptance.py 夹具复跑）

- 现场保护：HEAD `aec95d7`，`master` 领先 `origin/master` 5 个提交；所有在途改动、`.DS_Store`、`robot-architecture/` 保持原样，未 commit/push/reset/checkout/清理。备份 `/tmp/chg-arch-004-patrol-backup.KSKwRB/`。
- 已通过：真实 `dispatch_acceptance.py` 1/1（112.969s，`/tmp/chg-arch-004-dispatch-acceptance.log`）；最终全量 `mvn -o -B -ntp clean verify -DargLine=...` 18 个 reactor 项目、42 个 Surefire XML、177 项测试全通过（51.482s，`/tmp/chg-arch-004-full-verify.log`），含 `EmqxDeviceBrokerTest` 20/20 与架构门禁 16/16。
- 红灯与修复：`patrol_acceptance.py` 首次运行因测试夹具缺少 `raw_api` 绑定报 `AttributeError`（17.149s，`/tmp/chg-arch-004-patrol-acceptance.log`）；同时 `PatrolTransitionScenario.java` 仍引用旧平台 `PatrolTasks`。已最小修正 `deploy/tests/patrol_acceptance.py` 与 `deploy/tests/PatrolTransitionScenario.java`，未删除或弱化断言。
- 当前剩余：`patrol_acceptance.py` 修正后的真实复跑尚未执行；沙箱外审批返回 `content-blocked`，不能绕过或宣称通过。修正后的 `patrol_acceptance.py` 需复跑后，才能回填 `CHG-ARCH-004` AC-02、AC-04、AC-05 并完成 Patrol 批次；未进入 Command/Dispatch。

## 2026-12-27 CHG-ARCH-004 Patrol 归属收口完成（同一执行者独立复跑通过）

- 现场保护：HEAD `aec95d7`，`master` 领先 `origin/master` 5 个提交；所有未提交在途改动、`.DS_Store`、`robot-architecture/` 保持原样，未 commit/push/reset/checkout/清理。备份 `/tmp/chg-arch-004-patrol-backup.KSKwRB/`。
- 实现与 Ratchet：Patrol 资源/路线/计划/任务/定时器/状态与端口迁入 `patrol-application`；`PatrolResourceController` 迁入 `rest-api`；`MySqlPatrolRepository`/`MySqlPatrolConfiguration` 位于 `infrastructure-mysql`；`PatrolDispatch` 保留平台事务编排并通过 `PatrolDispatchRepository` 访问 SQL，仍与 `DeviceCommands.enqueue` 同方法同事务。精确删除 137 条 Patrol 旧键，字节码 Ratchet 236→99，Maven Ratchet 5，未新增或放宽；架构门禁 16/16。
- 测试与真实联验：Patrol 定向单元 10/10、Spring 装配 2/2；真实 `patrol_acceptance.py` 1/1（34.108s，`OK`，`/tmp/chg-arch-004-patrol-acceptance-after-fixture.log`）与 `dispatch_acceptance.py` 1/1（112.969s，`OK`，`/tmp/chg-arch-004-dispatch-acceptance.log`）通过；首次 `patrol_acceptance.py` 夹具失败证据保留在 `/tmp/chg-arch-004-patrol-acceptance.log`，修正 `raw_api` 绑定与 `PatrolTransitionScenario` import 后转绿，未删除或弱化断言。
- 最终全量：Java 21 `mvn -o -B -ntp clean verify -DargLine="-javaagent:$HOME/.m2/repository/org/mockito/mockito-core/5.17.0/mockito-core-5.17.0.jar"`，`BUILD SUCCESS`，18 个 reactor 项目、42 个 Surefire XML、177 项测试，0 失败/错误/跳过，51.482s（`/tmp/chg-arch-004-full-verify.log`）；`EmqxDeviceBrokerTest` 20/20、架构门禁 16/16。
- 验收与停止点：`changes/CHG-ARCH-004.md` AC-01 至 AC-05 通过，Patrol 批次完成执行方独立复验。测试 Compose 项目 `robot-g106arch004a` 已清理，5672/6379/8883/18083 均关闭。按边界停止，未进入 Command/Dispatch；后续 `Command/Dispatch -> Telemetry/Alarm` 仍需明确继续指令并单独建 CHG。历史 Ratchet 保留 99 条生产字节码键与 5 条 Maven 键。

## 2026-12-27 CHG-ARCH-005 Command/Dispatch 独立复验通过

- HEAD aec95d7，master 领先 origin/master 5 个提交。接手有 90 条工作区状态记录，未见本项目并行构建；保护既有工作和 .DS_Store。初始提交只有 DeviceStore，DeviceStatus 由 f2a7c24 新增。
- 仅收口 ARCH-005：修正 CommandOutcomes 注入构造器、调度锁测试夹具、真实指令测试 raw_api 绑定。保留先前装配、锁夹具和指令夹具红灯。PatrolDispatch 仍在同事务写占用、任务状态和指令 Outbox。
- 门禁旧证据 75 条唯一 STALE 键、零新增或扩大；仅删除该集合。字节码 Ratchet 99→24，Maven 5 不变；门禁 16/16。Java 21 全量 clean verify 184 项通过，0 失败/错误/跳过（/tmp/arch005-full.log）。带设备模块定向测试 10/10（/tmp/arch005-target.log）。
- 同一执行者新进程运行 `python3 -B deploy/tests/command_acceptance.py -v` 1/1（24.737s），`python3 -B deploy/tests/dispatch_acceptance.py -v` 1/1（111.800s）。使用隔离 MySQL 8、EMQX、RabbitMQ、Redis，专用 Compose 项目已回收。CHG-ARCH-005 AC-01 至 AC-06 回填。未提交、推送或进入下一批，Telemetry 及剩余平台消费/装配债务待后续授权。

## 2026-12-27 CHG-ARCH-006 Telemetry 与上行收据独立复验通过

- 单 Agent。HEAD aec95d7、接手 91 条工作区记录，未发现本项目并行 Maven 构建。保留所有前序差异和 .DS_Store，备份 /tmp/arch006-1jjqHQHA。只迁移 Telemetry 和相关上行收据消费、装配；已验收 Alarm 保持原样。
- 遥测 REST 移入 rest-api，调用 telemetry-application；TDengine/Redis 适配移入 infrastructure-telemetry。TelemetryDelivery 与 NormalizedUplinkConsumer 归 uplink-api，收据写入归 infrastructure-mysql。平台仅留 TelemetryModule 装配。REST、MQ、数据、去重及写入顺序保持。
- 红测：旧 JAR 缺少目标 TelemetryService（/tmp/arch006-red.log）；迁移后按原规则复跑门禁（/tmp/arch006-before.log），15 条唯一 STALE、无新增或扩大。仅删除此 15 键，字节码 24→9，Maven 5 不变。
- Java 21 独立复跑 `mvn -o -B -ntp clean verify -DargLine="-javaagent:$HOME/.m2/repository/org/mockito/mockito-core/5.17.0/mockito-core-5.17.0.jar"`（184 项，0 失败/错误/跳过，门禁 16/16，/tmp/arch006-full.log）；`python3 -B deploy/tests/telemetry_acceptance.py -v` 1/1（19.065s）；`G401_PROJECT=robot-g401arch006 python3 -B deploy/tests/uplink_acceptance.py -v` 1/1（30.433s）。真实 EMQX、RabbitMQ、Redis、TDengine 与一次性 MySQL，容器及卷均已回收。
- ARCH-006 AC-01 至 AC-04 已回填。剩余 9 条为平台业务 Bean 和消息/定时入口；5 条 Maven 键为平台 JDBC、Redis starter、Flyway 与 MySQL 驱动。下一批优先收口适配器和跨域调度编排，再迁移剩余依赖并做零债务验收。未进入下一批、未开发新功能、未提交或推送。

## 2026-12-27 ARCH-007 验收通过
- 平台字节码债务 9→0，Maven 债务仍为 5。分配与 Outbox 同事务，Alarm 仅迁移监听。
- Java 21 全量 184/184、门禁 16/16、真实依赖联验 3/3；命令及日志见 [CHG-ARCH-007](../archive/CHG-ARCH-007.md#当前交接)。
- 已停止，未提交或推送。下一批 ARCH-008（Maven 债务），待授权。

## 2026-12-27 文档清理移除的过期内容（原样留存）

以下内容原在 `docs/progress.md` 与 `docs/goals.md`，已过期并从活跃文档移除，在此留存。

- 原 `docs/progress.md` 阻塞项：已验收 CHG 的合并/归档需用户明确授权。
- 原 `docs/progress.md`「最近更新」小节：2026-12-27：完成 SDD 文档治理重构；`AGENTS.md` 精简为全局治理与导航，新增 `docs/workflow.md`，本文件改为当前状态索引，历史交接完整保存至 `archive/progress-history.md`。未提交、未推送。
- 原 `docs/goals.md`「下一轮可直接发送」示例句：在 /Users/herc/agentwork/robot-inspect-platform 读 AGENTS.md、docs/workflow.md、docs/progress.md 当前状态索引及 docs/goals.md，以单 Agent 续接 ARCH-008（剩余 5 条 Maven 债务）。只做这一项，按记录约束回填 CHG 与 progress 后停止，不合并主规格、不提交或推送。

## 2026-12-27 存量文档清理完成

按 `AGENTS.md`「记录约束 · 存量清理」分五批完成，仅文档改动，不改业务代码、测试、POM 与已接受语义：

1. `docs/architecture.md` §3/§4 对齐根 `pom.xml` 21 个模块全路径，清除 `robot-domain/*`；职责校正为 Flyway 迁移资源由 `robot-platform` 打包、`infrastructure-telemetry` 负责 TDengine 与 Redis 最新值。
2. 归档 CHG 压缩：`CHG-ARCH-001/002/003/004/005` 与 `CHG-F001` 的日期小节收敛为单节实施记录并指向本文件；小文件保持原样。
3. 在途 CHG 收敛：`CHG-F002`、`CHG-F011`、`CHG-F012` 各保留单节「当前交接」，保留部分通过、未验证与失败记录。
4. 主规格证据压缩：`specs/F001`、`F003`–`F006` 的证据列收敛为「测试类或脚本 + 结果」，复现入口与证据索引指向归档 CHG；保留 Redis TTL 到期与执行中掉电未单独验证的限定。
5. 引用修正：F002/F011 题头拟建主规格改为纯文本路径，M1 与进度引用改指本文件；死链清零，模板检查无需改动。

另：本轮根据验收意见移除 `docs/progress.md` 的过期阻塞句、「最近更新」小节与 `docs/goals.md` 的过期示例入口，并在上节留存原文。宪法技术栈校准属另一次授权治理变更，不包含在本次清理内。
