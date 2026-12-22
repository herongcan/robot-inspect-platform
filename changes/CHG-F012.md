# CHG-F012 基础认证、三角色授权、用户管理与审计

主规格 `specs/F012-auth-rbac.md`。基线 新建。当前阶段 开发中。优先级 P0。负责 Agent F。

## 变更范围

- 原因与目标：Phase 0/1 交付供 F001 等复用的认证、拒绝响应和审计契约，Phase 5 完成全接口越权验收。首次核对时无本功能主规格或已有安全实现。变更不自动生效。
- 新增、修改或删除：以下为新增规则，无修改或删除；建议项及其 AC 须经主 Agent 确认，不能据此修改共享契约。
- R-01 账号初始化：仅 `ADMIN`、`OPERATOR`、`VIEWER` 三个固定角色。管理员通过环境变量或初始化脚本创建，禁止内置默认密码。用户密码仅存 BCrypt 哈希；设备凭证、平台 MQTT 凭证与用户认证完全分离，不因同名自动映射身份。
- R-02 登录与本人：`POST /api/v1/auth/login` 匿名提交用户名和密码，启用用户校验通过后签发 JWT 访问令牌，更新最后登录时间；建议不存在、密码错误、已停用统一 401，不透露账号是否存在。`GET /api/v1/auth/me` 仅返回当前用户和有效角色，不接受指定他人身份。
- R-03 鉴权：除登录与 Actuator 健康检查，接口默认要求 `Authorization: Bearer <JWT>`。Spring Security 验证签名、有效期与主体，缺失、无效或过期返回 401；身份有效但无对应权限返回 403。不得信任请求自报角色，不因方法换为 GET 或路径相似绕过校验。拒绝先于业务调用，不产生业务副作用。
- R-04 权限按 `docs/api-contract.md` §3–4 的方法和资源判定，多角色取并集。ADMIN 可执行全部已定义管理和业务操作；OPERATOR 可查询业务数据、创建任务、手动触发计划、调度/暂停/恢复/取消任务、下发手动指令及执行四种告警处理；VIEWER 仅可读业务数据。三个角色均可查本人。角色通过不替代归属、状态机或参数校验。
- R-05 仅 ADMIN 可分页查用户、创建并分配角色、编辑、启停、分配角色；设备注册、编辑、启停、凭证轮换/吊销，地图/点位/路线/计划配置和告警规则写也仅 ADMIN。`POST /devices/{deviceId}/commands` 不属于设备管理写。账号与角色关联原子更新，未知角色显式拒绝，不返回密码或哈希。
- R-06 权限变化（U1 本批确认）：每次鉴权复核用户状态、当前角色与签发时的安全版本。停用、改密或角色集合变化提交后，旧令牌在下一请求失效（401），重新启用不恢复旧令牌；重新登录后按新权限判定（越权 403）。查询失败不得退回旧授权。已建立 WS 的处理由 F009 联审。
- R-07 审计（建议 U2）：记录登录成败、401/403、用户管理变更和设备管理敏感写的尝试与结果，覆盖注册、编辑、启停、轮换、吊销、部分失败和补偿。拒绝由安全层记录，业务结果由所属应用提交，不能由 HTTP 状态推断 Broker 成功。日志及审计均不记录口令、哈希、令牌、设备密钥、原始请求响应或隐私数据；禁止错误响应暴露堆栈。
- 保留项：宪法第六至十条及全局 API 路径、三角色并集不变。F012 不签发设备凭证、不管理 EMQX、不实现各域状态机；不新增动态权限、菜单、字段、数据范围、多租户、审计查询或刷新接口。P1 报表权限沿用全角色读，不阻塞 P0。
- R-08 密码与令牌（Q7 本批确认）：密码至少 8 个 Unicode 码点、最多 72 个 UTF-8 字节，不截断；访问令牌默认 2h，当前时间达到或超过过期时间即拒绝，不发刷新令牌。
- R-09 管理权保护（U3 本批确认）：不得停用或移除最后一名启用 ADMIN 的管理权。角色集合不变且无启停、改密时不增加安全版本。数据库并发保护后置。
- 未决问题：长连接撤权留 F009；审计保留期限、跨域补偿与设备结果留对应 CHG。用户编辑、角色替换和最后管理员并发控制留 G5-01。

## 验收与交接

| 编号 | 场景 | 预期 | 实际结果 |
| --- | --- | --- | --- |
| AC-01 | 空库执行角色迁移与管理员初始化，分别不供口令、提供外部口令、再次初始化 | 三角色唯一；无默认账号口令可用；成功后仅 BCrypt 哈希，重跑不重复建号、绑角或覆盖口令 | 真实 MySQL 8 通过。V1–V3 空库三角色、无默认用户；环境初始化只创建一个管理员、绑定及成功审计，重启不覆盖哈希。 |
| AC-02 | 已启用用户正确登录并带令牌查本人；另试未知账号、错密、停用账号和设备密钥 | 成功仅签发用户访问令牌，最后登录时间更新，本人身份和角色正确；失败统一拒绝、不发令牌、不改成功时间（R-02 建议） | HTTP 登录与本人查询通过。三角色登录、最后登录时间、未知账号、错密及停用登录均实测；F001 实际设备凭证联验未执行。 |
| AC-03 | 匿名访问登录、健康检查及受保护接口；传缺失、损坏、签名无效或到期令牌 | 仅两个豁免入口无需 JWT；受保护请求 401，统一错误体含 traceId，不返回堆栈，不执行目标业务 | HTTP 健康检查、登录及受保护端点实测；缺失、畸形、签名不符及有效签发但已过期令牌均返回 401，拒绝响应含 traceId。 |
| AC-04 | ADMIN 创建多角色用户、分页、编辑、启停和分配角色；重复用户名、未知角色、未知用户 | 合法写入与角色关联一致，查询不含密码或哈希；依次 409、400、404，无残留关联或部分写入 | 单测通过：未知角色拒绝；用户接口与事务未验证 |
| AC-05 | OPERATOR 和 VIEWER 分别请求全部用户操作（含分页）、设备管理写及配置写 | 均 403；不查目标是否存在、不改业务库、不调 EMQX；ADMIN 正向用例进入业务校验 | 真实 HTTP 确认 OPERATOR、VIEWER 即使伪造 X-Role 仍不能读管理员指标。完整管理写接口未验证。 |
| AC-06 | 三角色分别查设备、地图、点位、路线、计划、任务、指令、遥测、告警、规则及巡检记录；执行任务创建/控制、计划触发、手动指令、告警四操作 | 读均通过授权；列举的业务操作仅 ADMIN、OPERATOR 可进入业务校验，VIEWER 403；非法业务流转仍拒绝 | 三角色本人查询通过；ADMIN 指标 200，OPERATOR、VIEWER 为 403。业务路由矩阵待 G5-04。 |
| AC-07 | VIEWER + OPERATOR 用户尝试手动指令、用户管理；加入 ADMIN 后重新登录；另传伪造角色头 | 权限为并集：先允许指令、拒绝用户管理，加入 ADMIN 后可管理；请求头不能提权 | 单测通过：角色并集且 JWT 自报角色无效；HTTP 伪造角色头未验证 |
| AC-08 | 持有效令牌时依次停用、启用、降权、改密；模拟用户状态读取故障 | 按 U1 旧令牌不复活，撤权后 401；新令牌越权 403；故障不放行且不误报成功 | 真实库停用时拒绝登录和旧令牌；重新启用并递增安全版本后旧令牌仍为 401。降权、改密有规则测试，管理接口并发待验。 |
| AC-09 | 按 Q7 提交 7/8 码点及 72/73 UTF-8 字节密码，用可控时钟检查到期前和到期时刻 | 过短或超限密码 400、满足条件可创建；签发后 2h 到期即 401，不签发刷新令牌 | 单测通过：Unicode 7/8 码点、UTF-8 72/73 字节及到期等号；HTTP未验证 |
| AC-10 | 两管理员并发撤销最后可用管理权，重复提交同一角色集合，注入关联写入失败 | 按 U3 至少一名启用 ADMIN 保留；冲突 409，重复不增关联，失败回滚用户和角色变更 | 单测通过：禁止最后管理员降权或停用、重复变更不增版本；DB 并发与回滚未验证 |
| AC-11 | M1-01：匿名、VIEWER、OPERATOR、ADMIN 依次注册；再编辑、启停、轮换和吊销；对照查询、审计、日志与平台库 | 前三者分别 401/403/403 且无设备副作用；仅 ADMIN 注册/轮换成功时一次性交付密钥；拒绝和成功可追溯，任何持久记录均无设备密钥 | 未验证 |
| AC-12 | M1-05：代理写前失败、远端已变更但本地未提交、管理超时及重启补偿 | 按 U2 关联原操作、操作者、设备与 traceId，分别可见失败、待核实、补偿及最终结果；无虚假成功、无密钥或令牌泄漏 | 未验证 |
| AC-13 | 登录、用户写、设备管理前后及鉴权拒绝时分别注入审计落库故障 | 按 U2 登录不发令牌，本地变更不半提交，未记意图不调用代理；已发生远端副作用交 F001 对账；拒绝仍拒绝且有脱敏告警 | 临时库移走审计表，初始化失败且用户、角色绑定均为零；登录 500 无令牌、登录时间与版本均回滚，拒绝仍为 401。恢复审计后登录成功。设备及其他业务写待验证。 |

## 设计（Plan，按需填写）

- 模块边界与类设计：主 Agent 先定 `robot-common/common-security/` 骨架及单写者；F 提议 `SecurityFilterChain` 接入 JWT 校验、统一认证失败和拒绝处理，接口按方法授权。`AuthController`、`UserController` 只转换与校验，`AuthApplicationService`、`UserApplicationService` 编排用户校验、角色和事务，用户仓储隔离 MySQL。具体应用目录随骨架确认；其他域通过安全上下文取得已验证 `userId`，通过审计端口交接结果，不跨域读 Mapper。
- 接口契约 / 数据模型 / 消息模型（字段建议 U3/U4）：`/api/v1`，UTC ISO-8601，统一 `{code,message,data,traceId}`。`POST /auth/login` 输入 `username,password`，成功 data 为 `accessToken,tokenType,expiresIn`（Bearer、秒）；`GET /auth/me` 返回安全投影 `userId,username,status,roles`。`GET /users` 使用 `pageNum`（从 1）、`pageSize`（默认 20、最大 100），返回 `total,records`，比本人投影增加 `lastLoginAt`。令牌只出现在成功登录响应，不进入 URL 或缓存。
- `POST /users` 建议输入 `username,password,roles`，平台生成 `userId`，默认启用；`PUT /users/{userId}` 建议仅编辑用户名或重置密码，不兼做角色与启停变更。`POST /users/{userId}/enable`、`disable` 无业务载荷，`POST /users/{userId}/assign-role` 建议以非空 `roles` 集合整体替换；成功仅返回安全投影。非法输入 400，主体认证失败 401，权限不足 403，不存在 404，冲突 409，内部故障 500 仅提供脱敏诊断和 traceId。
- 数据：沿用 `deploy/mysql/migration/V1__init_schema.sql` 的 `sys_user`（`user_id`、`username` 各唯一）、`sys_role`（`role_code` 唯一）及 `sys_user_role`（`user_id,role_id` 联合唯一），V2 `V2__init_roles.sql` 只初始化三角色。已采用 `deploy/mysql/migration/V3__user_security_audit.sql` 增加安全版本及独立审计记录（sys_audit_log），含操作关联标识、阶段、操作者业务 ID 或匿名、目标类型与业务 ID、动作、UTC 时间、结果、原因码、traceId，按关联标识与目标时间检索。按全局约定使用 BIGINT 主键和创建/更新时间。不新增 MQTT 消息。回退先停相关写入并使不兼容令牌失效，保留审计与账号数据，以兼容应用及后续 Flyway 修正恢复，不改已执行迁移。
- 并发、幂等与恢复（建议）：启动时只接受经批准的签名配置和外部密钥，缺失不降级；登录验证 BCrypt 后复核状态与版本，签发绑定 `userId`、安全版本和到期时间的 JWT，事务提交后才响应。安全版本仅随安全属性变化递增，不因登录时间更新失效。变更管理权前按统一顺序锁定 ADMIN 角色行及目标用户，在事务内重查剩余可用管理员；重复启停或相同角色集合不重复变更。认证数据源异常拒绝访问，不用过时缓存兜底。
- 审计时序（U2 建议）：登录成功及本地管理写的结果随业务同事务提交，失败回滚后独立记录失败；匿名或无效令牌不得从未验证声明提取操作者。拒绝审计失败仍返回原拒绝并发出脱敏告警。F001 在远端调用前持久化无密意图，按同一操作标识追加阶段和结果，成功审计与本地终态同事务；提交失败保留意图供 F001 扫描核实，F012 不代调代理。重试按操作、阶段和尝试标识去重，保留真实多次尝试，不把 traceId 当幂等键。
- 设计模式选型（变化点 → 模式 → 装配 → 放弃的替代方案）：认证与授权检查贯穿各入口 → Spring Security 过滤器链及方法授权 → 统一配置注入身份查询、JWT 校验与拒绝处理 → 不在每个 Controller 手写判断。三角色集合运算无其他变化点，不引入动态权限引擎。
- 已加载编码规范技能：`java-spring-patterns`、`distributed-microservice-architect`。用户实时读取采用构造器注入查询端口，单一稳定策略不建注册表；查询失败不重试、不放行。
- 测试策略：JUnit 5 + Mockito、可控时钟覆盖令牌边界，真实 Security 链按方法、路径和角色参数化，Testcontainers MySQL 验证迁移、并发与回滚；联调 F001/F002 用真实 EMQX，对照脱敏响应、库、审计及代理证据。Phase 0/1 先跑安全与设备子集，Phase 5 补齐实际路由和 F009 握手。待骨架就绪用 Java 21 运行 `mvn -pl robot-common/common-security,robot-interfaces/rest-api -am test`、`mvn clean verify`（均未执行）。

## 实现计划（Tasks）

- [ ] T01 建立用户仓储、固定角色及安全初始化 → 文件：`robot-infrastructure/`（用户持久化，目录待主确认） ｜ 依赖：主 Agent 分配文件、V1/V2、U3 ｜ 覆盖：AC-01、AC-04 ｜ 先写失败测试：`bootstrapNeverCreatesDefaultPassword`
- [ ] T02 定义审计结果、事务边界与失败处理 → 文件：`robot-common/common-security/`（获授权后）、`robot-infrastructure/`（审计适配） ｜ 依赖：U2/U4、主 Agent 批准迁移及单写者 ｜ 覆盖：AC-11、AC-12、AC-13 ｜ 先写失败测试：`auditFailureCannotGrantAccess`
- [ ] T03 登录、本人、JWT 校验及统一拒绝 → 文件：`robot-common/common-security/`（获授权后）、`robot-interfaces/rest-api/`（认证） ｜ 依赖：T01、T02、Q7、U1 ｜ 覆盖：AC-02、AC-03、AC-08、AC-09、AC-13 ｜ 先写失败测试：`expiredTokenRejectedAtBoundary`
- [ ] T04 实现用户管理、撤权与并发保护 → 文件：`robot-interfaces/rest-api/`（用户接口）、`robot-application/`（用户应用，待定） ｜ 依赖：T03、U3 ｜ 覆盖：AC-04、AC-05、AC-07、AC-08、AC-10、AC-13 ｜ 先写失败测试：`concurrentDemotionsPreserveLastAdmin`
- [ ] T05 联验设备管理授权与审计补偿 → 文件：`robot-interfaces/rest-api/src/test/`（安全用例） ｜ 依赖：T03、F001/F002、M1 故障开关 ｜ 覆盖：AC-05、AC-11、AC-12、AC-13 ｜ 先写失败测试：`remoteWriteWithoutLocalCommitIsNotSuccess`
- [ ] T06 Phase 5 全路由权限矩阵回归 → 文件：`robot-interfaces/rest-api/src/test/`（权限矩阵） ｜ 依赖：T04、T05、各域 P0 接口及 F009 ｜ 覆盖：AC-03、AC-05、AC-06、AC-07、AC-08 ｜ 先写失败测试：`operatorMayCommandButCannotRotate`

### 首批交接：公共安全规则

- [x] T01a / T04a `robot-common/common-security/src/` 下 `PasswordPolicy`、`Role`、`Permission`、`UserSecurity` 及 `SecurityRulesTest` → AC-01、02、04 至 10。`QUERY` 仅限业务查询，用户查询仍需 `MANAGE_USERS`。变更时传入事务内变更前启用 ADMIN 总数（含本人）。
- [x] T03a 同目录 `UserSecurityQuery`、`JwtAccessTokens`、`JwtAccessTokensTest` → AC-02、03、07 至 09。以外部随机密钥（至少 32 字节）、非空 issuer/audience、Clock、查询端口构造；只接受 HS256。`issue(userId, authenticatedVersion)` 须传验密时读取的版本，`verify(token)` 返回实时安全快照。认证失败抛 `SecurityException`，查询不可用抛脱敏 `IllegalStateException`，均不放行。
- 涉及文件：上述 8 个 Java 文件及 `changes/CHG-F012.md`。Java 21，Spring Boot 3.5.16 管理 `spring-security-crypto` 6.5.11、JUnit 5.12.2；JJWT 0.12.6（`jjwt-api` 编译，`jjwt-impl`、`jjwt-jackson` 运行时）。使用同版隔离 POM，无新增工程依赖。
- 命令与证据：`pwd`、`ls`、`rg`、`cat`、`javap` 核对规范与基线，`cp -n` 复制 CHG 和隔离 POM，`apply_patch` 先写测试。`mvn -o -f work/dev2/check/robot-common/common-security/pom.xml test` 首次因缺类编译失败，初版 19 项中 4 项解析器配置错误，改限定算法的密钥选择器后 21 项通过；新增 `expiredTokenRejectedAtBoundary` 与 `tokenExpiringDuringLookupIsNotReturnedAsAuthenticated` 后 24 项中 2 项失败（`red-lookup.log`）。查询前后均校验到期等号后，同 POM `clean verify` 24 项通过，0 失败、错误或跳过（`green.log`）。主 Agent 另报告集成后 26 项通过，非本窗口独立全量验收。
### G1-04 · 2026-12-21 主 Agent 独立验收通过

- [x] T01b V3、UserMapper、MySqlUserRepository、UserModule 装配、环境初始化。首次真实启动漏装配导致预期 1 人、实际 0 人，补齐后验证通过。
- [x] T02a SecurityAudit 及用户初始化、登录和拒绝审计，事务内写成功结果，失败记录独立处理。日志与响应不泄漏验收口令、哈希、密钥或已签发令牌。失败注入只使用临时 MySQL，预期初始化进程报错后检查无半提交。
- [x] T03b UserAuthService、AuthController、BearerAuthenticationFilter、UserWebConfiguration 和平台入口。仅公开 GET 健康和 POST 登录；三角色可 GET 本人，管理员可 GET 指标。无 Cookie 会话，其他路由默认拒绝。启动前从外部注入独立签名密钥，使用步骤见 deploy/README.md。
- 开发 2 的持久化、服务与过滤链失败测试已保留。主 Agent 集成后执行 mvn -B -ntp -o clean verify，64 项全过；python3 -B deploy/tests/test_foundation.py 三项通过；python3 -B deploy/tests/auth_acceptance.py -v 真实 MySQL 及 HTTP 通过。过期样本由 ExpiredToken.java 用同一签发组件及偏移时钟生成。角色样本、停用及版本变更直接在一次性测试库准备。未执行完整用户管理和设备业务，F012 保持开发中。
