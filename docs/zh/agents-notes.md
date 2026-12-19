# AGENTS.md 配套说明：机制、实现细节与变更背景

语言: [简体中文](agents-notes.md) [English](../en/agents-notes.md)

> AGENTS.md 只保留规则本身；本文收录瘦身时移出的细则（为什么这样设计、怎么实现、历史背景），改到对应模块前按需读。与代码冲突时以代码为准，并同步修正两处。

## 构建与测试

- lombok 1.18.48、groovy 4.0.33（org.apache.groovy）为钉版勿回退（JDK 25 基线验证可用）；注解处理器依赖必须走 `annotationProcessorPaths`。

Maven 多模块，BSD-3-Clause。本机构建与 CI 统一 JDK 25（LTS；temurin/homebrew 均可），产物即成 Java 25 字节码；宿主机扩展构建（build-extension.sh）同样要求 JDK ≥25（编译目标钉在 25，低于 25 直接中止）。CI（temurin 25）经 `mvn test -pl datapoly-test -am` 运行测试：各模块测试统一集中在 datapoly-test 模块（JUnit 4 + 手写 fake，包名与被测模块保持同包以访问 package-private 成员），其余模块不含 src/test。真实元库契约 `MetaStore*Test`（Testcontainers 起 MySQL 8.0 / PostgreSQL 14：跑全部 Liquibase 变更、把每条 mapper 注解 SQL 在两个引擎上各执行一遍、钉 update_time / 整行替换 / 分批清理 / 建版本重试）随同一命令运行——探测不到 Docker 时整体跳过，CI 有 Docker 所以会跑；新增迁移或注解 SQL 不必另写入口，但**种子数据必须能在全新库上自洽消费**（client_group 真的引用到种子行）。安全链/控制器的 MockMvc 用例依赖 `datapoly-test` 里 test 作用域的 spring-test / spring-boot-test*（刻意不引 junit-jupiter：surefire 会改用 JUnit Platform provider，没有 vintage 时 JUnit 4 用例被静默跳过）。CI 另有并行的前端 job（Node 24：`npm ci`、`vitest`、生产构建）。测试代码本身的 AIR 约定由 `com.cs.testing.TestSuiteContractTest` 机器检查（读本模块测试源码，注释与字符串字面量不计）：不打印 / `printStackTrace`、不 `@Ignore`、不引 jupiter / TestNG、带 `@Test` 的类必须有断言且文件名匹配 surefire 模式、嵌套类不带 `@Test`、不固定方法顺序（`InetUtilsTest` 的 hosts-file 探针除外）、不 ≥1s 固定 sleep（`MetaStoreContractTest` 的秒精度等待除外）、不用未播种随机；改 JVM 级状态（系统属性、标准流、Locale）必须挂对应 `Restore*` 规则。例外表自带活性检查，理由消失即须删除。

- 三服务经 Eureka 互联：manager（8090，Liquibase 唯一迁移执行方）、executor（8092）、gateway（8091 唯一对外入口）。actuator 在各自独立的**管理端口**上（manager 18090 / gateway 18091 / executor 18092，env `DATAPOLY_MANAGEMENT_PORT` 按服务覆盖），随实例以 Eureka 元数据 `management.port` 发布，`NodeService` 读它去各节点取 `health,info,metrics`（拓扑页的 CPU/内存/磁盘）；服务端口上不再有 `/actuator/**`，容器与 K8s 探针须改打管理端口。管理端口无鉴权、仅内网：不发布、不经网关/ingress 路由、也不进 `EXPOSE`。前端 datapoly-manager-ui 非 Maven：manager resources 下的 `index.html` 与 `static/` 为构建产物 **不入库**（已被 .gitignore 排除，勿提交/勿 git add -f），打包前由根目录 `build-ui.sh`（node:24-alpine 容器，本机无需 Node）生成——`build.sh` 与 `docker-maven-build.sh` 已在它之前前置 `build-extension.sh`（宿主扩展装配：本地已有 `datapoly-extension` 目录即构建，否则无操作）及该 UI 步骤；纯 `mvn package` 的 jar 不含 UI。`build-ui.sh debug` 产出 devtools 可用的调试构建（`DATAPOLY_UI_ENV=debug`，NODE_ENV=development），仅限本机联调、勿随发行版发布；`build.sh`/`docker-maven-build.sh` 会透传首参给 build-ui.sh。

## 模块与命令

- 发行构建：`./build.sh`（前置 build-extension.sh 与 build-ui.sh 再 mvn package）

SQL/DSL/GraphQL → RESTful API 的数据访问中间件（Boot 3.5.x LTS + Cloud 2025.0.x，jakarta 命名空间）。Maven 模块：common（通用定义）、mcp（LLM MCP 协议）、template（SQL/GraphQL 内容模板）、persistence（数据库持久化）、core（接口核心实现）、cache（执行缓存）、executor/gateway/manager（三服务，见下）、test（集中全部测试）、dist（发行打包）；`datapoly-manager-ui` 为前端（非 Maven）；`drivers/` 装配 20+ 数据库 JDBC 驱动；`build-docker/` 镜像与 compose 一键安装。执行引擎三选一：SQL、SCRIPT、GRAPHQL（`ExecuteEngineEnum`；GRAPHQL 引擎以单份 SDL 文档定义接口，`type Query` 根字段经 `@sql` 指令挂 SQL 模板、运行时装配 schema，详见 docs/*/usage.md）。改动前按需读 docs/{zh,en}/ 下 overview.md、usage.md、build-deploy.md、data-task.md（涉及 DataTask 必读）。API 文档注解用 springdoc/swagger v3（io.swagger.v3.oas.annotations），勿引入 springfox。

- 构建三服务镜像：`sh build-docker/build_and_push_image.sh`（内部走 docker-maven-build.sh，同步发行目录后出镜像并补打 `:latest` 供 compose 消费；`IMAGE_NAMESPACE` 覆盖命名空间、`PUSH_IMAGES=1` 连带推送，首参 debug 透传 build-ui.sh）。本地 compose 覆盖写进被忽略的 `build-docker/install/docker-compose.override.yaml`，勿提交。

## 网络分段与请求链路

- 仅 gateway 对外发布端口；manager 与 executor 除 Eureka 外无 HTTP 直连，新增直连须同步更新白名单与本文件。

- manager 内置两个 MCP Server（均走 `?token=` 查询参数或 `Authorization: Bearer` 头鉴权、失败 401，`/mcp/**` 豁免会话拦截器）：数据 MCP `/mcp`·`/mcp/sse`（任意 MCP 令牌，调用数据 API tools）；管理 MCP `/mcp/admin`·`/mcp/admin/sse`（仅 `mcp_client.manage_flag=1` 令牌，`dp_{entity}_{action}` 工具覆盖数据源/模块/分组/API/客户端等实体增删改查，见 `McpAdminTools`）。`/mcp`·`/mcp/admin` 是 dual-era Streamable HTTP 单端点（唯一实现 `WebMvcStreamHttpServerProvider`，无会话、响应恒为 application/json：legacy initialize 客户端 2025-03-26~2025-11-25 + modern 2026-07-28 无状态 `server/discover` 与每请求 `_meta` 版本、`Mcp-Method`/`Mcp-Name` 头校验，支持版本集只有该类 `SUPPORTED_PROTOCOL_VERSIONS` 一份）；`/mcp/sse` 为官方已弃用的旧 HTTP+SSE 传输，仅存量客户端保留（连接鉴权失败回 401，与 Streamable 端点同状态同形状；会话内每条消息都重新校验开会的令牌，令牌被删或失去 manage 即 401 并关闭会话）。工具执行的非业务异常只回通用错误文案（`exception.ERROR_INTERNAL_ERROR`），细节进日志。manage 令牌等同管理员（可读 appSecret 与 MCP 令牌明文），创建/授予须走已认证会话。

- executor `GatewaySourceFilter`（`/*`）：`trusted-cidrs` 仅 IPv4 CIDR；K8s 探针打管理端口即可，无须加入；`auth-token` 设置后必须带头 `X-DATAPOLY-Gateway-Token`（恒定时间比较，gateway 配 `DATAPOLY_GATEWAY_TOKEN` 注入）。gateway 未设 token 时注入哨兵 `UNSET`，勿改回空默认（SCG 启动会失败）。

- **失败锁定键的客户端地址（唯一一处采信转发头的地方）**：gateway 的 `ClientAddressFilter` 对每个转发请求**覆盖写入** `X-DATAPOLY-Client-IP`（客户端自带的值不保留）；仅当对端地址落在可信代理网段内、且该头是单个合法 IP 字面量时才采信它，否则恒用 `getRemoteAddr()`——executor 的 `/token/generate` 复用 `trusted-cidrs`，manager 的登录/改口令用 `datapoly.security.trusted-proxy-cidrs`（env `DATAPOLY_TRUSTED_PROXY_CIDRS`，缺省空 = 不采信；标准部署里 manager 在网关之后，compose 已把网关地址配进去）。判据只有 common 的 `ClientAddressResolver` 一份，CIDR 匹配在 `InetUtils.matches / matchesAny`。它只用于限流/锁定键，**不参与任何访问控制**。

- **请求链路 ID（日志串起来用，不参与任何判定）**：每个请求都带 `X-DATAPOLY-Trace-Id`。gateway 的 `ClientAddressFilter` 在入口定下 id：调用方自带且格式合法（`[0-9A-Za-z._-]{1,64}`，取首个值）即**沿用**，缺省或不合法则生成 UUID——外部系统带上自己的 id，整条链路（gateway 两行日志 → executor/manager → 脚本池线程 → 响应头回写）用的都是这一个 id；写入转发请求时作为该头的**唯一值**（其它拼写与重复值不保留）。与 `X-DATAPOLY-Client-IP` 不同，这里客户端自带的值是刻意采信的：只做日志关联、不参与任何判定，格式不合法的值绝不进日志。该 id 随转发请求传给 executor/manager，并在响应提交前回写同名响应头；gateway 每请求两行日志（`access api from client : …, traceId : X` 与收尾的 `access api completed, …, status : N, cost : S s, signal : …, traceId : X`，链路出错为 WARN——异步 appender 不丢 WARN）。manager/executor 经 core 的 `TraceIdFilter.registration()` 注册（两服务各一个 `FilterRegistrationBean`：`/*`、order `HIGHEST_PRECEDENCE`、REQUEST/ASYNC/ERROR）把该头放进 MDC `traceId`，pattern 为 `[%thread] [%X{traceId}]`（脚本池线程由 `ScriptExecutorService` 在交接调试记录的同一处把 MDC 带过去，`ExecuteSQL` 等脚本日志同样带 id；定时任务等无请求的线程为空）；直连服务与 gateway 同一判据（无此头就地生成、格式不合法则替换），判据只有 common 的 `TraceIdUtils` 一份。

- 访问控制（来源过滤、防火墙）的来源判定只用 `getRemoteAddr()`，勿信任何转发头；唯一例外是上一条的锁定键地址。访问记录的 `ip_addr` 取 XFF 首段只作审计展示、可伪造，不作任何判定。

## 凭据与启动器

真实值一律环境变量注入，禁止写回仓库 yaml：`DATAPOLY_ADMIN_PASSWORD`、`DATAPOLY_REDIS_PASSWORD`、`DATAPOLY_DS_AES_KEY`（轮换前须用旧密钥导出重录）、`DATAPOLY_CORS_ALLOWED_ORIGINS`、compose 的 `MYSQL_ROOT_PASSWORD`/`MYSQL_PASSWORD`（演示默认 123456）。演示凭据 admin/DataPoly@123456、test/test 正式部署必须修改；actuator 只暴露 health,info,metrics 且只在管理端口上。`DATAPOLY_CORS_ALLOWED_ORIGINS` 缺省为空（CORS 关闭）；`DATAPOLY_TRUSTED_PROXY_CIDRS` 声明 manager 锁定键的可信代理网段（compose 缺省取自身网段）；元库 JDBC 的 `MYSQLDB_USE_SSL`（缺省 false）与 `MYSQLDB_SERVER_TIMEZONE`（缺省 Asia/Shanghai），URL 里不再有 `allowMultiQueries`；发行版启动器认 `JAVA_OPTS`（非空即整体替换内置的 4G 堆参数，空则维持原样）。Linux 启动器只导出 config.ini 里白名单内的键，凭据类变量必须由 shell 环境注入、不读 config.ini（Windows 的 `*_startup.cmd` 则全量读入）。飞书登录凭证 `DATAPOLY_FEISHU_APP_ID`/`DATAPOLY_FEISHU_APP_SECRET` 同样只从环境变量注入：compose 取被忽略的 `install/.env`，发行版 `conf/config.ini` 留空即关闭（`datapolyctl.sh` 只在键有值时导出，空串会让布尔属性宽松绑定失败）。

## 端点防护、会话与权限

`/token/generate` 与 `/user/login`：按 clientId/IP 限流，缺省分两档——`/token/generate` 在 executor 按 clientId+IP 键缺省 10 次/分（`datapoly.executor.token.rate-limit-per-minute`），在 gateway 按 IP 的外层缺省 20 次/分（`datapoly.gateway.token-rate-limit-per-minute`），`/user/login` 按 IP 缺省 10 次/分（`datapoly.manager.login.rate-limit-per-minute`）；`LoginGuardTest` 与 `ClientAddressFilterTest` 各自钉住 yaml 默认 = `@Value` 回退 = 字段初值。网关外层刻意是 executor 的两倍：经 NAT 访问时多个客户端共用一个 IP，若同为 10 它们会挤占同一个窗口而误触 429；按部署经 `DATAPOLY_GATEWAY_TOKEN_RATE_LIMIT_PER_MINUTE` 调整，改缺省时 AGENTS.md 与对应测试一起动。再加连续失败锁定，内存实现重启清零（IP 即「网络分段」里的客户端地址：可信网关之后是透传的客户端地址，不再退化成 `clientId@网关` 而被任何人锁死）。secret/token 比较一律 `MessageDigest.isEqual`；错误响应只回通用错误码，堆栈只进日志与 access_record。

- 终端调用方的 `apiPageSize` 上限与控制台一致（1000，`PageSizeUtils.getSizeFromParams` 静默钳制，`total` 不受影响）；管理端的下拉/筛选「取全量」一律走 `src/utils/pagedFetch.js`（每页 50 条循环翻完），不要再发 `size=2147483647`。

- 登录会话（管理端登录态）**落库**在 `DATAPOLY_LOGIN_TOKEN`（**V1_7_0** 迁移建，MySQL/PG 双份；`access_token` 唯一索引、`username` 与 `expire_at` 各一个索引，时间列为 epoch 秒、与 `DATAPOLY_APP_CLIENT.expire_at` 同口径）。判据只有 core 的 `LoginSessionService` 一份：`issue`（口令登录与外部账号提供方——如飞书扩展登录——都走它）/`resolve`（缓存未命中查库并回灌，是 manager 拦截器唯一的会话判据）/`revoke`/`revokeAll`。有效期 = 签发时刻 + `datapoly.security.login-token-ttl-seconds`（env `DATAPOLY_SECURITY_LOGIN_TOKEN_TTL_SECONDS`，缺省 **604800 = 7 天**），**绝对过期**、不随使用延长——**manager 重启不再把所有人踢下线**（`CacheUtils` 只是它的第一层读缓存，条目带 `expireAt`，越过过期的条目一律拒绝，故 TTL 配得比 `CacheUtils` 的 2h 空闲窗口短也正确）；`CacheUtils` 从「会话本体」降级为缓存后，别再往它里面按 token 存业务对象（`resolve` 仍认旧的「token → SystemUserEntity」格式，仅为兼容旧扩展构建，新代码勿依赖）。**删行即失效**：`/user/logout`、自己改口令（`revokeAll(username, 当前token)`，保留当前会话）、`DATAPOLY_ADMIN_PASSWORD` 真的改了 admin 口令时（`revokeAll(username)`，全踢）；过期行由 `LoginTokenCleanService`（manager 启动 + 每晚 0 点）与逐请求的惰性删除两路清理。账号行仍是**每请求回查**的权威（锁定/删除/角色即时生效，缓存里只存 username + expireAt，不存角色）。多 manager 部署下，别的进程删掉的行最长要等本进程缓存条目空闲 2h 才被察觉（与客户端 token 的撤销传播同一量级；单副本形态不存在该窗口）。

- manager 认证/授权由 **Spring Security 完整接管**（依赖只加在 manager 模块）：`SecurityConfiguration`（com.cs.manager.config）是**豁免清单的唯一来源**——`/user/login`、`/mcp/**`（自带令牌校验，连 Authorization 头都不解析，MCP Bearer 令牌不能被登录闸门吃掉）、静态资源（含 `/`、`/static/**`）、swagger 全系、`/actuator/**`、**`/eureka/**`（漏了 executor/gateway 注册就断）**、`/error` 与 `/error/**`（原写法 `/error**` 在 Security 6.5 的 MVC matcher 下放行了 `/errors` 这类同段路径、却拦住了 `/error/子路径`，MockMvc 实测后改写）、health——链的 permitAll 规则与 `TokenAuthenticationFilter` 的跳过列表共用这同一份。安全响应头保持 Spring Security 默认（nosniff、`X-Frame-Options: DENY`、HSTS 仅 HTTPS、no-store——内置 UI 的静态资源因此每次重新拉取）；CORS 缺省**关闭**（`datapoly.cors.allowed-origins` 为空，跨域请求一律 403），需要跨域的部署必须显式配置 `DATAPOLY_CORS_ALLOWED_ORIGINS`（本机 `npm run dev` 直连 manager 属跨域，同样要配）。过滤链、CORS 与 `@RequirePermission/@RequireAdmin` advisor 的强制由 `SecurityFilterChainTest` 以真实链路回归。`TokenAuthenticationFilter`（com.cs.manager.security）是原会话拦截器的 filter 化：Bearer → `LoginSessionService.resolve` → 回查账号行 → 发布 `ROLE_ADMIN`/`ROLE_USER`（取自数据库行，脏值 fail-closed 为 USER）并保留 `request.setAttribute("username")`（self-service 端点消费）。401/403 保持 ResultEntity 形状：filter/链层走 entryPoint/`AccessDeniedHandler`（`SecurityResponses`），方法层 `AccessDeniedException` 由 `ExceptionController` 统一映射 `ERROR_ACCESS_FORBIDDEN`。

- 权限矩阵（模块×操作，直接挂用户）：表 `DATAPOLY_USER_PERMISSION`（**V1_8_0**，MySQL/PG 双份；`actions` 为 R/C/U/D/X 逗号集，epoch 秒，(username, module) 唯一，保存=事务内整表替换）。保存语义：**未出现在请求里的模块回到默认只读；出现但 `actions` 为空的行是显式「连读也收回」**（旧语义把空行丢弃而回落默认只读，读权限无法彻底收回）。管理页的权限框读 `GET {V1}/user/permission/effective?username=`（每个模块的有效动作 + `customized` 标记），不再读配置行。**判据只有 manager 的 `PermissionService` 一份**：ADMIN 全通过不读表；USER 某模块无配置行=默认只读 R；有行=按行精确生效（行里没 R 连读也收回）。行按请求回查（与账号行同策略，改完下一请求即生效）。端点标注用 `@RequirePermission(module, action)`（发布/下线/恢复归 U，调试/预览/执行/parse 归 X）或 `@RequireAdmin`（用户管理、权限配置与敏感明文——appSecret、MCP token——以及 MCP 工具的新增/修改（工具一经注册即对所有数据令牌可用）、带枚举内容的数据任务保存，**刻意不进矩阵**，防 USER 借矩阵自我提权），由 `SecurityConfiguration` 注册的 advisor 强制；`datapoly-test` 的 `ControllerPermissionContractTest` 扫描全部 controller 兜底——**新增端点必须标注或显式进 allowlist，否则测试红**。模块/操作枚举在 common（`PermissionModule`/`PermissionAction`，与前端 i18n 的 modules 词条一一对应）。用户管理端点在 `SystemUserController` + `SystemUserManageService`：不能改自己的角色/锁定、不能降级或锁**最后一个可用 ADMIN**、重置口令即 `revokeAll` 全踢。

- 发行分拣（dist package.xml）：`spring-boot-starter-security` 与 `spring-security-*` 只进 **lib/manager**——lib/common 与 lib/webmvc 都被 executor 共享（datapolyctl.sh），security 自动配置会把那两个服务全部锁死。lib/common 里的 `spring-security-crypto` 是 eureka-client 的**预存**传递依赖（纯加密工具、无自动配置，无害），不是安全栈泄漏，勿当漏网误修。

- 应用客户端认证算法**按客户端**选择：`DATAPOLY_APP_CLIENT.auth_type`（**V1_9_0**，MySQL/PG 双份；默认且保留值 `token` = 内置 Bearer Token）。扩展实现 `com.cs.common.auth.ClientAuthenticator`（common），经 `META-INF/services/com.cs.common.auth.ClientAuthenticator` 或 Spring Bean 注册（Spring 覆盖同名 SPI、`token` 不可覆盖；`supports()` 只判凭证形状且不读 body，`requiresRequestBody()` 才缓存并重放 body）。**注册表只有 manager/executor 都扫描的 `com.cs.core.auth.ClientAuthenticators` 一份**：manager 的 `/client/auth-types` 供前端下拉、保存时校验未知类型；executor 的 `AuthenticationFilter` 按形状选实现并强制客户端行声明的类型匹配——无实现/多实现/类型不符一律 401（fail-closed），非 `token` 客户端禁止调用 `/token/generate`。**客户端到期由该 filter 对所有算法统一判定**（判据只有 common 的 `ClientAccount.isExpired` 一份，`ClientTokenService` 的令牌到期也走它）：过了 `expire_at` 即 401，扩展实现不必也不应自行判断；「一次性」到期靠内置 token 的一次性令牌兑现、仅 `token` 可选（manager 创建校验 + 请求 401 + 页面置灰）。客户端行本机缓存 10s（`datapoly.executor.metadata-cache.*`），与其他元数据一致；新增算法只改扩展，前端下拉自动出现。

## 前端

- 前端登录态存 **localStorage**（不是 sessionStorage：一周的会话必须跨关标签页/关浏览器；键与清空范围集中在 `datapoly-manager-ui/src/utils/authStorage.js`，`src/assets/http.js` 的 Bearer 注入与登录页写入都走它，退出登录只清这几个键、不动 `locale` 与 `activePath`）。路由守卫 `src/utils/authGuard.js`：未登录访问任意非登录页先跳 `/login?redirect=<fullPath>`（只接受以单个 `/` 开头的站内路径），登录成功后 `replace` 回跳；`http.js` 判出 401 时经 `authStorage` 清本地登录态并带 `redirect` 跳登录——「有没有 token」只认 `authStorage.hasAuthToken()`。

- 默认前端扩展目录 `datapoly-extension/front`（同被 .gitignore 排除）经 datapoly-manager-ui 编译期装配：webpack `@extension` 别名自动探测该目录 `src/index.js`（见 build/webpack.base.conf.js）、`src/extension-stub` 为缺省回退、扩展路由与 i18n 词条在 manager-ui 入口深合并、登录页扩展区渲染 `@extension` 的 `loginExtras` 组件数组（`src/views/login/index.vue`，stub 为空数组）——这五处钩子（build/webpack.base.conf.js、src/extension-stub、src/router、src/main.js、src/views/login/index.vue 的 loginExtras 挂载点）勿移除或改名；目录不存在时 CI 与普通构建不受影响。front 自带 `package.json` 可直接启动（`npm run dev`，复用宿主 webpack 链，前置为宿主 node_modules 已安装、Node 24——dev server 与生产构建均已实测）。

- 用户角色见 `DATAPOLY_SYSTEM_USER.user_role`（`ADMIN`/`USER`，v1.4.0 迁移：新行默认 `USER`、存量行回填 `ADMIN`），登录响应 `AccessToken.role` 带回该值。ADMIN 全通过；USER 由权限矩阵决定每个模块的 R/C/U/D/X（见「四、端点防护」）。角色判定只认**数据库行**（filter 每请求回查），前端传的任何值不作数。界面裁剪只是体验层：`datapoly-manager-ui/src/utils/permissions.js` 是前端**唯一**判据（登录后/刷新时拉 `/user/permission/self` 有效矩阵，`can(module, action)`/`isAdmin()`；未加载完成按默认只读保守处理），`ROUTE_MODULES` 与菜单显隐判据在 `src/utils/menuVisibility.js`（一级与递归子路由走同一个过滤：`hidden` 与 `$can`），asideBar 引用它；各页 `v-if="$can(...)"` 控写按钮，后端为 `@RequireAdmin` 的入口同时要求 `$isAdmin()`（用户管理页 `/user/manage`、MCP 工具页的新建/编辑、管理 MCP 令牌）——勿在页面里散写角色字符串比较，后端才是权威。

- 前端错误弹窗**只由同一个去重闸门决定弹不弹**：`datapoly-manager-ui/src/utils/popupGate.js`（`main.js` 在 `Vue.use(ElementUI)` 之后装一次）包住 `window.alert`、`Vue.prototype.$alert`、`Vue.prototype.$message` 三个入口，同一 key 在 **3 秒窗口**内只放行第一个；窗口**从弹窗关闭时刻起算**——原生 alert 阻塞 JS，被阻塞的重复回调都在用户点掉之后才执行，按「打开时刻」起算会让整队重复弹窗在第一次点击后全部放行，那正是「点掉一个又冒一个」的成因。`src/assets/http.js` 的响应拦截器判出会话失效（会跳 `/login` 的 401）时把后端 message 交给它登记；**403 不在此列**——它是权限不足（矩阵拒绝），只 `notifyError` 弹错误、留在当前页，不登记也不跳登录（弹错文本仍经闸门按自身文案去重），凡文案**包含**该 message 的弹窗算同一次事件，故不同页面前缀（`加载失败：…` / `加载列表失败:…`）也只弹第一条；扩展 front 编译进同一个 bundle、共用这份闸门（改它不用动扩展仓库），`$confirm`/`$prompt` 刻意不包（它们是提问、必须每次都出）。这是前端弹窗去重的唯一判据，勿在页面里另写一套（宿主 + 扩展的 `alert`/`$alert`/`$message` 调用点都靠它收口）。唯一的豁免是登录页的登录失败提示：`popupGate.alertUngated` 调用未包闸门的原始 `$alert`，只许登录页的失败分支使用。

- 版本内容（接口快照）**只由一个渲染器显示**：接口列表页（`src/views/interface/list.vue`）每行的「历史版本」按钮读的是详情页版本抽屉那份列表（`GET /version/list/{id}`），点「查看」跳 `/interface/detail?id=<接口>&commitId=<提交>`，详情页（`common.vue`）在 `created` 时按 `commitId` 载入 `/version/show/{commitId}` 的快照只读展示并标出「正在查看版本 Vn」；`commitId` 是路由上的唯一判据（在线接口详情页 `service/detail.vue` 用同一个参数名做同一件事；详情页抽屉里的「查看版本」同样用 `$router.replace` 把它写进路由；在线详情的「切换线上版本」成功后把 `commitId` 更新为刚上线的版本），退出（红色「退出版本查看」）必须把它从 URL 去掉——否则刷新又回到快照；快照读不到时报错并回落到草稿，别留一张空白只读页。列表页别另造一套快照渲染，也别把版本号塞进 `?id=` 之外的地方；「快速上线」把发版与上线合成一个动作（发版后按**回读**的最新版本上线，不假设版本号），它是唯一一处不先选版本就上线的入口。

## DataTask

- DataTask 投递 Sink 仓库内置零实现，外部以 Spring Bean / `META-INF/services` 注册（SPI `com.cs.common.datatask.DataTaskSink`；服务端导出类投递——如 MaxCompute `UNLOAD` 直写对象存储——另实现可选接口 `DataTaskStatementSink`：`handlesStatement` 判定、`executeStatement` 执行，引擎跳过整条行式管线并在阻塞期间代为续租，取消只在提交前拦得住；不接受绑定参数的引擎（`UNLOAD` 即如此）用 `requiresInlinedParameters()` 声明，引擎会把 `#{}` 的值按类型渲染成转义字面量后重渲染并重问一次 `handlesStatement`（字面量的引号转义按数据源类型选：标准 `SqlLiteralInliner` 单引号翻倍、不动反斜杠，PG/Oracle/DB2 通用；ODPS 用子类 `SqlLiteralInliner.MaxCompute` 保留反斜杠转义），定义照常用 `#{}`，无法内联的值（数组/对象整体绑定、占位符与值数量不一致）按明确错误失败）；宿主可自行维护本地扩展：在顶层 `datapoly-extension/`（已被 .gitignore 排除，独立 git 仓库）下用 `backend/` 放 Maven 扩展模块（依赖钉版在模块自身 pom、不进根 reactor，由入库脚本 build-extension.sh 在宿主机 JDK 25 构建后投放 lib-extra/，随发行版装配进各服务 classpath）、`front/` 放扩展 UI；API 扩展点 `ApiAssignmentPostProcessor` 注册方式相同、须同步执行且保持轻量。详见 docs/*/data-task.md。

- 数据任务**预览只读**：`DataTaskPreviewGuard` 在打开业务连接池之前判定渲染后的语句，只放行单条 `SELECT` / `WITH`（CTE）；UPDATE/DELETE/INSERT/DDL/多语句/未闭合引号一律 `ERROR_INVALID_ARGUMENT`，真正提交不受影响。

- 数据任务取消/超时的生效：续租任务（`lease-seconds/3` 一次）每次 tick 同时检查取消标记，命中即从续租线程对在途 `Statement` 调 `cancel()`——阻塞在 `execute()`/`next()` 的语句不再等到 query-timeout；驱动不支持 cancel 时退回批边界检查，作业以 CANCELED 而非 FAILED 收尾。

- 终态事件：排队中被取消的作业由处理取消的节点（manager）发布 `CANCELED`，被 reaper 回收的作业由执行回收的节点**逐个**发布 `FAILED`（回收是逐条条件翻转 `DataTaskJobDao.reapExpiredReturning`，多节点同时回收也只发一条）——只部署在 executor 上的监听器收不到 manager 发的那条。

- 枚举取值 provider：非默认 provider **恰好一个**命中才解析，多个命中直接报错（与 `ClientAuthenticators.select` 同样 fail-closed），没有命中才回落内置。

- 数据任务参数声明不允许「OBJECT + 数组」：`DataTaskService` 保存时拒绝、binder 恒抛（接口配置里该声明仍受支持，两处判据不同）。`/data-task/jobs/search` 与 `/data-task/list` 是分页接口：不带 page/size 按 `{1,1000}`，要全量的调用方循环翻页。

- 导出参数枚举：顶层标量/数组参数用 `params[].isEnum` 标记（`ItemParam` 字段，随 params JSON 持久化；OBJECT 不允许），候选值存 `DATAPOLY_DATA_TASK_PARAM_ENUM`，刷新配置存 `DATAPOLY_DATA_TASK_DEF.enum_config`（表与列均 **V1_10_0** 迁移建，MySQL/PG 双份）；值按 `def_id+param_name` 整组替换（DAO 方法自带事务，手工刷新与调度路径都没有外层事务），失败保留旧值。宿主 UI 不含数据任务页面（由前端扩展提供），其执行/预览弹窗只把这些参数渲染成下拉（候选值取 `GET {V1}/data-task/detail/{id}` 的 `enumValues`），运行时绑定判据仍是 `DataTaskParamBinder`。配置当前只认 `distinct_sql_<参数名>`（单条 SELECT、无占位符/分号）与 `refresh_cron`（秒必须为 0、分必须是单个固定数字，最低每小时一次；`@daily` 等宏可用），未知键在保存时报错；解析/校验判据只有 core 的 `DataTaskEnumConfig` 一份。无自定义 SQL 时由内置 SQL provider 取定义 SQL 第一个 `FROM` 的表、参数名作列，`SELECT DISTINCT … LIMIT 32`，ODPS 再追加 `dt = (SELECT MAX(dt) FROM <表>)`；表名解析不出即要求写 `distinct_sql_*`。取值来源只经 SPI `com.cs.common.datatask.DataTaskEnumValueProvider`（Spring Bean / `META-INF/services` 发现，非默认 provider 的 `supports` 命中即优先）——后续远程元数据获取只加 provider，别在服务/调度/前端里另写一套取数逻辑；内置 `JdbcDataTaskEnumValueProvider` 的借连接与查询超时（默认 120s）也归它。刷新入口 `POST {V1}/data-task/enum/refresh` 标注 `@RequireAdmin`（读业务数据源，刻意不进矩阵，见「四、端点防护」）；**带枚举内容的保存（`isEnum` 参数或非空 `enumConfig`）同样是管理员专属**——`DataTaskController` 的 create/update 按 `DataTaskEnumConfig.carriesEnumContent` 命中即 `checkAdminCurrent()`（403），否则持 C/U 的 USER 可借 `refresh_cron` 让 manager 调度器代为执行业务库查询、再经 detail 读回结果；同一 `sourceKey`（数据源 + SQL 写出的 schema/table）每分钟一次（429），失败也计时。`refresh_cron` 由 manager 独有的 `DataTaskEnumRefreshScheduler` 每分钟判定、投给**单线程** executor 逐条执行（executor/gateway 不扫 `com.cs.manager`），单参数失败只 WARN；编辑已有配置时刷新成功即落库，新建页随保存落库。

## 其他约束

- PostgreSQL 的 `update_time` 自 V1_11_0 起由触发器 `datapoly_touch_update_time` 刷新（挂在 13 张有更新路径的表上）：行内容确有变化才刷新、UPDATE 自己给 `update_time` 赋值时以显式值为准，与 MySQL 的 `ON UPDATE CURRENT_TIMESTAMP` 同义；新表带 `update_time` 就挂同一个触发器。Liquibase 迁移里引用自增主键不要写死 id（PG 序列不回滚，重试后会变），写 `INSERT ... SELECT id FROM … WHERE name = …`；已执行过的 changeSet 不能改（校验和）；PL/pgSQL 迁移在 changeSet 上标 `splitStatements: false` 整文件执行。

- `ApiAssignmentEntity` / `DataTaskDefEntity` 的更新是**整行替换**：`description`、`cache_key_expr`、`sink_config`、`enum_config` 标了 `updateStrategy = ALWAYS`（请求里为 null 即清空）。调 `updateById` 的路径必须回传完整行——编辑页如此；MCP 管理工具/扩展若只传部分字段，会把没传的可空列清空。

- 模板表达式（`${}`/OGNL）里属性**只能按字面量名读取**（`x.name`、`x['name']`、`x[0]`）；`x[someVar]`、`x['a'+'bs']` 这类非常量属性名在保存时即以安全限制拒绝（封堵 `x['cla'+'ss']` 绕过 class/classLoader 黑名单），误伤 `map[key]` 写法属已知取舍（下版本做白名单式 MemberAccess）。字面量里的 `</` 要写成 `&lt;/`，否则按拼错的闭合标签报错（提示语已说明）。

- Redis 缓存后端的值经 `RedisCodec`（Java 序列化 + 类白名单）存取，与 Hazelcast 后端一样保留 Timestamp/BigDecimal/Long 等类型；旧版的 hutool JSON 条目读为未命中并清除；连接池 `max-wait` 缺省 2s，`connect-timeout` 未配置时跟随 `timeout`。

- 告警：失败告警按接口路径节流（同一路径 60s 窗口内只发一条，窗口内被抑制的不补发，每个 executor 各自计数）；webhook 地址在**连接层**再判一次——`AlarmHttpRequestFactory.forWebhook()` 的 DNS 解析把主机名解析出的每个地址过 `AlarmEndpointGuard.isAddressAllowed`，解析到回环/私网/链路本地（DNS rebinding、云 metadata 域名）直接拒绝；NodeService 的探测与脚本 `http` 模块用不带该判定的普通构造器。详情接口对非管理员把 endpoint 的 query 脱敏（`AlarmEndpointGuard.maskQuery`），回写的值等于已存地址的脱敏形式时沿用已存地址，其它脱敏值一律拒绝。

- 访问记录的日清理是分批删除（`AccessRecordMapper.deleteHistoryBatch`：MySQL `DELETE … LIMIT`，PG 按 id 子查询），批大小 `access.log.clean.batch-size`（缺省 5000），直到一批不满即停；别改回单条无界 DELETE。

- 接口响应的 BigDecimal：未配置数值格式时**保留数据库原精度**，只有显式配置整数 scale 才截断（向下）；返回的小数位数会随数据变化。

- 数据源凭据加密失败即拒绝保存（`DataSourceUtils.encrypt` 抛错，不再吞掉后落明文）；解密仍容忍失败（兼容开关打开前的明文行）。

- 需要请求体的认证算法（`requiresRequestBody()`）与 multipart 上传不兼容，`AuthenticationFilter` 对该组合直接 400，不再静默丢 parts。

- 对外网关/Manager 地址的判据只有 manager 的 `ServiceUrlResolver` 一份，优先级 = 系统参数 `gatewayUrl`/`managerUrl`（**V1_6_0** 迁移种子进 `DATAPOLY_SYSTEM_PARAM`，空 = 未设置；管理页「系统设置-对外地址」即 `GET/POST {V1}/node/url-config`，空值 = 清空恢复回退、省略某个参数 = 该项不动（部分更新，两个都缺省则什么都不做）、写入只收 `http(s)://` 开头且无空白的绝对地址，两个值全部校验通过才落库）> 环境变量 `DATAPOLY_GATEWAY_URL`/`DATAPOLY_MANAGER_URL`（沿用旧语义：服务实例已注册才生效）> Nacos 发现注册地址（页面原先看到的 `http://<注册IP>:8091` 即它）。库里被通用 `/param/value/update` 写进非法值时读取端当未设置并 WARN，不会漏进前端展示；设置改动每请求查库、即时生效、无需重启。`/node/gateway`、`/node/prefix`（接口文档入口与在线接口调用前缀）与 MCP 地址展示（`McpManageService`）都取这一份，勿在别处另写地址推导。

- 宿主扩展 jar 经根目录 `lib-extra/` 投放点进入发行版 `lib/common/`（`package.xml` 打包该目录 `*.jar`；目录只占位入库，jar 永不入库）。扩展为独立 git 仓库（内部 GitLab，front+backend 一体）：`build-extension.sh` 不做任何 git 拉取，扩展仓库由使用者自行克隆/更新到 `datapoly-extension/`（仍被 .gitignore 排除），目录已存在则按本地工作区构建（宿主机 JDK 25 优先、低于 25 不可用）；`build.sh`/`docker-maven-build.sh` 会先调用该脚本，目录不存在时无操作（纯开源构建零影响）；根 `Dockerfile` 的 `extension` 阶段在镜像内对上下文里的 `datapoly-extension/` 跑同一份脚本（temurin 25），发行包的 `lib-extra/` 以该阶段产物为准。本地环境变量注入（env.sh）与防误提交钩子集中在被忽略的 `dev-local/`。

- 一次性 token 在校验时即消费（含查库兜底路径；2026-09 修复兜底不消费导致的重放）；并发首用竞态下多 executor 仍可能各放行一次（无分布式锁，已知限制）。

- 模板 SQL 的**书写**对 XML 无色：比较符与 `&` 直接写（`amount <= 100`、`dt >= #{dt}`、`status <> 1`、`name like 'A&B%'`），不要求 `&lt;`/`&gt;`/CDATA——用户 SQL 唯一进 XML 的地方是 `datapoly-template` 的 `XmlSqlTemplate.parseXml`（`"<script>" + SqlXmlTexts.toXmlSafe(sql) + "</script>"`，一处收口即覆盖接口配置与导出配置的 parse/保存校验/debug/preview/执行和 Groovy `db` 模块），判据只有 `SqlXmlTexts` 一份，**别在别处再写一套"要不要转义"**：只有动态标签算标记，标签名单的唯一来源是 `XmlScriptBuilder.DYNAMIC_TAGS`（trim/where/set/foreach/if/choose/when/otherwise/bind，区分大小写、必须成对），正文**与标签属性**里 XML 不接受的裸 `<`、裸 `&`（以及字符数据里的 `]]>`）被透明转义——解析器解码回原字符，故下发执行、落库与编辑器回显都是书写者写的样子（保存不改写文本），CDATA/注释/既有实体原样保留、存量转义定义照常可用；标签名写错或大小写不符（`</iff>`、`<IF>`）在解析时**指名报错**，未知的开标签（`a<b`、`<iff …>`）按普通文本处理（`a<b` 必须能写，故不报错，唯一的例外是字符串字面量里真出现标签名，`'<if>'` 要写 `'&lt;if>'`）。解析失败的报错面也是这同一条链：manager 的 `ExceptionController` 把 `BuilderException` 映射成 `ERROR_INVALID_ARGUMENT` 并把原因写进消息（编辑器「入参解析/调试」与 `/data-task/parse` 过去兜底成 internal error、什么都看不到），文案键只有一份 `sql.template.invalid`（三份 i18n）——保存路径（`DataTaskService.validate`）也用它。
