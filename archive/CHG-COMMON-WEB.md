# CHG-COMMON-WEB 公共 REST 契约

主规格 specs/common-web.md。基线 新建。当前阶段 验收通过。优先级 P0。负责 Agent 主。

## 变更范围

- 执行 docs/api-contract.md §1–2 和宪法第六至八条。R-01 统一响应 code、message、data、traceId，成功为 200 / success。R-02 请求分页从 1 起，每页默认 20、最大 100，响应 total 与 records。R-03 服务端生成独立 traceId，响应与日志上下文关联，结束后不得污染后续请求。R-04 认证失败统一 401、无权限 403，响应不包含异常文字、请求体或凭据。
- 保留原有路由、Actuator 健康检查和访问控制。F012 负责凭据验证、授权和审计；此变更只提供共用协议对象、请求上下文和拒绝响应，不授予业务访问权。

## 验收与交接

| 编号 | 场景 | 预期 | 实际结果 |
|---|---|---|---|
| AC-01 | 成功响应及分页 | JSON 结构与契约一致；页号 0、页长 0 或 101 拒绝；返回列表不可由源集合篡改 | 通过。`WebContractTest` 3 项通过，核验统一响应、默认及边界分页、非法分页拒绝和不可变 `records`。 |
| AC-02 | 同线程串行请求、异常返回、客户端伪造追踪号 | 服务端生成追踪号；响应头 X-Trace-Id、JSON 与 MDC 一致；恢复原 MDC | 通过。正常及异常路径均恢复原 MDC；两次真实启动中匿名 GET/POST 的 traceId 互异、与服务端上下文一致且忽略伪造头。 |
| AC-03 | 无凭证读写业务端点，访问健康检查 | 业务返回 401 及统一 JSON，不回显用户输入；健康端点可访问 | 通过。`PlatformBoundaryTest` 通过；两次真实平台启动中健康端点 200、Prometheus 401、匿名 GET/POST 均为 401 统一 JSON 且无输入回显。 |
| AC-04 | 权限拒绝及内部失败渲染 | 状态码与 JSON 业务码一致，data 为空，不回显异常 | 通过。8 类拒绝响应单测通过；`auth_acceptance.py` 在真实 MySQL/HTTP 下验证三角色 401/403、审计故障 500、无 Cookie/异常/凭据回显与事务回滚。 |

## 设计

- common-web 中定义不可变响应、分页值及请求过滤器，平台启动配置只装配公共边界。按请求创建 traceId，不在单例保存请求状态。无存储与重试。
- 设计模式选型：无，复用 Spring Servlet 过滤器和 Jackson。已读取 java-spring-patterns、distributed-microservice-architect。单元测试与平台 MockMvc 测试后独立进程复测。
- 不改变认证契约。业务处理器应复用响应对象，不以状态码推断审计事实。

## 实现计划

- [x] T01 公共响应与分页 → robot-common/common-web/src ｜ 依赖 无 ｜ AC-01 ｜ 先写 pageAndEnvelope
- [x] T02 追踪上下文与拒绝响应 → 同模块 ｜ 依赖 T01 ｜ AC-02、AC-04 ｜ 先写 traceIsScopedEvenOnFailure
- [x] T03 平台装配与拒绝检查 → robot-platform 启动边界 ｜ 依赖 T02 ｜ AC-03 ｜ 先写 anonymousRequestsUseApiEnvelope

## 交接

首次平台用例发现 Content type not set。补齐 common-web 及平台装配后，3 项公共模块和 2 项平台测试通过。应用入口只对无状态 API 的 Bearer 请求域排除基于会话的 CSRF 检查，不启用 Cookie 认证。当前访问策略仍默认拒绝业务请求。若引入 Cookie 身份，须先恢复相应 CSRF 检查。

2026-12-24 独立收口：Java 21 下 13 个 Maven 模块执行 `mvn -o -B -ntp clean verify` 通过，无失败、错误或跳过；`test_foundation.py -v` 3 项通过；`auth_acceptance.py -v` 1 组通过，真实 HTTP 覆盖三角色、401/403、过期/撤销、审计失败 500、脱敏与事务回滚；一次性 MySQL 上两次独立启动真实平台，`probe_http.py` 均验证匿名 GET/POST、统一 401 JSON、独立追踪号，且健康端点 200、Prometheus 401。全部 AC 通过，已生成 v1 主规格并归档。
