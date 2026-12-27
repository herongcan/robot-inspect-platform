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
