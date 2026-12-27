# 设备管理与设备凭证生命周期

当前版本 v1。适用范围 管理员对设备档案与接入凭证的注册、编辑、查询、启停、轮换、吊销及运行状态查询。优先级 P0。所属 Feature F001。

## 已接受的规则

- R-01 权限：沿用 `docs/api-contract.md` §1–4.2，注册、编辑、启停、轮换、吊销仅 ADMIN；列表、详情、状态三角色均可读。先鉴权再查资源；拒绝不触发业务写入或 Broker 操作。设备密码不能作用户 JWT。
- R-02 档案：平台生成唯一 `deviceId`（`rb-` 后接 32 位小写十六进制），与主键分离。档案与能力同事务写入；同设备能力编码不重复。编辑只允许名称、厂商、型号、地图和能力，不改变身份、启停、运行状态、凭证或版本控制字段；未知协议、重复能力或越权字段显式拒绝。列表支持分页和条件查询。
- R-03 注册：平台生成高强度随机密钥，F002 确认 EMQX 内置库认证和 ACL 均生效、本地完成提交后，才在该次成功响应以 `Cache-Control: no-store` 返回 `deviceId` 和 `deviceSecret`。平台库只存凭证元数据，连密钥哈希也不存；BCrypt 哈希只在 EMQX 认证库。密钥不进入查询、错误、日志、审计、缓存、队列或补偿记录。注册预占 `Idempotency-Key`（非空、最多 128 码点、全局唯一并保存请求键摘要），已预占键不可重用；同键重放不再交付密钥。
- R-04 轮换：保留 `deviceId`，生成新随机密钥替换旧密钥；新密钥只在成功时返回一次。首次签发版本为 1，成功换发版本加一并更新轮换时间、保留初签时间；旧密钥不可重连并断开旧会话。响应丢失不可查回或重放明文，只能显式再次轮换；轮换须携带 `Idempotency-Key`，同键重放不二次交付。
- R-05 吊销与停用：两者均须同步阻止重连和已连接会话继续发布；停用还关闭档案。单独吊销不改档案开关，重复吊销保持已吊销且不增版本；停用同时吊销；重新启用只开档案，不复活旧密钥，须由 ADMIN 显式轮换恢复接入。启停及吊销不返回密钥。未确认阻断不得报成功。
- R-06 状态：读取 `robot:status:{deviceId}`，未命中回源 MySQL；在线判定只认最后有效心跳的接收时间，不能以任意遥测、缓存存在或档案启用代替。默认心跳 10 秒、距最后有效心跳达到 30 秒判离线，均可配置；无心跳初态离线。旧序号、旧事件、遥测及队列重投不得覆盖或延长新状态。失联不代表任务停止，本功能不改任务或释放资源。
- R-07 失败与审计：每次管理操作记录操作者、设备、动作、时间、结果和 `traceId`；区分拒绝、结果未知、补偿与最终结果。外部部分成功不能用本地回滚冒充撤销；未能确认凭证与 ACL 一致时不发密钥、不声称可用，保留可恢复依据。失败阻断每 10 秒扫描、单轮最多 10 条、租约 120 秒，清退复核最长 8 秒并最多 20 次，最多 3 次 BLOCK、失败退避 10/20 秒；无法排除迟到写或耗尽时转 `MANUAL` + `QUARANTINED` 保留占用并告警，不以本地隔离宣称远端已安全。
- 范围外 协议适配、认证插件、Topic 规则、心跳消费、遥测存储与调度由 F002/F007/F011 等实现；P1 复杂权限与报表不在本规格内。

## 验收

| 编号 | 场景 | 预期 | 验证与结果 |
| --- | --- | --- | --- |
| AC-01 | 逐一调用设备管理接口：无令牌、OPERATOR、VIEWER、ADMIN | 无令牌 401；两种非管理角色可读、写均 403，拒绝无 Broker 调用；ADMIN 可进入业务校验 | 通过。`device_acceptance.py` |
| AC-02 | ADMIN 注册带能力的设备，用响应凭证真实连接 | 档案、能力和首版元数据可查；仅本次返回密钥；TLS 下本机合法上下行通过，错误密码、冒用 clientId、跨设备和通配越权被拒 | 通过。`device_acceptance.py` |
| AC-03 | 编辑档案后按条件分页、查详情；传未知协议、重复能力、越权字段或未知 ID | 合法修改不改身份和凭证；分页总数正确；非法输入 400、资源不存在 404，无部分更新 | 通过。`device_acceptance.py` |
| AC-04 | 已连接设备轮换；新旧密钥分别重连；模拟成功响应丢失 | 新密钥可用，旧密钥失败，版本仅递增一次；清退旧会话；丢失后查询及同请求重试不再返回密钥 | 通过。`device_acceptance.py` |
| AC-05 | 连接中吊销并重复吊销，再尝试发布和重连 | 成功后网关收不到旧会话新发布，重连被拒；重复操作保持已吊销且不增版本，档案仍启用 | 通过。`device_acceptance.py` |
| AC-06 | 连接中停用，尝试轮换，再启用并换发 | 停用成功即阻断现有发布和重连；停用中轮换 409，启用不发密钥，显式换发后仅新密钥可接入 | 通过。`device_acceptance.py` |
| AC-07 | 状态缓存命中、过期回源；插入旧序号、迟到心跳及仅遥测；推进至超时边界 | 返回最新有效状态，旧值不倒灌；30s 前在线、到点离线，遥测不续心跳；不改变任务 | 通过。`heartbeat_acceptance.py` |
| AC-08 | 代理写前明确中断；注册认证写成功但 ACL 失败；轮换远端成功后本地提交失败或进程崩溃 | 均不报成功或交付密钥；明确未写时无新增授权、有效版本不变；部分成功或不确定时重启可查未决操作，核实并阻断残留，不靠还原旧密码恢复 | 通过。`device_acceptance.py` |
| AC-09 | 停用或吊销时管理端超时、踢会话失败；恢复网络再对账 | 不返回成功；标明阻断未确认、告警并保留重试；核实重连和现有会话均被阻断后才收敛，耗尽转人工 | 通过。`device_acceptance.py` |
| AC-10 | 并发轮换与停用、重复注册请求、旧补偿迟到 | 同设备冲突不并行下发；同键注册不重复建档或重发密钥；旧操作不覆盖新版本，停用成功后无旧操作恢复接入 | 通过。`device_acceptance.py` |
| AC-11 | 取注册、编辑、启停、轮换、吊销和补偿轨迹，检查查询、存储、审计及异常日志 | 按操作者、目标、动作、时间、结果、traceId 可追溯；除规定的一次性交付外不出现密钥、令牌、密码或堆栈响应 | 通过。`device_acceptance.py` |

复现入口：`deploy/README.md` G1-06 运行说明；脚本 `deploy/tests/device_acceptance.py`、`deploy/tests/heartbeat_acceptance.py`；
单元测试 `DeviceServiceTest`、`DeviceStatusTest`、`HeartbeatWatermarkTest`。命令、计数与失败记录见
[CHG-F001 归档](../archive/CHG-F001.md)。

## 实现与交接

- 涉及文件 `robot-application/device-application`（DeviceModels、DeviceStore、DeviceService）、`robot-interfaces/rest-api`（DeviceController、DeviceStatusController、UserWebConfiguration）、`robot-common/common-core`（DeviceBroker 端口）、`robot-platform`（DeviceBroker 装配、RedisDeviceStatus）、Flyway `V4__device_access_recovery.sql`、`V5__device_heartbeat.sql`、`V6__uplink_receipts.sql`、`deploy/tests/device_acceptance.py`、`deploy/tests/heartbeat_acceptance.py`。
- 应用层以短事务和 CAS 预占管理操作：先落 `IN_FLIGHT`/`INTENT`，事务外调用 Broker，再以操作键与版本提交终态和 `RESULT`；阻断先提交 `BLOCK_PENDING` 并独立失败审计，补偿状态与 `COMPENSATION` 同事务，崩溃后由扫描恢复。无法排除迟到写或耗尽时保持人工隔离，不宣称远端已安全。
- 状态以 V5 持久水位与绝对截止点计算在线，Redis 仅作可过期缓存；凭证预占提交后失效旧代缓存，Redis 不可用时以数据库凭证状态、代次与修订号兜底。
- 2026-12-24 验收收口：核对 AC-01 至 AC-11 全量证据，补齐 AC-09、AC-10 真实异常与并发验收；全量构建与两组真实依赖验收通过。
- [原始变更及验收记录](../archive/CHG-F001.md)
