# CHG-F002 设备接入与协议适配

> 已按单站单平台实例 MVP 合并并归档。生效规格见 [F002 v1](../specs/F002-device-access.md)，验收及生产上线前置条件见 [G6-03](../docs/g6-03-acceptance.md)。以下保留变更和验收记录。
主规格 `specs/F002-device-access.md`。基线 新建。当前阶段 已按 MVP 合并归档。优先级 P0。负责 Agent A（开发 Agent 1，D 协同状态联调）。

## 变更范围

- 原因与目标：Phase 1 让 F001 注册的两种格式设备经真实 EMQX 安全接入，统一上行消息，并通过 F011 验证在线状态闭环。无 F002 主规格；已有 Phase 0 工程和独立代理验收，网关原有健康及安全边界不变。以下为拟新增规则，无修改或删除，不自动生效。
- R-01 新增连接边界：固定版本 EMQX，MQTT 3.1.1 强制 TLS，客户端校验证书链和主机名。禁匿名、明文回退。内置数据库用户名/密码认证，BCrypt 保存，设备连接时强制 `username = clientId = deviceId`。仅验证密码或仅靠 Topic 限权均不算身份绑定。
- R-02 新增凭证交接：F001 负责 ADMIN 入口、生成业务 ID 与高强度随机密钥、元数据和一次性响应；A 提供 EMQX Management API 适配。注册须确认认证库及 ACL 均就绪；轮换后新密钥可用、旧密钥不可重连。吊销或停用须阻断现存连接的发布及后续连接。失败或结果不明不得报告成功或回显密钥。
- R-03 新增最小权限：设备只可发布 `robot/{deviceId}/` 下 `heartbeat`、`telemetry`、`status`、`event`、`command/ack`、`command/result`，只可订阅自己的 `command`。其余默认拒绝。平台独立 MQTT 凭证只订阅全部六类上行、发布指令；管理凭证另行隔离。心跳 QoS 0 或 1，其余六类 Topic 均为 QoS 1。
- R-04 新增协议适配：以已登记的 `protocolType` 选择 `DeviceAdapter`，两种格式转换为同一 `DeviceMessage`。拒绝未知设备、无效资格、未知类型或版本、非法字段及 Topic 与报文身份或类型冲突；不把原报文透传给业务层。
- R-05 新增上行交付：网关标准化后发往 RabbitMQ；持久化消息、消费确认、有限重试及死信。重投保留 `messageId`，消费端独立幂等。状态更新按序号和事件时间防乱序；仅有效新心跳刷新存活依据，超时离线，重连同步状态。离线事件不等于任务已停止。
- R-06 新增指令接入边界：封装 QoS 1 下行及 Broker PUBACK 证据，区分应用层 `COMMAND_ACK` 与 `COMMAND_RESULT`。按设备和 `commandId` 交接，调用返回不代表 PUBACK，PUBACK 不代表设备接受，ACK 不代表成功。
- 保留项：[宪法](../docs/constitution.md) 第五、六、十条及 [消息模型](../docs/message-model.md) §1–3、§5、§7–8 不变。不新增 REST、表或迁移；F001 管档案和状态查询，F006 管 Outbox、重试与状态机，F007 及后续消费域不在本单实现。共享契约及部署文件由主 Agent 协调。
- 已审边界（见 [进度](../archive/progress-history.md)）：EMQX 5.8.8，拒绝保留名 `__rejected_identity__`，重新启用不复活已吊销凭证。Q1 默认 10s 心跳、距最后有效心跳达到 30s 离线，可配置。接入侧首次 UTC 接收时间与设备事件时间分离；重复、乱序、遥测及队列重投不能续期，D 单写水位，B 查询。此批仅解码，不计时或更新状态。
- T03 心跳：按可信登记选择 `MQTT_VENDOR_A`（消息模型 §1）或 `MQTT_VENDOR_B`（依次 `mid,id,kind,ts,seq,trace,v,body,protocol`），只收 `robot/{deviceId}/heartbeat`、类型 `HEARTBEAT`、版本字符串 `1.0` 和空对象。拒绝不合格身份、跨格式、缺失/重复/额外字段和隐式类型转换。输出完整九字段，不复用模拟器代码。
- 未决问题：B/A 管理端口装配、迟到操作隔离、凭证幂等键及恢复迁移；B 提供可信档案获取契约；A/D 协调首次接收时间传递、持久化、时钟偏差及路由；其余报文与指令关联另审。本片按 F011 从 1 起的样例校验正整数序号和正 UTC 毫秒，零值兼容性待确认，不据本片冻结全局取值范围。

## 验收与交接

| 编号 | 场景 | 预期 | 实际结果 |
| --- | --- | --- | --- |
| AC-01 | 固定版本容器启动；已注册设备以可信 TLS、MQTT 3.1.1 正确身份连接；分别试明文、不可信 CA、主机名不符 | 正例建立会话；反例不能建立可用会话，无降级；记录镜像版本与脱敏握手结果 | 通过（代理专项 + 正式 TLS 正例）。固定 EMQX 5.8.8；已注册设备以可信 TLS、MQTT 3.1.1 正确身份建立会话；明文、不可信 CA、主机名不符均不能建立可用会话且无降级，代理专项记录脱敏握手结果。 |
| AC-02 | 匿名、未知用户、错密钥、甲的有效凭证配乙的 clientId；乙同时保持在线 | 均在接入阶段失败，未获得会话，乙不被顶替；有脱敏拒绝证据 | 通过。正式双机错密、错配拒绝且对照在线；匿名、未知用户、错密钥、甲凭证配乙 clientId 等拒绝及原连接存活由代理专项证据覆盖，无敏感信息泄露。 |
| AC-03 | 匿名、VIEWER、OPERATOR 依次尝试注册；ADMIN 通过 F001 注册两台；检查认证库、平台库、各查询、日志与审计 | 匿名 401、越权 403，无建档或管理调用；成功提交后仅此次返回密钥，Broker 使用 BCrypt，平台仅有元数据；查询、日志和审计均无密钥 | 通过。匿名 401、VIEWER/OPERATOR 403 且无建档或管理调用；ADMIN 正式注册双协议两台，成功提交后仅该次返回密钥；EMQX 使用 BCrypt，平台库仅有元数据，查询、日志与审计无密钥。 |
| AC-04 | 独立样本保持真实连接，分别轮换、吊销、停用；成功后从原会话发新标识消息并重连，另有正常设备持续发布 | 轮换仅一次返回新密钥，新可连旧不可连，旧会话按获批 D1 检查；吊销、停用后原会话被清退且不可发，重连被拒，Broker 与网关无该新投递；对照设备正常，元数据一致 | 通过（代理专项 + 正式链路）。正式轮换仅一次返回新密钥、旧会话清退、旧密钥拒连、新密钥可连；吊销与停用后原会话被清退且重连被拒，恢复签发后仅新密钥可接入；对照设备正常，元数据一致。 |
| AC-05 | 分别在 Broker 写前中断、认证已写但 ACL 失败、远端成功而本地未提交时崩溃、清退超时；恢复后重试并模拟迟到操作 | 写前无残留；部分成功或未知不交密钥、不报成功；按 D2 查审计、隔离并核实残留，旧操作不恢复权限。恢复后两侧一致，不能确认则告警转人工、不得重签 | 通过 MVP 范围。写前中断、认证成功但 ACL 失败、远端改密后本地提交失败、管理端断开及补偿重试均有真实证据，未交密钥且按 D2 隔离核实；G6-03 复验迟到注册和轮换写入后未恢复 ACL，清退失败耗尽转人工隔离。远端写成功与本地提交之间强制终止平台后，重启扫描阻断残留并保留人工复核。 |
| AC-06 | 两设备逐项发布各自六类上行、订阅各自指令；独立平台端收发，另试平台发布上行和订阅下行 | 七类合法路径按 R-03 的方向和 QoS 到达，仅目标设备收到指令；平台反向操作被拒 | 通过。沿用代理方向、QoS、隔离和下行实测。G4-01 另实测正式设备六类上行与双协议完整指令回执。 |
| AC-07 | 甲发布乙的上行、自己或乙的指令、未知路径；订阅乙指令、自己上行、`robot/+/command`、`robot/#` | EMQX 拒绝每项；结合授权拒绝记录、订阅结果及合法对照流量确认无越权投递，不以 publish 返回或 PUBACK 判定授权成功 | 通过 MVP 范围。代理专项覆盖甲发乙上行、越权订阅及通配等 ACL 正反例；正式注册设备补验跨设备上行、发布自身或其他设备的指令及未知 Topic，订阅他人指令、自己的上行及两类通配均被拒绝，对照在线。 |
| AC-08 | 两种格式各发六类上行；另测注册表重复、缺实现、运行时未知协议或版本、损坏载荷、伪造 deviceId 或类型 | 合法消息九字段与约定样例逐项相符；装配错误启动失败；非法输入显式拒绝，无业务投递或心跳续期 | 通过 G4-01 上行范围。FullUplinkTest 逐字段断言两种格式各六类；真实链路核对类型路由、伪造身份拒绝。沿用注册表、坏载荷与错版本反例。 |
| AC-09 | 两种格式经 F011 发心跳与状态，重投相同 messageId、迟到旧序号和旧事件；停心跳但继续遥测，跨阈值后清除该设备缓存再查询，最后重连并发新心跳 | F001 状态查询与 Redis 一致，旧包不回退或延寿；Q1 距最后有效心跳首次接收时刻小于阈值在线、达到阈值离线；缓存有 TTL，MySQL 回源不得恢复陈旧在线状态；重连同步后恢复 | 通过（心跳驱动状态查询）。双协议心跳、仅遥测、历史 `messageId` 重放、旧序号/旧事件、绝对 TTL、清缓存、超时离线、停用与换代、重连均经真实依赖验证；独立 `status` 报文未验，归 G4-01。 |
| AC-10 | 断开 RabbitMQ 后恢复；重投同一消息，令一条测试消费路径持续失败 | 可观察发布失败与恢复，重要消息可追踪，无静默丢弃；消费成功才确认，重复无重复业务效果，失败按批准上限入死信，不阻塞其他队列 | 通过 G4-01 范围。沿用 RabbitMQ 停机恢复证据，本轮验证重复帧仅一份收据、连续消费失败后各一条死信，既有心跳消费仍在线。[G6-02 故障矩阵](../deploy/README.md#g6-02--故障恢复) 复验 RabbitMQ 中断时网关记录交付失败，恢复后 QoS1 重投推进水位并排空队列。 |
| AC-11 | 真实下行分别观察无 PUBACK、只有 PUBACK、随后设备 ACK、结果及重复 ACK；混入错误设备关联 | 仅实际 PUBACK、合法设备 ACK 分别提供发送和接受证据，结果单独交付；无伪确认或串单。F006 联调时校验 `broker_ack_at`、`device_ack_at` 分列与任务状态 | 通过 MVP 范围。F006 联验实测双协议 PING、`broker_ack_at` 与 `device_ack_at` 分列、`execution_result`、无 ACK 时原 `commandId` 重发 4 次后 `retry_count=3`/`TIMEOUT`、仅 PUBACK 时 `device_ack_at` 为空、重连恢复原 ID；`OutboxClaimScenario` 验证早到 RESULT/ACK 不替代 PUBACK、PUBACK 后可收敛。`CommandOutcomes`/`CommandDelivery` 按 `command_id + device_id + credential_version` 关联并用 `COALESCE` 保护日期/结果。[G6-02 故障矩阵](../deploy/README.md#g6-02--故障恢复) 实测无 PUBACK、无设备 ACK 两种超时、早到 RESULT 收敛及重复 ACK/RESULT 不覆盖终态。G6-03 在真实 MySQL 中复验错误设备和错误凭证代次的反馈均不落库。真实 MQTT 复验设备 A 上报指令 B 的关联 ID，经真实接入及投递后不变更 B 的确认或结果，B 自己反馈后成功。 |
| AC-12 | 中断并恢复 Broker、重启网关，检查订阅、健康端点、指标和日志 | 恢复后新消息可达，不重复生效；连接、接入 TPS、在线/离线、积压与失败可观测，可按可用关联 ID 排查，证据不含凭证 | 通过 MVP 范围。EMQX/网关重启后健康恢复、新帧可达，失败日志脱敏有证据；[G6-02 故障矩阵](../deploy/README.md#g6-02--故障恢复) 复验网关重新订阅、在线与积压指标、交付失败日志。G6-03 已通过专用回环监听直接采集 MQTT 连接和上行发布/失败计数。RabbitMQ 中断使失败计数增长，恢复后发布计数增长，平台离线指标和积压恢复同时验证。容量见总验收。 |

与 [M1 集成计划](../archive/progress-history.md) 对照：M1-01 → AC-03；M1-02 → AC-01、AC-02、AC-06、AC-07；M1-03 → AC-08、AC-09；M1-04 → AC-04；M1-05 → AC-05。A 提供 Broker 侧证据和管理调用故障点，B 提供提交前后故障点及审计，E 提供真实会话，主 Agent 独立复跑。

代理证据引用：[进度 · M1 F002 代理侧独立验收](../archive/progress-history.md)（2026-12-20）和 [部署说明](../deploy/README.md)。主 Agent 在隔离 EMQX 执行 `python3 -B deploy/tests/broker_acceptance.py -v`（五组）及 `python3 -B deploy/tests/probe_tls.py`。本批未重跑代理，不把临时账号等同于 F001 注册。F011 的真实 MQTT 证据不替代网关解析验收。

## 设计（Plan，按需填写）

- 模块边界与类设计：`infrastructure-mqtt` 的 `EmqxDeviceBroker` 实现主 Agent 提供的 `common-core` 端口 `DeviceBroker`。F001 在本地事务外调用 `apply(action, deviceId, secret, operationId, expectedVersion, traceId)`，平台负责版本预占、迟到操作隔离、审计与最终清零。管理请求不经设备 Topic，不写业务状态。
- G1-05：仅允许 `rb-` 加 32 位小写十六进制设备身份；注册先创建普通认证用户后写自己的七条规则，回读双方核实。轮换需清退旧连接，允许吊销后重新签发。REVOKE、DISABLE、恢复用 BLOCK 均移除认证、ACL 并清退，复核三者均不存在，允许重复。只有明确未写设备资源时可回 NOT_APPLIED；写入结果不明、核实失败回 UNKNOWN，不凭存在性猜测密码或盲目重发。
- 接口契约 / 数据模型 / 消息模型：沿用 [API §4.2](../docs/api-contract.md) 的 `/api/v1/devices` 注册及 `/{deviceId}` 下的轮换、吊销、启停和状态查询。建议 A 向 B 提供支持的协议类型及版本清单；B → A 同步提供操作键、动作、deviceId、期望凭证版本、traceId，只有注册/轮换短暂传入密钥；A → B 仅返回 `SUCCESS`、`NOT_APPLIED` 或 `UNKNOWN`。操作键、版本和追踪标识由平台关联，不代表 Broker 提供版本比较或幂等保障。B 维护 `robot_device` 的 `credential_status`、`credential_version`、创建/轮换时间及独立行版本 `version`；密钥及哈希不进平台库、事件、缓存、重试记录或日志。独立网关通过获批的 B 应用契约或事件取得协议、启停及凭证有效性，缺失不默认放行。
- 对齐 F001 D1–D4（待审）：建议平台注入 A 管理适配，B 持久化意图并按操作键及版本预占 → 事务外调用 A → B 核实并提交、失效缓存后才一次性交付。结果未知先隔离该设备的签发，核实在途写入已终结，再封禁、清退、复核；不能以用户存在证明密码已生效，亦不能凭本地回滚或管理面失联宣称已阻断。阻断未确认由 B 留痕、有限重试、重启对账、告警转人工。已提交仅响应丢失不补偿删除、不重发明文，显式换发。建议启用不复活旧凭证，须显式轮换。
- 消息时序：EMQX 按身份及 ACL 放行 → 网关按 Topic 与档案选适配器 → `heartbeat/telemetry/status/event/command/ack/command/result` 分别按 R-03 六个完整后缀映射到 `HEARTBEAT`、`TELEMETRY`、`DEVICE_STATUS`、`DEVICE_EVENT`、`COMMAND_ACK`、`COMMAND_RESULT` → RabbitMQ。保留 `messageId`、`deviceId`、`messageType`、`timestamp`（UTC 毫秒）、`sequence`、`traceId`、`schemaVersion`、`payload`、`protocolType`。下行由 F006 提供已持久化且未过期的指令；网关关联发送尝试与 PUBACK，不改业务状态。
- 并发、幂等与恢复：建议 B 按设备及版本串行化凭证变更，超时先核实再补偿，阻断失败不可宣称已停用；密钥不可取回时重新轮换。吊销/停用同时验证认证失效、ACL 缓存及旧会话清退。建议重要上行待 RabbitMQ 确认且可路由后再完成网关侧接收确认，断点重投能力须实测，不能假定跨系统事务。D 按消费者去重，原子比较状态水位后更新 `robot:status:{deviceId}` 与 TTL；超时判定复核最后有效心跳，防并发重连误判。按 [数据模型 §2–3](../docs/data-model.md) 联调，缺少的持久化字段先提审。
- 设计模式选型（变化点 → 模式 → 装配 → 放弃的替代方案）：两种心跳字段映射 → 策略 + 注册表 → Spring 构造器注入 `List<DeviceAdapter>`，按 `getProtocolType()` 建不可变索引，未知、重复或缺失启动失败。`MqttDeviceAdapter`、`SimulatorDeviceAdapter` 各提供独立字段表，复用严格校验和标准化，不按 Bean 名、顺序或报文自称的协议选择。不在业务 Service 分支判断厂商，不补空的连接或指令方法。
- T03 入口：`DeviceAdapterRegistry.decodeHeartbeat(RegisteredDevice, String, byte[])`。`RegisteredDevice` 是调用方从可信档案提供的最小快照（业务 ID、协议、启用、凭证有效），不得由报文构造；缺失或失效拒绝。精确匹配 Topic，按登记协议解析单一 UTF-8 JSON 对象，拒绝重复键、尾随内容、无效文本、字段冲突和数值越界。错误不附带输入或解析器异常。`DeviceMessage` 是网关本地九字段 DTO，`common-mq` 尚无对应类型，后续共享契约须由主 Agent 审核。解码无共享可变状态，不查询数据库，不消费或确认 MQTT，不向 MQ 发布，不把解析时刻当成接收时间。
- 已加载编码规范技能：`java-spring-patterns`（集合注入、策略注册表和启动校验）、`distributed-microservice-architect`（接入早拒、明确失败边界）。
- 测试策略：JUnit 5 + Mockito 仅做单元边界；Testcontainers / Compose 使用固定版 EMQX、MySQL、Redis、RabbitMQ，联动 F001、F011。以合法对照、Broker 授权记录、独立订阅端、队列与状态快照交叉取证，记录脱敏配置、时间窗及关联 ID。Phase 1 先验接入，F006/F007 未就绪的跨域断言保留未验证。工程就绪后拟执行 `mvn -pl robot-gateway -am test`、对应模块集成测试及 `mvn clean verify`。

## 实现计划（Tasks）

- [ ] T01 验证 TLS、身份绑定与双向 ACL 矩阵 → 文件：`robot-gateway/src/test/`、`robot-infrastructure/infrastructure-mqtt/` ｜ 依赖：主 Agent 固定镜像、证书及部署配置 ｜ 覆盖：AC-01、AC-02、AC-06、AC-07 ｜ 先写失败测试：`EmqxIdentityAclIT`
- [x] T02a 管理适配与回读校验（隔离测试） → 文件：`robot-infrastructure/infrastructure-mqtt/src/` ｜ 依赖：DeviceBroker 契约 ｜ 覆盖：AC-03、AC-04、AC-05 管理侧 ｜ 先写失败测试：`EmqxDeviceBrokerTest`
- [ ] T02b 对接凭证管理与会话清退，验证部分失败恢复 → 文件：`robot-infrastructure/infrastructure-mqtt/` ｜ 依赖：T01、F001 管理端口、F012 权限 ｜ 覆盖：AC-03、AC-04、AC-05 ｜ 先写失败测试：`CredentialLifecycleIT`
- [x] T03a 双协议心跳注册表、校验与标准化（已集成） → 文件：`robot-gateway/src/` ｜ 依赖：主 Agent 已审心跳映射 ｜ 覆盖：AC-08 心跳部分 ｜ 先写失败测试：`DeviceAdapterRegistryTest`、`NormalizationContractTest`
- [ ] T03b 可信档案联接与其余报文 → 文件：`robot-gateway/src/`、`robot-infrastructure/infrastructure-mqtt/` ｜ 依赖：T03a、B 档案契约、其余报文样例 ｜ 覆盖：AC-08 ｜ 先写失败测试：`CapturedHeartbeatIT`，后续逐类扩展契约用例
- [ ] T04 串联真实上行、重投与心跳超时恢复 → 文件：`robot-gateway/`、`robot-gateway/src/test/` ｜ 依赖：T01–T03、F011、B/D 状态与队列契约、Q1 ｜ 覆盖：AC-09、AC-10、AC-12 ｜ 先写失败测试：`HeartbeatRecoveryIT`、`IngressDeliveryIT`
- [ ] T05 验证下行、两级确认与结果关联 → 文件：`robot-gateway/`、`robot-infrastructure/infrastructure-mqtt/` ｜ 依赖：T01、T03、F011，业务断言待 F006 ｜ 覆盖：AC-06、AC-11 ｜ 先写失败测试：`CommandEvidenceIT`

## 当前交接

- 状态：MVP 主规格 v1 已生效，CHG 已归档。
- 验收分布：AC-01–12 根据上表及 G6-03 补验收口；生产部署级切换仍按上线条件另验。
- 关键里程碑与失败记录（完整见 [progress-history.md](../archive/progress-history.md)）：
  - G1-03 心跳解码：首轮红灯（无实现编译失败；孤立代理字符反例 11 项中 2 失败），修复后注册表 4 + 标准化 7 通过；集成后 `simulator_acceptance.py --gateway` 四帧交叉通过。
  - G1-05 凭证交接：`EmqxDeviceBrokerTest` 19 项红灯（2 失败）→ 19 通过；真实 `device_acceptance.py` 中旧会话清退 150ms 即放弃、真实空闲连接约 5.1s 才消失，改为最长 8 秒 × 最多 20 次复核；原项目全量 101 项通过。
  - G1-06 接入：T03b/T04 仅心跳与电量路径完成；故障反例——管理队列不可达 6 秒后 QoS1 重投被重新计时，改为按 MQTT 包号持久化未确认帧（主题+报文摘要+首次接收毫秒），重连/重启后匹配原帧；档案查验排除签发前消息；消费者仅在本地事务完成后确认；MQTT 订阅纳入健康检查。全量 107 项通过。
  - G4-01（2026-12-25）：完整六类上行（含独立 `status`、`event`）通过，`uplink_acceptance.py` 1 组（24.332s）；AC-08、AC-10 按该范围更新为通过。
- G6-02 复验范围：AC-07 的跨设备发布和订阅、AC-10、AC-11 和 AC-12 的上述切片，见 [G6-02 故障矩阵](../deploy/README.md#g6-02--故障恢复)。工作区已有网关修复将重订阅移出 Paho 回调线程，单线程重试并在停机时关闭执行器。
- G6-03 容量返工：先确认端到端延迟集中在归一化前。遥测路由依发布顺序发送后集中等待所有 RabbitMQ 确认，失败继续保留 MQTT 收据，保持重投与幂等语义。随后将 Paho 回调内的处理迁至按设备哈希分片的有界并发派发（`robot.ingress.shards` 默认 24、`robot.ingress.queue.capacity` 默认 256、`robot.ingress.batch.size` 默认 24），同设备严格串行、分片满时回压回调线程而非丢弃或未界堆积，停机排空已接受任务。Paho 启用 `setManualAcks(true)`，回调线程仅入队，分片在 RabbitMQ 全部确认后才调用 `messageArrivedComplete` 发 PUBACK；失败不确认并保留 MQTT 收据供 EMQX 重投。入站、发布、LIVE、阶段计时与 ACK 延迟均有独立指标；TDD 红测 3 项失败 → 6 项通过。指标与生产门槛见 [总验收](../docs/g6-03-acceptance.md#单站生产容量验收线)。
- 双网关隔离复验：可选设备清单与精确订阅实现静态上行归属；未配置保持原订阅。两网关 QoS 1 重投与水位顺序验证通过，首轮混合突发的共享下游未达标；后续沿同一门槛在隔离配置下复验通过，纳入 G6-03 MVP 收口。部署级长稳切换仍是生产上线前置条件。见 [总验收](../docs/g6-03-acceptance.md#双网关按设备分流)。
- 设计落定要点：网关不读他域表，经受控 RabbitMQ 内部请求取得协议与有效凭证代次；统一消息附接收时间与代次；持久队列确认路由与发布后才完成 QoS1 接收；V6 增加设备消息去重与电量水位；事务提交后按水位版本更新 Redis；接入默认关闭、显式启用。
- 未完成/缺口：AC-05 关键迟到写与进程崩溃边界已复验；AC-07、AC-11 的正式设备与 MQTT 复验见上表；AC-12 已验专用监听与故障指标，容量见总验收。G6-03 缺口见 [P0 总验收](../docs/g6-03-acceptance.md)。
- 下一步：验收专用 3 秒重投已移入隔离覆盖；基础 Broker 配置的双网关 QoS 1 恢复也已复验。证据脚本 `deploy/tests/{broker,simulator,uplink,device,heartbeat}_acceptance.py`，说明见 `deploy/README.md`。
