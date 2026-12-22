# CHG-COMMON-WEB 公共 REST 契约

主规格 specs/common-web.md。基线 新建。当前阶段 待验收。优先级 P0。负责 Agent 主。

## 变更范围

- 执行 docs/api-contract.md §1–2 和宪法第六至八条。R-01 统一响应 code、message、data、traceId，成功为 200 / success。R-02 请求分页从 1 起，每页默认 20、最大 100，响应 total 与 records。R-03 服务端生成独立 traceId，响应与日志上下文关联，结束后不得污染后续请求。R-04 认证失败统一 401、无权限 403，响应不包含异常文字、请求体或凭据。
- 保留原有路由、Actuator 健康检查和访问控制。F012 负责凭据验证、授权和审计；此变更只提供共用协议对象、请求上下文和拒绝响应，不授予业务访问权。

## 验收与交接

| 编号 | 场景 | 预期 | 实际结果 |
|---|---|---|---|
| AC-01 | 成功响应及分页 | JSON 结构与契约一致；页号 0、页长 0 或 101 拒绝；返回列表不可由源集合篡改 | WebContractTest 通过 |
| AC-02 | 同线程串行请求、异常返回、客户端伪造追踪号 | 服务端生成追踪号；响应头 X-Trace-Id、JSON 与 MDC 一致；恢复原 MDC | 正常及异常 MDC 恢复与独立 ID 通过 |
| AC-03 | 无凭证读写业务端点，访问健康检查 | 业务返回 401 及统一 JSON，不回显用户输入；健康端点可访问 | MockMvc 与两次真实启动的匿名 GET/POST 均通过 |
| AC-04 | 权限拒绝及内部失败渲染 | 状态码与 JSON 业务码一致，data 为空，不回显异常 | 8 类拒绝响应对象单测通过，授权链路另验 |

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

Java 21 执行 mvn clean verify 及 bash deploy/tests/smoke.sh，探针 deploy/tests/probe_http.py 验证匿名 GET、POST 的状态、JSON、响应头和追踪号。实际 F012 授权、接口级审计待联调，主规格未更新。
