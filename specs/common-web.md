# 公共 REST 契约

当前版本 v1。适用范围 平台 HTTP 接口、认证拒绝边界与追踪上下文。优先级 P0。所属变更 CHG-COMMON-WEB。

## 已接受的规则

- R-01 成功响应统一为 `{code, message, data, traceId}`，成功状态和业务码均为 200、`message` 为 `success`。分页请求从 1 起，默认每页 20 条、最大 100 条；页号 0、页长 0 或超过 100 拒绝。分页响应的 `data` 包含 `total` 与不可由源集合篡改的 `records`。
- R-02 服务端为每个请求生成独立 `traceId`，响应头 `X-Trace-Id`、响应 JSON 与日志 MDC 一致。客户端伪造追踪号不生效；正常返回或异常退出后恢复原有 MDC，不得污染后续请求。
- R-03 业务端点不向匿名请求开放。匿名读取或写入返回 HTTP 401 及统一 JSON，不回显请求输入或凭据；健康端点公开。Prometheus 指标及其他受保护端点保持拒绝访问。
- R-04 权限拒绝及内部失败使用统一错误响应：HTTP 状态码与 JSON `code` 一致，`data` 为 `null`，消息不含异常类型、堆栈、请求体或凭据；响应不得设置 Cookie。
- 范围外 具体用户认证、角色权限决策与业务审计由 F012 实现；本规则只约束公共协议对象、追踪上下文和拒绝响应渲染。

## 验收

| 编号 | 场景 | 预期 | 测试或手工验证证据 |
| --- | --- | --- | --- |
| AC-01 | 成功响应及分页 | JSON 结构与契约一致；页号 0、页长 0 或 101 拒绝；返回列表不可由源集合篡改 | 通过。`WebContractTest` 3 项通过，核验统一响应四字段、默认及边界分页、非法页号/页长拒绝和 `records` 不可变。 |
| AC-02 | 同线程串行请求、异常返回、客户端伪造追踪号 | 服务端生成追踪号；响应头 `X-Trace-Id`、JSON 与 MDC 一致；恢复原 MDC | 通过。`WebContractTest` 验证伪造头被忽略、异常返回后恢复原 MDC；两次真实平台启动的匿名请求均获得互不相同且与服务端一致的追踪号。 |
| AC-03 | 无凭证读写业务端点，访问健康检查 | 业务返回 401 及统一 JSON，不回显用户输入；健康端点可访问 | 通过。`PlatformBoundaryTest` 通过；两次独立真实平台启动中 `/actuator/health` 返回 200，匿名 GET/POST `/api/v1/devices` 均返回 401、四字段 JSON、`data=null`，请求头伪造值未回显且 traceId 独立；`/actuator/prometheus` 返回 401。 |
| AC-04 | 权限拒绝及内部失败渲染 | 状态码与 JSON 业务码一致，`data` 为空，不回显异常 | 通过。`WebContractTest` 覆盖 400/401/403/404/409/422/429/500 八类错误响应；真实 MySQL 与 HTTP 下 `auth_acceptance.py` 验证三角色、401/403、审计表故障返回 500、无 Cookie、无异常/凭据回显，并在审计写入失败时回滚登录事务。 |

复现命令或步骤 Java 21 下执行 `mvn -o -B -ntp clean verify`、`python3 -B deploy/tests/test_foundation.py -v`、`python3 -B deploy/tests/auth_acceptance.py -v`，并以隔离 MySQL 启动真实平台两次后执行 `python3 -B deploy/tests/probe_http.py <port>`。

## 实现与交接

- 涉及文件 `robot-common/common-web`、平台安全与启动边界、`deploy/tests/probe_http.py`、`deploy/tests/auth_acceptance.py`。
- 公共模块提供不可变响应、分页值、请求追踪过滤器与统一错误写出；平台只负责装配边界。无存储、重试或业务授权逻辑。
- 2026-12-24 复验：13 个 Maven 模块全量构建通过，公共模块 3 项测试通过；结构检查 3 项通过；真实 HTTP 认证/授权验收 1 组通过；两次真实启动探针通过。
- [原始变更及验收记录](../archive/CHG-COMMON-WEB.md)
