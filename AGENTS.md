# AGENTS.md — DataPoly 开发与部署安全约定

> 安全弱点上报见 SECURITY.md；内部评审细节不入库。机制解释、实现细节与变更背景见 docs/{zh,en}/agents-notes.md，改到对应模块前按需读。**全文不超过 8,192 字符（`wc -m`）**：新增规则时先把等量细则挪到 agents-notes.md。

Maven 多模块，MITNC-1.1。本机与 CI 统一 JDK 25。测试全部集中在 datapoly-test（JUnit 4，勿引 junit-jupiter），其余模块不含 src/test；CI 经 `mvn test -pl datapoly-test -am` 运行，`MetaStore*Test`（Testcontainers 起 MySQL/PG）随之运行——**种子数据必须能在全新库上自洽消费**。测试代码本身受 `TestSuiteContractTest` 的 AIR 契约约束：不打印、不 `@Ignore`、不固定顺序、不 ≥1s 固定 sleep，JVM 级状态配 `Restore*` 规则。
- lombok 1.18.48、groovy 4.0.33（org.apache.groovy）为钉版勿回退；注解处理器依赖必须走 `annotationProcessorPaths`。
- 三服务经 Eureka 互联：manager（8090，Liquibase 唯一迁移执行方）、executor（8092）、gateway（8091 唯一对外入口）。actuator 只暴露 health,info,metrics 且只在**管理端口**（env `DATAPOLY_MANAGEMENT_PORT`，端口见 build-deploy.md）；服务端口无 `/actuator/**`。管理端口无鉴权、仅内网：不发布、不经网关/ingress、不进 `EXPOSE`。
- 前端 datapoly-manager-ui 非 Maven：manager resources 下的 `index.html` 与 `static/` 是构建产物**不入库**，由 `build-ui.sh` 生成；`build.sh`/`docker-maven-build.sh` 已前置 `build-extension.sh` 与该步骤，纯 `mvn package` 的 jar 不含 UI。`build-ui.sh debug` 只限本机联调、勿随发行版发布。
- 许可头：新改文件只写 MITNC-1.1 两行许可头，勿写个人 Copyright 头；vendored 文件（如 io.modelcontextprotocol.*）保留原版权声明。

## 常用命令

Boot 3.5.x/Cloud 2025.0.x（jakarta）；执行引擎三选一 SQL/SCRIPT/GRAPHQL。API 注解用 springdoc/swagger v3，勿引入 springfox。改动前按需读 docs/{zh,en}/ 下 overview.md、usage.md、build-deploy.md、data-task.md。

- 全量测试（CI 同款）：`mvn test -pl datapoly-test -am`
- 发行构建：`./build.sh`；容器内构建：`./docker-maven-build.sh`
- 构建镜像：`sh build-docker/build_and_push_image.sh`（`IMAGE_NAMESPACE`/`PUSH_IMAGES=1` 可覆盖）；本地 compose 覆盖写进被忽略的 `build-docker/install/docker-compose.override.yaml`，勿提交。

## 一、网络分段（必须遵守）

- 仅 gateway 对外发布端口；manager 与 executor 除 Eureka 外无 HTTP 直连，新增直连须同步更新白名单与本文件。
- manager 内置两个 MCP Server（令牌鉴权，`/mcp/**` 豁免会话拦截器）：数据 MCP `/mcp`·`/mcp/sse`（任意 MCP 令牌）；管理 MCP `/mcp/admin`·`/mcp/admin/sse`（仅 `mcp_client.manage_flag=1` 令牌，工具见 `McpAdminTools`）。Streamable 端点唯一实现 `WebMvcStreamHttpServerProvider`；`/mcp/sse` 为已弃用的旧传输，仅存量客户端保留。非业务异常只回 `exception.ERROR_INTERNAL_ERROR`。manage 令牌等同管理员，创建/授予须走已认证会话。
- executor `GatewaySourceFilter`（`/*`）：`trusted-cidrs` 仅 IPv4 CIDR；`auth-token` 设置后必须带头 `X-DATAPOLY-Gateway-Token`；gateway 未设 token 时注入哨兵 `UNSET`，勿改回空默认（SCG 启动会失败）。
- **失败锁定键的客户端地址（唯一一处采信转发头的地方）**：gateway 的 `ClientAddressFilter` 对每个转发请求**覆盖写入** `X-DATAPOLY-Client-IP`；仅当对端在可信代理网段内且该头是单个合法 IP 时才采信，否则恒用 `getRemoteAddr()`。executor 的 `/token/generate` 复用 `trusted-cidrs`，manager 的登录/改口令用 `datapoly.security.trusted-proxy-cidrs`。判据只有 common 的 `ClientAddressResolver` 一份；只用于限流/锁定键，**不参与访问控制**。
- **请求链路 ID（只做日志关联，不参与任何判定）**：每个请求带 `X-DATAPOLY-Trace-Id`，gateway 的 `ClientAddressFilter` 在入口定下（合法则沿用、否则生成 UUID；非法值绝不进日志），manager/executor 经 `TraceIdFilter` 放进 MDC `traceId`。判据只有 common 的 `TraceIdUtils` 一份。
- 访问控制（来源过滤、防火墙）的来源判定只用 `getRemoteAddr()`，勿信任何转发头；唯一例外是上一条的锁定键地址。访问记录的 `ip_addr` 取 XFF 首段只作审计展示。

## 二、脚本沙箱

Groovy 沙箱默认启用但不是 JVM 隔离：勿把脚本编写权开放给不可信用户，编译期白名单与运行时守卫双层拦截勿削弱。脚本编译只经 ScriptCompiler（调试用 `compile(text,true)`）、产物只经 ScriptClassCache。

## 三、凭据外部化

真实值一律环境变量注入，禁止写回仓库 yaml：`DATAPOLY_ADMIN_PASSWORD`、`DATAPOLY_REDIS_PASSWORD`、`DATAPOLY_DS_AES_KEY`、`DATAPOLY_CORS_ALLOWED_ORIGINS`、compose 的 `MYSQL_ROOT_PASSWORD`/`MYSQL_PASSWORD`。演示凭据 admin/DataPoly@123456、test/test 正式部署必须修改。CORS 缺省关闭；`DATAPOLY_TRUSTED_PROXY_CIDRS` 声明 manager 锁定键的可信代理网段。Linux 启动器只导出 config.ini 里白名单内的键，凭据类变量必须由 shell 环境注入、不读 config.ini。飞书凭证 `DATAPOLY_FEISHU_APP_ID`/`DATAPOLY_FEISHU_APP_SECRET` 同样只从环境变量注入。

## 四、端点防护

`/token/generate` 与 `/user/login`：按 clientId/IP 限流（缺省 10 次/分；网关对 `/token/generate` 按 IP 的外层缺省 20）+ 连续失败锁定，内存实现重启清零。secret/token 比较一律 `MessageDigest.isEqual`；错误响应只回通用错误码，堆栈只进日志与 access_record。

- 终端调用方的 `apiPageSize` 上限与控制台一致（1000，`PageSizeUtils.getSizeFromParams` 静默钳制）；管理端「取全量」一律走 `src/utils/pagedFetch.js`，不要再发 `size=2147483647`。
- 登录会话**落库**在 `DATAPOLY_LOGIN_TOKEN`，判据只有 core 的 `LoginSessionService` 一份：绝对过期、不随使用延长，TTL 缺省 7 天，manager 重启不踢人。**删行即失效**：`/user/logout`、自己改口令（保留当前会话）、`DATAPOLY_ADMIN_PASSWORD` 改了 admin 口令（全踢）。`CacheUtils` 只是读缓存，勿按 token 往里存业务对象；账号行**每请求回查**。
- manager 认证/授权由 **Spring Security 完整接管**：`SecurityConfiguration`（com.cs.manager.config）是**豁免清单的唯一来源**——`/user/login`、`/mcp/**`、静态资源、swagger、`/actuator/**`、`/eureka/**`、`/error` 与 `/error/**`、health；链的 permitAll 与 `TokenAuthenticationFilter` 的跳过列表共用这一份。CORS 缺省**关闭**（跨域一律 403），需要跨域必须显式配置 `DATAPOLY_CORS_ALLOWED_ORIGINS`。过滤链、CORS 与 advisor 由 `SecurityFilterChainTest` 回归。
- 权限矩阵（模块×操作，直接挂用户）：表 `DATAPOLY_USER_PERMISSION`（`actions` 为 R/C/U/D/X 逗号集）。保存语义：**未出现在请求里的模块回到默认只读；出现但 `actions` 为空的行是显式「连读也收回」**。**判据只有 `PermissionService` 一份**：ADMIN 全通过不读表；USER 无配置行=默认只读 R，有行=按行精确生效。端点标注用 `@RequirePermission(module, action)`（发布/下线/恢复归 U，调试/预览/执行/parse 归 X）或 `@RequireAdmin`（用户管理、权限配置、敏感明文、MCP 工具新增/修改、带枚举内容的数据任务保存与枚举刷新——**刻意不进矩阵**）；**新增端点必须标注或显式进 allowlist，否则 `ControllerPermissionContractTest` 红**。用户管理不能改自己的角色/锁定、不能降级或锁**最后一个可用 ADMIN**、重置口令即 `revokeAll` 全踢。
- 发行分拣（dist package.xml）：`spring-boot-starter-security` 与 `spring-security-*` 只进 **lib/manager**——lib/common、lib/webmvc 被 executor/gateway 共享，security 自动配置会把它们锁死；lib/common 里的 `spring-security-crypto` 是 eureka-client 的传递依赖，无害勿误修。
- 应用客户端认证算法**按客户端**选择：`DATAPOLY_APP_CLIENT.auth_type`（默认 `token`）。扩展实现 SPI `ClientAuthenticator`；**注册表只有 `com.cs.core.auth.ClientAuthenticators` 一份**：executor 的 `AuthenticationFilter` 按凭证形状选实现并强制与客户端行声明的类型匹配——无实现/多实现/类型不符一律 401，非 `token` 客户端禁止调用 `/token/generate`。**客户端到期由该 filter 统一判定**（`ClientAccount.isExpired`），扩展实现不自行判断。

## 五、其他约束

- 新增 JDBC 代码资源必须 try-with-resources；firewall 规则行被删时网关按"全拒绝"处理（fail-closed）。
- PostgreSQL 的 `update_time` 由触发器 `datapoly_touch_update_time` 刷新；新表带 `update_time` 就挂同一个触发器。Liquibase：引用自增主键不要写死 id，写 `INSERT ... SELECT id FROM … WHERE name = …`；已执行过的 changeSet 不能改；PL/pgSQL 迁移标 `splitStatements: false`。
- `ApiAssignmentEntity` / `DataTaskDefEntity` 的更新是**整行替换**（可空列为 `updateStrategy = ALWAYS`，请求里为 null 即清空）：调 `updateById` 必须回传完整行。
- 模板表达式（`${}`/OGNL）里属性**只能按字面量名读取**（`x.name`、`x['name']`、`x[0]`），`x[someVar]`、`x['a'+'bs']` 这类非常量属性名在保存时即拒绝，误伤 `map[key]` 属已知取舍；字面量里的 `</` 要写成 `&lt;/`。
- 模板 SQL 的**书写**对 XML 无色：比较符与 `&` 直接写（`amount <= 100`），不要求 `&lt;`/CDATA。用户 SQL 唯一进 XML 的地方是 `XmlSqlTemplate.parseXml`，转义判据只有 `SqlXmlTexts` 一份，**别在别处再写一套**；动态标签名单唯一来源是 `XmlScriptBuilder.DYNAMIC_TAGS`。
- Redis 缓存后端的值经 `RedisCodec`（Java 序列化 + 类白名单）存取，保留 Timestamp/BigDecimal/Long 等类型；连接池 `max-wait` 缺省 2s，`connect-timeout` 未配置时跟随 `timeout`。
- 告警：失败告警按接口路径节流（同路径 60s 内只发一条）；webhook 在**连接层**再判一次——`AlarmHttpRequestFactory.forWebhook()` 把 DNS 解析出的每个地址过 `AlarmEndpointGuard`，回环/私网/链路本地直接拒绝。详情接口对非管理员脱敏 query（`maskQuery`），回写脱敏值只在等于已存地址的脱敏形式时沿用已存地址。
- 访问记录的日清理是分批删除（`AccessRecordMapper.deleteHistoryBatch`，批大小 `access.log.clean.batch-size`）；别改回单条无界 DELETE。
- 数据源凭据加密失败即拒绝保存（`DataSourceUtils.encrypt` 抛错）；解密仍容忍失败（兼容明文行）。
- 接口调试恒把 SQL 与参数明文写进 manager 日志（不读 `print-sql-log`），日志按敏感数据对待。
- 需要请求体的认证算法（`requiresRequestBody()`）与 multipart 上传不兼容，`AuthenticationFilter` 对该组合直接 400。
- 宿主扩展：顶层 `datapoly-extension/`（独立 git 仓库，被 .gitignore 排除）下 `backend/` 放 Maven 扩展模块（`build-extension.sh` 宿主机 JDK 25 构建后投放 `lib-extra/`，jar 不入库）、`front/` 放扩展 UI。API 扩展点 `ApiAssignmentPostProcessor` 须同步执行且保持轻量。
- 用户角色见 `DATAPOLY_SYSTEM_USER.user_role`（`ADMIN`/`USER`，新行默认 `USER`）；角色判定只认**数据库行**，前端传的任何值不作数。`datapoly-manager-ui/src/utils/permissions.js` 是前端**唯一**判据；后端 `@RequireAdmin` 的入口同时要求 `$isAdmin()`——勿在页面里散写角色字符串比较。
- 对外网关/Manager 地址的判据只有 manager 的 `ServiceUrlResolver` 一份：系统参数 `gatewayUrl`/`managerUrl`（`GET/POST {V1}/node/url-config`）> 环境变量 `DATAPOLY_GATEWAY_URL`/`DATAPOLY_MANAGER_URL` > Nacos 注册地址。`/node/gateway`、`/node/prefix` 与 MCP 地址展示都取这一份。
- 前端：登录态存 localStorage，键与清空范围只在 `src/utils/authStorage.js`；错误弹窗去重**只由 `src/utils/popupGate.js` 决定**（仅登录页豁免），勿在页面里另写一套；前端扩展目录 `datapoly-extension/front` 经 webpack `@extension` 别名编译期装配，五处钩子（build/webpack.base.conf.js、src/extension-stub、src/router、src/main.js、src/views/login/index.vue 的 loginExtras 挂载点）勿移除或改名。
- DataTask（详见 docs/*/data-task.md）：投递 Sink 内置零实现，外部经 SPI `DataTaskSink`（Spring Bean 或 SPI 注册）；**预览只读**（`DataTaskPreviewGuard` 只放行单条 SELECT/WITH）；参数声明不允许「OBJECT + 数组」。导出参数枚举：`params[].isEnum` 标记，判据只有 core 的 `DataTaskEnumConfig` 一份；取值只经 SPI `DataTaskEnumValueProvider`，非默认 provider **恰好一个**命中才解析；枚举刷新入口 `POST {V1}/data-task/enum/refresh` 与带枚举内容的保存**都是管理员专属**。
