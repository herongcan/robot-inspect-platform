# 本地集成环境

在项目根目录执行。需要 JDK 21、Maven 3.9、Docker Compose、OpenSSL、Python 3、curl 和 Bash。仅使用本机隔离的开发数据。验证脚本会执行迁移。

```sh
# 仅首次生成。保留 runtime，与本地数据卷配套。
sh deploy/init-local.sh
docker compose --env-file deploy/runtime/local.env -f deploy/compose.yaml up -d --wait
bash deploy/tests/smoke.sh
```

若 Docker Hub 无法访问，可在启动前指定已核对的镜像仓库，例如
`export EMQX_REPOSITORY=docker.m.daocloud.io/emqx/emqx`。版本保持 5.8.8。
自定义端口时，使用 compose.yaml 中的端口变量。冒烟测试另占用本机 19080、19081。
执行 `docker compose --env-file deploy/runtime/local.env -f deploy/compose.yaml stop` 可停止服务并保留数据。

- `deploy/runtime/` 是仅限本机用户访问的目录。不要上传目录、展开的 Compose 配置、容器环境变量或完整运行日志。仅将 tls/ca.pem 分发给本机测试客户端，CA 私钥留在宿主机。服务端测试证书有效期 90 天。
- 连接地址均为 127.0.0.1。MySQL 13306，Redis 16379，RabbitMQ 15672（AMQP），TDengine 16041，EMQX TLS 18883，管理面 18083。仅供本机开发，不能直接用于生产。
- EMQX 使用内置认证库，内置逐用户规则未命中时文件 ACL 拒绝所有主题。匿名拒绝测试不覆盖 F002 正向接入和逐设备授权。平台与网关只公开健康端点，F012 接入前其他端点默认拒绝。平台启动时执行打包的 Flyway 脚本，不创建默认管理员。
- 迁移失败时检查本地日志与 Flyway 历史，保留数据，使用新增迁移修正。不要靠清库重置既有环境。

## M1 · 专用本机 Broker 验收

先按上文生成本机材料并启动 EMQX。使用全新、与生产隔离的实例，执行
`python3 -B deploy/tests/broker_acceptance.py -v`。测试只访问本机，读取 runtime/local.env 的管理口令，注册随机测试身份与临时授权，结束时清除测试账户和规则。不要把管理口令交给设备或模拟器。若更改了管理或 TLS 映射端口，运行测试时一并导出 EMQX_API_PORT、MQTTS_PORT。

- MQTT 3.1.1 连接仍提交用户名、设备 ID 和独立密钥。在 5.8.8 内置密码库中按 clientid 查找用户。相同的 username 和 clientid 保留原值；两者不同则在认证前映射至保留名 `__rejected_identity__`，没有对应用户，认证失败。任何注册和导入流程都不得创建该保留名，测试会检查此条件。不要把此配置直接套用到已有其他认证源的集群。
- 授权先查内置 ACL，未命中由文件规则统一拒绝。设备按 username 获得其六条上行发布权限及一条指令订阅权限；平台使用独立账号和反向权限。规则未配置时禁止收发。禁用 ACL 缓存，轮换和吊销必须显式清退已有连接。
- 该检查直接调用专用代理，不覆盖设备管理 REST、数据库操作、网关解析与补偿。固定版镜像在本机以此配置验证。使用新镜像、已有数据卷或其他配置时必须重跑。

## 多机器人心跳

完成本机环境初始化并启动 EMQX 后，在项目根目录执行以下命令。使用 Java 21、Python 3 与已配置的 JAVA_HOME。

```sh
python3 -B deploy/tests/broker_acceptance.py -v
python3 -B deploy/tests/simulator_acceptance.py
```

第二条命令创建两个独立临时身份和一个只用于测试的观察者，测试 TLS、单台停启及失败释放，再用真实 JAR 跨进程核对两台设备的序号。不要在生产环境运行。临时凭据和授权由脚本清理。

手动运行时先执行 `mvn -pl robot-simulator package`。将下列 JSON 按本机路径调整并保存为 runtime 内的配置文件。每个 secretFile 是当前用户独占的普通文件，权限 0600 或 0400，单行保存已注册设备的密钥，不得用链接或共享文件。保留 stateDirectory 供同设备重启恢复序号。

```json
{
  "brokerUri": "ssl://localhost:18883",
  "caFile": "deploy/runtime/tls/ca.pem",
  "stateDirectory": "deploy/runtime/simulator-state",
  "heartbeatSeconds": 10,
  "devices": [
    {"deviceId":"example-a","protocolType":"MQTT_VENDOR_A","secretFile":"deploy/runtime/device-a.key"},
    {"deviceId":"example-b","protocolType":"MQTT_VENDOR_B","secretFile":"deploy/runtime/device-b.key"}
  ]
}
```

```sh
java -jar robot-simulator/target/robot-simulator-0.1.0-SNAPSHOT.jar deploy/runtime/simulator.json
```

当前阶段只发布 QoS 1 心跳。指令、导航、遥测和场景注入仍在开发。

## G1-04 · 登录与初始化

平台从环境变量 ROBOT_JWT_SECRET 读取独立的 32 字节随机签名密钥（64 位十六进制），未配置或格式错误时拒绝启动。新环境的 init-local.sh 已生成该值。对已有环境，在项目根目录只补缺失的变量，不重建凭据或卷。

```sh
test -f deploy/runtime/local.env && (
  umask 077
  grep -q '^ROBOT_JWT_SECRET=' deploy/runtime/local.env ||
    printf 'ROBOT_JWT_SECRET=%s\n' "$(openssl rand -hex 32)" >> deploy/runtime/local.env
)
```

用本地受限的环境文件加载数据库参数及签名密钥。首次需要管理员时，通过进程环境同时提供 ROBOT_ADMIN_USERNAME 和 ROBOT_ADMIN_PASSWORD，不将口令写入启动参数、仓库或日志。初始化后移除这两个变量。两项都缺省时不会创建账号。已有管理员或同名用户时不重设密码、不提升权限。密码不得全空白，最少 8 个 Unicode 码点，最多 72 个 UTF-8 字节。测试账号不用于正式部署。

在项目根目录设置 JAVA_HOME 为 JDK 21，保证 Docker 可用并已在本机缓存 mysql:8.0。以下命令使用独立的临时容器与本地随机端口，不需要运行完整 Compose 服务。

```sh
mvn -pl robot-platform -am clean verify
python3 -B deploy/tests/auth_acceptance.py -v
```

测试在临时库内建角色样本、注入审计写入失败并查验回滚，结束后释放容器。ExpiredToken.java 使用已打包的项目令牌类和偏移时钟生成过期测试样本，不改变生产时钟。V3 在 V1/V2 基础上增加安全版本与审计表，不修改既有迁移。数据库回退应保留审计记录，停写后以前滚迁移修正。

## G1-05 · 设备与凭证验收

平台在配置 EMQX_DASHBOARD_PASSWORD 时装配设备模块。默认管理地址为 http://127.0.0.1:18083，支持 EMQX_API_PORT 或显式 ROBOT_EMQX_URL 和 ROBOT_EMQX_USER（默认 admin）。仅限本机回环地址，设备登录仍经 MQTT 3.1.1 + TLS。管理口令不得分发到模拟器。未配置时保留 G1-04 的独立认证环境，无法操作设备。

在项目根目录使用 JDK 21、Maven、本机 Docker 和 Python 3。使用新的隔离工作副本，按开头步骤生成本地凭据，仅启动下列专用栈。测试会对局部 HTTP 管理链路注入失败，并在一次性 MySQL 中制造提交失败。不要指向共享代理或生产实例。

```sh
export MQTTS_PORT=38883 EMQX_API_PORT=38083
docker compose -p robot-g105 --env-file deploy/runtime/local.env -f deploy/compose.yaml up -d --wait emqx
mvn -pl robot-platform -am clean verify
python3 -B deploy/tests/device_acceptance.py -v
docker compose -p robot-g105 --env-file deploy/runtime/local.env -f deploy/compose.yaml stop emqx
```

凭证只在注册或轮换成功响应中出现一次，调用方须安全接收，禁止在日志中打印。请求或响应丢失时先核查元数据和审计，不要盲目重复签发。启用设备不会恢复已吊销的凭证。管理操作无法核实时，先确认未决记录和代理状态；有迟到写风险时保留隔离，不直接清空操作表或改版本。V4 不保存设备密钥，迁移异常只允许保留恢复记录并前滚修正。

## G1-06 · 正式注册、心跳与状态恢复

使用 Java 21、已设置的 JAVA_HOME 和本机缓存镜像。按上文首次生成本地材料；如已存在，不覆盖。以下仅适用于新建的专用 Compose 项目，确认项目名、卷和映射端口未被使用。测试用 `docker run --rm` 分别启动全新 MySQL 8，另外三项由 Compose 提供。测试会重启该项目的 EMQX 并暂停、恢复其 RabbitMQ 应用，不能对共享环境执行。

```sh
export G106_PROJECT=robot-g106check
dc() { docker compose -p "$G106_PROJECT" --env-file deploy/runtime/local.env -f deploy/compose.yaml "$@"; }
dc up -d --pull never --wait emqx redis rabbitmq
mvn -B -ntp clean verify
python3 -B deploy/tests/device_acceptance.py -v
python3 -B deploy/tests/heartbeat_acceptance.py -v
dc down -v
```

最后一条仅回收上述新建项目及其测试卷。若镜像不在本机，先按环境说明获取固定版本。认证与设备测试共享基础夹具，不需要重跑前序 Goal。设备脚本验证 M1-01/04/05；心跳脚本验证 M1-02/03、轮换时的状态隔离和故障恢复。默认 10 秒心跳、30 秒离线；联验使用 1 秒和 5 秒，额外中断 RabbitMQ 超过 5 秒。不要把日志、运行目录或临时密钥加入版本库。

接入默认关闭。正式装配时，平台和网关均配置 `ROBOT_INGRESS_ENABLED=true`、`SPRING_RABBITMQ_HOST/PORT/USERNAME/PASSWORD`（各自完整变量名前缀为 `SPRING_RABBITMQ_`），使用隔离、受信的虚拟主机和最小队列权限。先启动平台，沿用设备管理的 MySQL、JWT、EMQX 管理配置，另设 `SPRING_DATA_REDIS_HOST`、`SPRING_DATA_REDIS_PORT`、`SPRING_DATA_REDIS_PASSWORD`、`ROBOT_HEARTBEAT_TIMEOUT_SECONDS`。平台声明档案查询、状态消费和死信队列。死信队列 `robot.ingress.status.dead` 需监控和人工核实，故障消除前不盲目回投。

网关另设 `ROBOT_MQTT_HOST`、`MQTTS_PORT`、`ROBOT_MQTT_CA`（可信 CA 文件）、`ROBOT_MQTT_USER`、`ROBOT_MQTT_PASSWORD` 和 `ROBOT_MQTT_STATE`（该网关身份独占、可写、跨重启保留的私有目录）。网关使用独立固定身份，不使用管理员或设备密钥；本阶段只授予 `robot/+/heartbeat`、`robot/+/telemetry` 订阅。QoS1 配合持久会话、发布确认与路由检查；QoS0 无重投保证。两端和 Redis 均须校时。接入只覆盖两种格式的心跳和电量，不替代完整遥测链路。

## G3-02 至 G3-04 · 指令与调度联验

平台及网关都设置 `ROBOT_COMMAND_ENABLED=true`，并启用既有接入配置。网关 MQTT ACL 另允许发布 `robot/+/command`，订阅 `robot/+/command/ack` 和 `robot/+/command/result`。自动分配还需在平台设置 `ROBOT_DISPATCH_ENABLED=true`。测试脚本自动建立临时身份并配置权限。

使用已初始化的本地材料，在本阶段独占的 Compose 项目启动 EMQX、RabbitMQ 和 Redis。测试脚本另创建一次性 MySQL 8，使用打包的三套应用和 Java 21。

```sh
mvn -o -B -ntp clean verify
python3 -B deploy/tests/command_acceptance.py -v
python3 -B deploy/tests/dispatch_acceptance.py -v
```

设备 ACK 默认等待 15 秒，最多重试 3 次，退避从 1 秒开始翻倍；配置为 `ROBOT_COMMAND_ACK_SECONDS`、`ROBOT_COMMAND_MAX_RETRIES`。初始发送租约由 `ROBOT_COMMAND_LEASE_SECONDS` 配置。已确认接收但执行结果未知的设备占用仍保留，避免二次分配。首次设备位置未知时距离项计零。评分使用最近一次成功巡检的终点、当前电量、所需能力覆盖率及最近一小时任务量。测试故障超时采用缩短的 ACK 等待时间。

## G4-01 · 六类上行

平台、网关和模拟器设置 `ROBOT_UPLINK_FULL=true`。网关身份额外订阅 `robot/+/status`、`robot/+/event` 以及两条指令反馈 Topic。若要启用指令反馈业务处理，同时沿用 Phase 3 的指令配置。两种协议沿用九字段键名，状态 payload 用 `runningStatus`，事件用 `eventType`，指令反馈用 `commandId`，结果另带布尔型 `success`。旧短格式反馈继续支持。

使用全新的隔离 Compose 项目并将同一个项目名传给 `G401_PROJECT`，例如 `robot-g401check`。启动 EMQX、RabbitMQ、Redis 后运行 `python3 -B deploy/tests/uplink_acceptance.py -v`。脚本自建独立 MySQL 8。消费收据和死信分别位于 `normalized_uplink_receipt`、`robot.ingress.normalized.dead`。测试验证两个持久失败样本进入死信，后续收据和既有心跳仍成功。

## G4-02 · 遥测存储

平台和网关设置 `ROBOT_TELEMETRY_ENABLED=true`，沿用设备接入配置。平台配置 `ROBOT_TELEMETRY_URL`（默认本机 16041 的 `/rest/sql`）、`ROBOT_TELEMETRY_USER` 和 `ROBOT_TELEMETRY_PASSWORD`。可选配置为 `ROBOT_TELEMETRY_DATABASE`、`ROBOT_TELEMETRY_KEEP_DAYS` 和 `ROBOT_TELEMETRY_TTL_SECONDS`，默认值分别为 `robot_telemetry`、30 和 60。启动时幂等创建数据库与超级表。凭证只经环境注入。

在独立 Compose 项目启动 Redis、RabbitMQ 和 TDengine 后，使用 Java 21 完成 Maven 构建，再运行 `python3 -B deploy/tests/telemetry_acceptance.py -v`。验收脚本另启动一次性 MySQL，覆盖批写、重投、查询及权限。关闭存储开关回到原接入路径，现有历史数据与队列保留。

## G4-04 · 告警人工处理与温度故障验收

沿用 G4-01 的完整上行配置，平台和网关同时启用 `ROBOT_ALARM_ENABLED=true`。用独立 Compose 项目启动 EMQX、RabbitMQ 和 Redis，Java 21 打包后执行 `python3 -B deploy/tests/alarm_handling_acceptance.py -v`。脚本建立两台独立模拟器身份和一次性 MySQL 8。故障操作只向目标设备发送温度样本（异常 75 C，恢复 20 C），使用正常 MQTT 遥测路径。未使用故障操作时，模拟器的既有遥测行为保持不变。

## G5-02 · 实时 WebSocket

平台和网关设置 `ROBOT_WEBSOCKET_ENABLED=true`。状态与遥测由独立 RabbitMQ 队列推送，告警在平台事务提交后推送。平台默认最多 128 个会话，每会话缓冲 32 条消息，可用 `ROBOT_WEBSOCKET_MAX_SESSIONS` 和 `ROBOT_WEBSOCKET_BUFFER` 配置。单帧最多 64 KiB，满缓冲关闭该连接。连接者需以 Authorization Bearer 握手，可加 `deviceId` 精确筛选。重连重新认证，在线流不回放。公网部署使用 TLS 和信任的同源反代。

在独立 Compose 项目启动 RabbitMQ，打包后执行 `python3 -B deploy/tests/websocket_acceptance.py -v`。夹具自建 MySQL 8，调用真实 WebSocket 客户端验证会话与推送路径。

## G6-01 · 端到端验收

用独占 Compose 项目启动 EMQX、RabbitMQ、Redis、TDengine。若本机已有实例，设置独立的 `MQTTS_PORT`、`EMQX_API_PORT`、`AMQP_PORT`、`RABBITMQ_MANAGEMENT_PORT`、`REDIS_PORT`、`TD_PORT`，启动和脚本使用同组端口。传入测试 TDengine 的 `ROBOT_TELEMETRY_USER`、`ROBOT_TELEMETRY_PASSWORD`；脚本自建一次性 MySQL 8。

- Java 21 `mvn -o -B -ntp clean verify`：184 项通过，零失败、错误、跳过。
- `python3 -B deploy/tests/end_to_end_acceptance.py -v`：1/1 通过，基线 `4b4ffbe` 加端到端夹具。真实登录、双协议注册、计划触发、分配、双 ACK、两条巡检记录样本对账、TDengine 历史、Redis 最新值、告警触发恢复、四步人工处理及 WebSocket 推送在同一环境实测。脚本输出计划、任务、设备、点位、指令、记录、规则和告警标识。
- 同一执行者独立复验，使用新环境和新应用进程；G6-02 的故障矩阵、资源释放与指标未纳入本次正向验收。

## G6-02 · 故障恢复

仅此隔离故障验收叠加 `deploy/compose.acceptance.yaml`，把 Broker 重投周期设为 3 秒以缩短故障探测等待。基础部署不加载该覆盖层。使用独占 Compose 项目启动 EMQX、RabbitMQ、Redis、TDengine，并显式使用与开发实例不同的端口。`fault_recovery_acceptance.py` 只接受 `robot-g602*` 项目名，脚本自建一次性 MySQL 8；不要指向共享实例或已有开发卷。若本机没有 `jdk-21`，可用已安装的 JDK 21 设置 `JAVA_HOME`（例如 IntelliJ IDEA 自带 JBR 21）。

```sh
export G602_PROJECT="robot-g602$(date +%s)"
export MYSQL_PORT=23306 REDIS_PORT=26379 AMQP_PORT=25673 RABBITMQ_MANAGEMENT_PORT=35673 TD_PORT=26041 MQTTS_PORT=28883 EMQX_API_PORT=28083
export ROBOT_TELEMETRY_USER=root ROBOT_TELEMETRY_PASSWORD=taosdata
export JAVA_HOME='/Applications/IntelliJ IDEA.app/Contents/jbr/Contents/Home'
export EMQX_REPOSITORY=docker.m.daocloud.io/emqx/emqx
docker compose -p "$G602_PROJECT" --env-file deploy/runtime/local.env -f deploy/compose.yaml -f deploy/compose.acceptance.yaml up -d --pull never --wait
mvn -o -B -ntp clean verify
python3 -B deploy/tests/fault_recovery_acceptance.py -v
mvn -o -B -ntp clean verify
docker compose -p "$G602_PROJECT" --env-file deploy/runtime/local.env -f deploy/compose.yaml -f deploy/compose.acceptance.yaml down -v
```

G6-01 的双协议端到端正向链路沿用前序证据。G6-02 复用接管时的故障矩阵，由同一执行者在新隔离栈、全新 MySQL 8 数据和新应用进程中独立复跑，补齐当前源码基线的故障与资源证据。构建在源码副本中执行，以保留工作区已有的 Maven 产物。

| 类别 | 注入与场景 | 恢复判据与实测结果 |
| --- | --- | --- |
| 重复 | 重放相同 `messageId` 心跳；同计划同毫秒并发触发；同 `Idempotency-Key` 并发创建指令；重复终态反馈 | 重复心跳收据仅 1 条、水位不回退；同毫秒触发仅 1 个任务；同键仅 1 个 `commandId`；重复 RESULT/ACK 不覆盖终态 |
| 乱序 | 旧序号/旧事件心跳与遥测；旧序号恢复样本；先 RESULT 后 ACK 的指令反馈 | 旧包被忽略；遥测最新值保持 77；告警旧恢复样本被忽略、新恢复样本生效；早到 RESULT 在 PUBACK/ACK 后收敛为 `SUCCESS` |
| 超时 | 设备不回应答（PUBACK 已确认）；EMQX 停止时下发指令（无 PUBACK） | 设备 ACK 超时：原 `commandId` 送达 4 次、`retry_count=3`、`device_ack_at IS NULL`、`TIMEOUT`；PUBACK 超时：`broker_ack_at IS NULL`、`TIMEOUT`；两类指标分别递增 |
| 断网 | 设备断开重连；Redis 重启；RabbitMQ `stop_app/start_app`；EMQX 停止/启动；网关重启 | 设备离线后重连恢复 `ONLINE`；Redis 重启后状态回源不误报；网关记录 RabbitMQ 交付失败，故障期间水位保持 220，恢复后 QoS1 重投推进至 221 并排空队列；EMQX 恢复后网关重新订阅、设备重连 |
| 服务重启 | 设备 A 离线时创建待调度任务，重启平台；随后重启网关与 EMQX | 平台重启后任务仍 `PENDING`，设备恢复后自动分配并完成，`broker_ack_at`/`device_ack_at` 均存在、记录 1 条、占用释放；网关重启期间序号持续增长并追平 |
| 队列积压 | 持有设备行锁阻塞状态消费者，经真实 MQTT 发送 25 帧心跳 | `robot.ingress.status` 观察到 29 条，解锁后排空为 0，收据 25 条、水位推进到 124；积压指标先 >0 后回到 0 |
| 并发调度 | 两个未来调度时刻任务同时 HTTP `dispatch` 争抢同一设备 | 仅一个 200、另一个 409；胜者完成、败者取消；占用为 0，Redis `robot:dispatch:*` 锁为空 |
| 越权 | 匿名/伪造令牌、VIEWER 写设备/任务/指令、OPERATOR 写告警规则、VIEWER/OPERATOR 读指标、无令牌/非法令牌 WS 握手、设备跨设备发布与通配订阅 | HTTP 401/403、WS 401 且合法握手 101 后连接指标 1→0；设备越权被 EMQX 拒绝且对照设备在线；业务表行数前后一致 |
| 资源与指标 | 全部故障恢复后核对线程、文件句柄、连接、事务、锁与队列；核对关键 Prometheus 指标 | 线程 56→56、打开文件 67→67、Rabbit 通道 9→10（有界）、Hikari/JDBC 活动连接 0、`innodb_trx=0`、队列 0、调度锁 0；`robot_devices_online=2`、`robot_status_accepted_total=80`、`robot_status_ignored_total` 与 `robot_commands_timeout_total{stage=device_ack}` 在重启前阶段验证递增、`robot_commands_timeout_total{stage=puback}=1`、`robot_tasks_terminal_total{status=COMPLETED}=4`、`robot_alarms_active=0`、`robot_websocket_connections=0` |

### 验收证据

- 基线为 Git `4b4ffbe8148c27008c17883a2d108efc05ceedd6` 加接管时的工作区差异。证据范围为 Maven 项目及部署源码，包含两份未跟踪的验收脚本。按路径排序汇总各文件的 SHA-256 与路径，排除构建产物、Markdown 和本地运行配置，汇总 SHA-256 为 `1de43ca75b36fe641f6f9c8b6e5243eed57e7a34d515799ace8991860d0576f4`。
- `python3 -B deploy/tests/fault_recovery_acceptance.py -v` 实测 1 组通过，0 失败、错误和跳过。网关重启后对照设备 B 的序号由 236 推进到 254。EMQX 恢复后两设备重新在线，随后巡检完成且仅有一条关联巡检记录。表中结果为本次复跑的证据摘要。
- Java 21.0.9 `mvn -o -B -ntp clean verify` 在故障矩阵结束后完成，187 项通过，0 失败、错误和跳过。架构门禁与字节码、Maven 依赖 Ratchet 均已执行。
- 复验未发现矩阵内未决故障。接管工作区已有网关重订阅修复，本次通过停止并启动 EMQX，核对健康恢复、设备重新在线及巡检完成。网关连接数、接入 TPS、失败计数的直接采集、离线设备指标数值及生产容量未单独验证。网关恢复观察使用健康端点和脱敏日志，平台资源检查使用 Prometheus、数据库、Redis 和 RabbitMQ。

## G6-03 · 网关指标和模拟器故障

网关使用 `ROBOT_GATEWAY_METRICS_ENABLED=true` 启用独立采集监听，只绑定 `127.0.0.1`，端口由 `ROBOT_GATEWAY_METRICS_PORT` 设置，默认 9082。为同一网络命名空间的采集器注入独立的 `ROBOT_GATEWAY_METRICS_USERNAME` 和 `ROBOT_GATEWAY_METRICS_PASSWORD`，用 HTTP Basic 读取 `/actuator/prometheus`。业务监听继续提供原健康检查。接入 TPS 从 `robot_ingress_published_total` 的采样速率计算，交付失败用 `robot_ingress_failures_total` 计数；`robot_ingress_received_total` 与 `robot_ingress_live_published_total` 分别记录入站回调与实时推送投递，另有 `robot_ingress_delivery`、`robot_ingress_receipt`、`robot_ingress_profile`、`robot_ingress_confirm`、`robot_ingress_ack_latency` 阶段计时以及 `robot_ingress_active` 和 `robot_ingress_queue_depth` 饱和指标。

容量参数均为有界可配置：网关 `robot.ingress.shards` 默认 24、`robot.ingress.queue.capacity` 默认 256、`robot.ingress.batch.size` 默认 24；Paho 启用手动 ACK，仅在 RabbitMQ 发布确认后显式发送 QoS 1 PUBACK，失败不确认以保留 MQTT 重投。平台 `ROBOT_DB_POOL_SIZE` 默认 64，与 `robot.uplink.status.concurrency`（16）、`robot.uplink.normalized.concurrency`（16）、`robot.uplink.alarm.concurrency`（4）、`robot.uplink.profile.concurrency`（4）配套，避免连接池排队拖慢入站档案查询；同设备顺序仍由 MySQL 行锁、水位条件与 Redis 单调写入保证。

模拟器的 `devices` 项可选 `failPointId`、`suppressFirstAck` 或 `firstAckDelayMillis`。点位故障只影响包含该点位的指令。ACK 抑制与延迟互斥，仅影响该设备启动后的首条新指令，延迟上限 10000 毫秒。用正常配置重新启动可复位故障。若存在执行标记而缺少已存结果，重启及原指令重投保留未决状态，按日志中的设备和指令标识人工核实。
