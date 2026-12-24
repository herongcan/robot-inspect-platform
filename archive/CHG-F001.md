# CHG-F001 设备管理与设备凭证生命周期

主规格 `specs/F001-device-management.md`。基线 新建。当前阶段 验收通过。优先级 P0。负责 Agent B。

## 变更范围

- 原因与目标：Phase 1 先建立可追踪的设备身份，让管理员能安全交付、替换和收回凭证，让值班人员能区分档案启停、接入资格与实时状态。核对时无本功能主规格、在途变更、代码或测试。本稿不自动生效。
- 新增、修改或删除：无既有规则修改或删除。新增以下规则；标有「建议」或引用未决项的细节及对应 AC 为候选口径，待主 Agent 审核。
- R-01 权限：沿用 `docs/api-contract.md` §1–4.2，注册、编辑、启停、轮换、吊销仅 ADMIN；列表、详情、状态三角色均可读。先鉴权再查资源；拒绝不触发业务写入或 Broker 操作。设备密码不能作用户 JWT。
- R-02 档案：平台生成唯一 `deviceId`，与主键分离。档案与能力同事务写入；同设备能力编码不重复。编辑不改变身份、启停、运行状态、凭证或版本控制字段；协议类型须在接入侧支持范围内，未知类型显式失败。列表支持分页和条件查询。
- R-03 注册：平台生成高强度随机密钥，F002 确认 EMQX 内置库认证和 ACL 均生效、本地完成提交后，才在该次成功响应返回 `deviceId` 和密钥。平台库只存凭证元数据，连密钥哈希也不存；BCrypt 哈希只在 EMQX 认证库。密钥不进入查询、错误、日志、审计、缓存、队列或补偿记录。
- R-04 轮换：保留 `deviceId`，生成新随机密钥替换旧密钥，新密钥只在成功时返回一次；旧密钥不可重连。建议同时断开旧会话，避免旧连接继续发布。建议首次签发版本 1，成功换发版本加一并更新轮换时间，保留初签时间；响应丢失不可查回或重放明文，只能显式再次轮换。
- R-05 吊销与停用：两者均须同步阻止重连和继续发布，包括已连接会话；停用还要关闭档案。建议单独吊销不改档案开关；停用同时吊销，重新启用只开档案，不复活旧密钥；启用后由 ADMIN 显式轮换恢复接入。启停及吊销不返回密钥。未确认阻断不得报成功（见 D1、D2）。
- R-06 状态：读取 `robot:status:{deviceId}`，未命中回源 MySQL；在线判定只认最后有效心跳，不能以任意遥测、缓存存在或档案启用代替。旧序号或旧事件不得覆盖新状态。失联不代表任务停止，不在本功能改任务或释放资源。
- R-07 失败与审计：每次管理操作记录操作者、设备、动作、时间、结果和 `traceId`；区分拒绝、结果未知、补偿与最终结果。外部部分成功不能用本地回滚冒充撤销；未能确认凭证与 ACL 一致时不发密钥、不声称可用，保留可恢复依据（D2、D3）。
- 保留项：遵守宪法第六、十条和 `docs/message-model.md` §2–3、8；MQTT 3.1.1 + TLS、禁止匿名、`username = clientId = deviceId`，平台服务使用独立凭证。F001 不实现协议适配、认证插件、Topic 规则、心跳消费、遥测存储或调度。
- 未决问题（均待审）：Q1（F002/F007）建议心跳 10s、距最后有效心跳 ≥30s 判离线，均可配置；确认时间来源、无心跳初态及回源水位，`last_report_time` 不一定是心跳。D1（主/F002）确认注册默认启用、吊销后重发路径、停用中轮换限制及旧会话清退。D2（主/A）确认管理端口装配位置、阻断可核验条件、超时与人工处置时限、去重键及迟到操作隔离。D3（主/F012/D）确认档案开关、恢复记录、审计落点、状态写入方与迁移编号。D4（主/A/B）确认下列字段必填性、枚举、可编辑范围和错误映射。

## 验收与交接

| 编号 | 场景 | 预期 | 实际结果 |
| --- | --- | --- | --- |
| AC-01 | 逐一调用设备管理接口：无令牌、OPERATOR、VIEWER、ADMIN | 无令牌 401；两种非管理角色可读、写均 403，拒绝无 Broker 调用；ADMIN 可进入业务校验 | 通过。三角色可读状态，匿名状态查询 401；注册、编辑和凭证写越权 403，未调用管理端。 |
| AC-02 | ADMIN 注册带能力的设备，用响应凭证真实连接 | 档案、能力和首版元数据可查；仅本次返回密钥；TLS 下本机合法上下行通过，错误密码、冒用 clientId、跨设备和通配越权被拒 | 通过。ADMIN 注册双协议两台，真实凭证 TLS 连接、上行发布、订阅指令及跨设备拒绝。 |
| AC-03 | 编辑档案后按条件分页、查详情；传未知协议、重复能力、越权字段或未知 ID | 合法修改不改身份和凭证；分页总数正确；非法输入 400、资源不存在 404，无部分更新 | 通过。编辑后列表与详情核对、非法协议、重复能力、越权字段 400 及未知 ID 404。 |
| AC-04 | 已连接设备轮换；新旧密钥分别重连；模拟成功响应丢失 | 新密钥可用，旧密钥失败，版本仅递增一次；建议清退旧会话；丢失后查询及同请求重试不再返回密钥（D1、D2） | 通过。并发停用返回 409；轮换清退原会话，旧密钥拒绝，新密钥通过；吊销、停用和恢复签发均实测，对照设备正常。 |
| AC-05 | 连接中吊销并重复吊销，再尝试发布和重连 | 成功后网关收不到旧会话新发布，重连被拒；建议重复操作保持已吊销且不增版本，档案仍启用（D1） | 通过。重复吊销成功，旧连接不能续发，重连失败。 |
| AC-06 | 连接中停用，尝试轮换，再启用并换发 | 停用成功即阻断现有发布和重连；建议停用中轮换 409，启用不发密钥，显式换发后仅新密钥可接入（D1） | 通过。停用中轮换 409，启用后旧密钥仍失效，显式轮换恢复。 |
| AC-07 | 状态缓存命中、过期回源；插入旧序号、迟到心跳及仅遥测；推进至超时边界 | 返回最新有效状态，旧值不倒灌；按 Q1 建议 30s 前在线、到点离线，遥测不续心跳；不改变任务 | 通过。30s 等号单测；真实 1s/5s 配置验证缓存、超时回源、详情和列表、乱序、仅遥测、停用及换代。未改任务。 |
| AC-08 | 代理写前明确中断；注册认证写成功但 ACL 失败；轮换远端成功后本地提交失败或进程崩溃 | 均不报成功或交付密钥；明确未写时无新增授权、有效版本不变；部分成功或不确定时重启可查未决操作，核实并阻断残留，不靠还原旧密码恢复（D2） | 通过。写前中断、认证成功但 ACL 失败、代理改密后 MySQL 终态提交失败、阻断时管理端断开均未交付密钥。未知签发隔离；平台重启后阻断重试成功。 |
| AC-09 | 停用或吊销时管理端超时、踢会话失败；恢复网络再对账 | 不返回成功；标明阻断未确认、告警并保留重试；核实重连和现有会话均被阻断后才收敛，耗尽转人工（D2） | 通过。管理端超时返回 500、不交密钥，设备进入 `MANUAL`/`QUARANTINED`；保活迟到写不恢复 ACL 或会话；`MANUAL`/`QUARANTINED` 不宣称远端安全；踢会话失败可在网络恢复后重试并核实清退；三次 `BLOCK` 失败后停止重试转人工，远端未清退时明确保留事实；数据库停用且凭证吊销，平台重启后自动补偿收敛。`device_acceptance.py` 覆盖。 |
| AC-10 | 并发轮换与停用、重复注册请求、旧补偿迟到 | 同设备冲突不并行下发；同键注册不重复建档或重发密钥；旧操作不覆盖新版本，停用成功后无旧操作恢复接入（D2） | 通过。真实迟到注册只留用户残留、不生成 ACL，平台保持隔离与阻断；同键并发注册仅一次生效且只返回一次密钥；轮换与停用双向及同时竞争恰好一个赢家，失败方无 Broker 调用；旧操作不覆盖新版本，停用成功后无旧操作恢复接入。`device_acceptance.py` 覆盖。 |
| AC-11 | 取注册、编辑、启停、轮换、吊销和补偿轨迹，检查查询、存储、审计及异常日志 | 按操作者、目标、动作、时间、结果、traceId 可追溯；除规定的一次性交付外不出现密钥、令牌、密码或堆栈响应 | 通过。六类审计动作 `REGISTER_DEVICE`、`EDIT_DEVICE`、`ROTATE_CREDENTIAL`、`REVOKE_CREDENTIAL`、`DISABLE_DEVICE`、`ENABLE_DEVICE` 均可按操作者、目标、动作、时间、结果和 `traceId` 追溯；补偿与拒绝结果分阶段记录。设备、能力、操作、审计表及应用日志中未出现任何一次性交付密钥、用户 JWT、密码或仪表盘密码；除注册/轮换成功响应外无密钥回显，错误响应不含堆栈。 |

对照 `docs/progress.md` 的 M1 集成计划（以下为联验前置和断言，不是实测结果）：

- M1-01 → AC-01、02、11：准备三个单角色账号与匿名请求，拒绝组比对设备数和管理调用数不变；ADMIN 分别注册两种协议的设备，密钥仅经受限运行时交给 F011，不传用户 JWT。
- M1-02 → AC-02：两设备独立身份，合法收发作对照；与 F002 核对身份不一致、跨设备及通配越权被 Broker 拒绝，另一台保持在线。
- M1-03 → AC-07：两设备有有效心跳后注入重复和乱序，停一台心跳但保持遥测；跨越已审阈值并清缓存，状态 API 回源不得恢复陈旧在线值。
- M1-04 → AC-04 至 AC-06：轮换、吊销、停用各用独立在线样本，对照设备持续发布。按 D1 检查轮换旧会话；吊销和停用后从旧会话发新标识消息，Broker 与网关无新投递，旧凭证均不可重连，对照设备不受影响。
- M1-05 → AC-08 至 AC-11：核对写前、部分写入、提交失败和结果未知的代理观测、平台版本、审计与重试。只有确认未写且无迟到请求时才允许安全重试；不确定时先隔离对账，不能确认则转人工。

## 设计（Plan，按需填写）

- 模块边界与类设计：B 的 `DeviceController` 校验并转换，`DeviceApplicationService` 编排档案与状态查询，`CredentialApplicationService` 管理签发、收回和恢复，`Device` 约束可编辑字段和凭证转换；领域不依赖 HTTP/MQ。F012 提供用户身份、注解及审计契约。F002/A 提供接入能力清单和 EMQX 管理适配，负责认证库、ACL、连接身份校验、会话阻断及结果核实。建议由平台注入 A 的管理适配实现，不引入独立认证服务；不跨域访问 Mapper。F002 提供心跳事实，F007/D 负责最新状态消费与防乱序，Phase 1 写入归属待协调。
- 接口契约 / 数据模型 / 消息模型：遵循 `/api/v1`、Bearer JWT、`{code,message,data,traceId}`、UTC ISO-8601；以下为 D4 候选 Schema。`POST /devices` 输入 `deviceName,deviceType,manufacturer,model,protocolType,protocolVersion,mapId?,capabilities?`，能力项为 `capabilityCode,capabilityValue`；`PUT /devices/{deviceId}` 建议仅编辑名称、厂商、型号、地图、能力并携带预期 `version`。注册及 `POST /devices/{deviceId}/credential/rotate` 的成功 data 为 `deviceId,deviceSecret,credentialVersion`，禁止缓存。相同前缀的 `POST enable`、`disable`、`credential/revoke` 仅返回开关和凭证元数据。
- `GET /devices` 建议按 `deviceId,deviceType,mapId,onlineStatus` 过滤，`pageNum` 从 1 起、`pageSize` 默认 20 上限 100，返回 `total,records`；列表与 `GET /devices/{deviceId}` 只投影档案、能力、开关、版本和安全元数据；`GET /devices/{deviceId}/status` 返回 `onlineStatus,runningStatus,batteryLevel,lastReportTime`。冲突 409、规则不满足 422；外部结果未知建议 500 + `traceId`，不透传上游错误。无新增 MQTT 消息；设备限自身六类上行发布和自身 command 订阅。
- `docs/data-model.md` §1–3、6：复用 V1 的 `robot_device`（`device_id` 唯一，`version` 与 `credential_version` 分离）及 `robot_device_capability`（设备与能力编码联合唯一）。基线未列独立启停位、心跳水位及操作恢复字段。建议 `deploy/mysql/migration/V{n}__device_access_recovery.sql` 补齐获批缺口，按设备、操作键唯一并索引待处理状态，记录动作、期望版本、阶段、重试次数与追踪标识，不存密钥。回退先停新写、清点并处置未决 Broker 状态，保留证据，兼容回退应用，必要时另发 Flyway 修正，不逆改 V1。
- 并发、幂等与恢复（D2 建议）：先在本地短事务以唯一操作键和 `version` CAS 预占，持久化处理意图及审计，再在事务外调用管理端，最后以操作键及版本校验提交结果与审计，提交后失效缓存（TTL 兜底）。对齐 F002：B 传操作键、动作、`deviceId`、预期凭证版本、`traceId`，仅注册和轮换短暂传密钥；A 返回关联标识、成功/失败/不确定、认证/授权/清退核实结果及脱敏原因。建议注册和轮换引入经批准的请求幂等键；同键异参或已交付重放返回 409。未决时串行隔离该设备并优先处置阻断请求；不能只靠本地 CAS 排除迟到的远端写入。
- 注册或轮换部分失败时，先核实在途请求是否结束，再按设备隔离、清退并核实残留，不能从“用户存在”推断密码正确；不自动重发明文。阻断失败时保留禁止放行意图，有限重试并核实，重启扫描未决记录；无法排除迟到写或无法确认阻断则持续隔离、告警转人工，不开放下一次签发。管理面不可达时既有 MQTT 会话可能仍可发布，不能将本地标记当作已阻断证据。成功已提交仅响应丢失则不补偿删除，由管理员重新换发。
- 设计模式选型（变化点 → 模式 → 装配 → 放弃的替代方案）：外部管理调用与领域语义不同 → 端口/适配器 → 应用注入 A 提供的管理端口实现 → 不在业务层直调 EMQX 或按厂商分支。协议策略注册表只在 F002；凭证规则用普通领域方法，不另建框架。
- 已加载编码规范技能：`java-spring-patterns`、`distributed-microservice-architect`。
- 测试策略：JUnit 5 + Mockito 校验拒绝与分支，Testcontainers MySQL/Redis 验证迁移、CAS、缓存和恢复；与 A/E 用固定版本真实 EMQX、TLS 和模拟器验证会话与 ACL，以订阅端收包及 Broker 证据判断，不用本地发送返回值代替。按实际模块执行 `mvn -pl robot-application/device-application,robot-interfaces/rest-api -am test`，最终 `mvn clean verify`（均未执行）。

## 实现计划（Tasks）

- [x] T01 档案、能力约束与仓储事务（仅 G1-05 编码，真实验收另计） → 文件：`robot-domain/device-domain/`、`robot-application/device-application/` ｜ 依赖：V1、D3/D4、A 协议清单 ｜ 覆盖：AC-02、AC-03 ｜ 先写失败测试：`invalidCapabilityRollsBackProfile`
- [x] T02 接入鉴权、档案 API 与安全投影（仅 G1-05 编码，真实验收另计） → 文件：`robot-interfaces/rest-api/`（设备接口） ｜ 依赖：T01、F012 安全骨架 ｜ 覆盖：AC-01、AC-03、AC-11 ｜ 先写失败测试：`viewerCannotMutateDevice`
- [x] T03 实现签发、轮换、吊销与启停编排（仅 G1-05 编码，真实验收另计） → 文件：`robot-application/device-application/`、`robot-interfaces/rest-api/`（设备接口） ｜ 依赖：T02、D1/D2、A 管理端口、F012 审计契约 ｜ 覆盖：AC-02、AC-04、AC-05、AC-06、AC-11 ｜ 先写失败测试：`disableMustTerminateActivePublisher`
- [x] T04 实现操作预占、补偿和重启对账（仅 G1-05 编码，真实验收另计） → 文件：`robot-application/device-application/` ｜ 依赖：T03、主 Agent 协调恢复迁移、A 核验能力 ｜ 覆盖：AC-08、AC-09、AC-10、AC-11 ｜ 先写失败测试：`restartAfterRemoteSuccessFencesLateRotation`
- [x] T05 实现状态查询与回源 → 文件：`robot-application/device-application/` ｜ 依赖：T01、Q1、F002/F007 状态契约 ｜ 覆盖：AC-07 ｜ 先写失败测试：`telemetryCannotExtendHeartbeatDeadline`
- [x] T06 执行真实接入与故障联验 → 文件：`robot-interfaces/rest-api/src/test/`（设备用例） ｜ 依赖：T04、T05、F002、F011、F012 ｜ 覆盖：AC-01 至 AC-11 ｜ 先写失败测试：`partialProvisionNeverReturnsSecret`（M1 范围；真实脚本见 deploy/tests/）

## G1-05 开发交接（未合并）

- D1–D4 依主 Agent 指令采纳本批口径。身份固定 `rb-` 后接 32 位小写十六进制，由平台生成。注册必填名称、类型、厂商、型号、协议 MQTT_VENDOR_A/B 和版本字符串 1.0。注册及轮换必传 `Idempotency-Key`（非空，最多 128 码点），全局唯一，持久化请求键摘要，不存密钥或其摘要；已预占键不可重用。
- 实际文件：`deploy/mysql/migration/V4__device_access_recovery.sql`；device-application 的 DeviceModels、DeviceStore、DeviceService、DeviceServiceTest；rest-api 的 DeviceController、UserWebConfiguration、DeviceControllerTest；本变更。按分工仅在应用层使用 JdbcTemplate 和短事务，未另设领域模块。控制器与服务位于 com.robot.inspect.device 下，平台提供 DeviceBroker、Clock、SecurityAudit、事务管理及扫描装配。未交付临时 POM 或端口副本。
- 事务外调用 Broker。持久化 IN_FLIGHT 和 INTENT 后才下发，成功终态与 RESULT 同事务；明确未写的签发撤草稿或恢复旧状态。失败阻断先提交 BLOCK_PENDING，再独立尝试失败审计，避免审计故障延误阻断；补偿状态与 COMPENSATION 同事务。每 10 秒扫描，单轮最多 10 条，租约 120 秒，最多三次 BLOCK，失败退避 10/20 秒。无法排除迟到写或耗尽时 MANUAL + QUARANTINED 保留占用并告警；人工须在管理端确认无在途写、清退和复核残留，不以本地隔离宣称远端已安全。网络或数据库不可用期间仍可能存在旧会话。
- 测试证据在工作区 `work/g105b/`。Java 21，`mvn -B -o -ntp -f work/g105b/check/pom.xml -pl :rest-api -am clean test -DargLine="-javaagent:$HOME/.m2/repository/org/mockito/mockito-core/5.17.0/mockito-core-5.17.0.jar"`；服务单跑替换为 `:device-application`。红灯 red.log、red-web.log（实现类缺失），red-recovery.log（厂商型号缺失未拒、持续审计异常延误阻断）；修复后 green-recovery.log 共 55 项通过，含设备 13 项服务和 4 项 Web。仓储、代理接口使用测试替身，非真实联验。
- 开发窗口交付时尚未集成，后续已完成 V4 与平台装配及分项验收，见文末。T05、AC-07 不在本批；T06 未完成。未修改原项目，未启动容器。

### G1-05 主 Agent 交接 · 2026-12-22

开发补丁已复审集成。执行 deploy/README.md 的 device_acceptance.py，真实 MySQL 8、EMQX 5.8.8、MQTT TLS 与平台 HTTP 通过，故障由仅限测试的本地管理面转发器和临时库约束注入。旧实现清退后 150ms 即放弃，真实空闲连接约 5.1s 才消失，补失败反例后采用最长 8 秒、最多 20 次复核，超时仍不确认。原项目 mvn -B -ntp -o clean verify 共 101 项通过，认证回归通过。详见 docs/progress.md。只验本批，未合并主规格。

### G1-06 单 Agent 设计与实施（2026-12-22）

沿用 Q1。F011 在原 MQTT 会话切换遥测、重放原帧，F002 校验主题和类型，接入时间随消息传递。状态消费者按设备串行，按消息 ID 去重并比较序号和事件时间。F001 查询使用心跳接收时间计算绝对截止点，无心跳离线。模式选型沿用双协议适配器，时间比较使用纯值对象。跨模块仅扩展上行与状态读接口，保留旧心跳入口、注册和权限规则。先测边界、乱序和协议，再联验存储与消息。

V5 设计：device_heartbeat 每台一行，保存凭证版本、最后消息 ID、序号、事件及首次接收 UTC 毫秒。设备行锁串行化凭证核验和水位替换，不改档案 version。状态 GET 沿用全角色与详情校验，返回 deviceId、onlineStatus、runningStatus；过期、无心跳、失效凭证均离线。历史 messageId 去重仍须在消费端实现。停写可回退应用，保留 V5。

- G1-06 T05 部分实现。DeviceStatus、HeartbeatWatermark、V5、DeviceStatusController 和 UserWebConfiguration 已修改或新增。AC-07 仅时间边界、凭证代次及防倒退单测通过；未验证 SQL、并发、接口权限及真实回源。Redis 未接，档案 online_status 尚不随心跳更新。T06 未通过，其他 AC 沿用历史记录。命令见 docs/progress.md 末尾。

### G1-06 续接设计（2026-12-22）

仅心跳和电量遥测。正式档案通过受控 RabbitMQ 内部请求返回协议和有效凭证代次，网关不读他域表；复用策略注册表，TLS 独立身份，收到即取 UTC 毫秒。统一消息附带接收时间和代次，持久队列确认路由和发布后才完成 QoS1 接收。平台单写，失败有限退避重试后死信。V6 增加设备消息去重与电量水位，保留 V1–V5；回退先停接入并保留表。事务提交后按水位版本更新 Redis，超时不续命，档案按同一截止点过滤。默认关闭接入，显式启用，不更改外部认证、角色或 REST 路径。先运行正式注册双协议失败用例，再接线并独立复跑 M1。已加载 java-spring-patterns、distributed-microservice-architect。

2026-12-23 补充：轮换后状态 API 已离线但旧代 Redis 在线键仍有 4697ms。凭证预占事务发布设备标识事件，由平台适配层在提交后清除旧状态，不在本地事务内访问 Redis。Redis 不可用时以数据库凭证状态、代次与状态修订号校验，过期绝对截止点不变。

### 2026-12-23 G1-06 交接（本目标通过）

DeviceStatus、HeartbeatWatermark、DeviceStore、DeviceStatusController、UserWebConfiguration、RedisDeviceStatus 与 V5/V6；DeviceStatusTest、HeartbeatWatermarkTest、device_acceptance.py、heartbeat_acceptance.py。档案和分页按绝对时间投影，不将旧 online_status 列当实时事实。AC-01 至 11 的 M1 子集复验通过，AC-09/10 原有未穷举范围保留。

单 Agent 开发后停写，同一执行者在新环境独立运行 `mvn -B -ntp -o clean verify`（107 项全过）、`python3 -B deploy/tests/device_acceptance.py -v` 和 `python3 -B deploy/tests/heartbeat_acceptance.py -v`（各 1 项通过）。命令、失败反例和证据见 deploy/README.md G1-06、docs/progress.md 同日交接。仅 M1 结论，不归档、不合并、不继续开发。

### 2026-12-24 验收收口（AC-01 至 AC-11 通过）

- 单 Agent 独立核对全部 AC 并补齐 AC-09、AC-10：真实 MySQL 8、EMQX 5.8.8、MQTT TLS、RabbitMQ、Redis 7 与平台 HTTP 下，管理端超时/保活迟到写、清退失败重试与三次 BLOCK 耗尽转人工、同键并发注册、轮换/停用双向及同时竞争均由 `device_acceptance.py` 实测；六类审计与密钥脱敏同时核验。
- 证据：`python3 -B deploy/tests/device_acceptance.py -v` 1 项通过（170.692s）；`python3 -B deploy/tests/heartbeat_acceptance.py -v` 1 项通过（66.404s，`Gateway exception types: []`）；Java 21 全量构建 13 个 Maven 模块、22 个 Surefire XML、112 项测试，0 失败、0 错误、0 跳过（`mvn -o -B -ntp clean verify` 挂载 Mockito javaagent）。
- 全量验收通过，已生成 v1 主规格 `specs/F001-device-management.md` 并归档本变更。`device_acceptance.py` 扩展了故障注入、迟到写与并发场景；`heartbeat_acceptance.py` 修复继承夹具 `raw_api` 绑定。未修改 AC 预期与冻结决策。
