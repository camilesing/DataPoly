# 使用教程

语言: [简体中文](usage.md) [English](../en/usage.md)

内置管理页面提供了完整的向导式流程（数据源配置 → 接口定义 → 发布上线），相关文档正在编写中。

> 图文教程素材已就位于 `docs/images/zh_CN/`，待整理为正式教程。
---

## GraphQL 接口（GRAPHQL 引擎）

面向希望获得**类型化出入参与按需选字段**能力、又不想写脚本的场景：在接口编辑页把执行引擎切到
**GraphQL接口**，用一份 SDL 文档定义接口，`type Query`（及可选 `type Mutation`）的每个根字段通过
内置指令 `@sql` 挂 SQL 模板，schema 在运行时装配（不生成物理类），发布后调用方按 GraphQL 规范查询。

```graphql
type Query {
  users(id: Long, nameLike: String): [User]
    @sql(sql: """SELECT id, name, age, birthday FROM t_user WHERE 1=1
      <if test="id != null"> AND id = #{id}</if>
      <if test="nameLike != null and nameLike != ''"> AND name LIKE CONCAT('%', #{nameLike}, '%')</if>""")
}
type Mutation {
  addUser(name: String): String
    @sql(sql: """INSERT INTO t_user(name) VALUES (#{name})""")
}
type User { id: Long  name: String  age: Int  birthday: Date }
```

**规则与约定**

- 一个 GraphQL 接口 = **恰好一份 SDL 文档**（单条模板），保存时校验语法、`Query` 存在、根字段必须带
  `@sql`；接口方法固定为 **POST**；入参固定为 `query`（GraphQL 查询语句，必填）与 `variables`
  （变量对象，选填），保存时自动生成，无需手工配置。
- `@sql` 内的 SQL 与 SQL 引擎同构：`#{}` 走预编译参数绑定、`<if>/<where>/<foreach>` 等动态标签可用；
  字段参数与 `variables` 合并后注入模板；`${}` 字面量替换需在「接口配置」中开启「允许 ${} 替换」（默认关闭），
  open=true 公开接口仍强制禁 `${}`。
- 标量：内置 `Long`、`Date`（yyyy-MM-dd）、`Time`（HH:mm:ss）、`DateTime`
  （ISO `yyyy-MM-dd'T'HH:mm:ss`），其余为 GraphQL 标准标量；同名声明以用户文档为准。
- 输出类型字段名需与 SQL 列名（按命名策略转换后）一致；调用方选择的字段集自动裁剪输出。
- 分页沿用 `apiPageNum`/`apiPageSize` 约定：放入 `variables` 即生效（与查询语句中是否声明无关）。`apiPageSize` 上限 1000（超出按 1000 处理，`total` 不变），与管理端列表一致。
- 响应为 GraphQL 规范的 `{data, errors}`：字段级 SQL 失败进入 `errors` 而非断言为请求失败；
  建议接口的响应格式选"仅返回 data"以输出纯 GraphQL JSON（系统格式会再包一层
  `{"code":200,"message":"success","data":{...}}`）。
- SQL 文本是 XML 片段：标签外的 `<`、`&` 需转义（与 SQL 引擎一致）。

**执行配置（executor 侧，`datapoly.executor.graphql.*`）**

| 配置键 | 默认 | 说明 |
| --- | --- | --- |
| `timeout-seconds` | 60 | 单次查询整体执行超时 |
| `max-depth` | 10 | 查询选择集最大深度 |
| `introspection-enabled` | true | 是否允许内省（`__schema`/`__type`） |

**当前限制（v1）**：不支持嵌套/关联字段（如 `user.orders` 的父子传参）；无跨字段事务（每个根字段
独立连接执行）；不做 selection set 列裁剪下推。复杂逻辑请继续使用 SCRIPT（Groovy）引擎。

---


## 异步数据任务（DataTask）

把"一段配置好的 SQL 查询 + 出参格式调整"作为**异步作业**运行：提交后由 executor 后台 worker 认领执行，
查询结果按声明好的列改名/列顺序/命名策略/类型格式化整形后，交给**由扩展方实现的投递组件**处理——例如转存为
xlsx 并上传对象存储、写入消息队列等。框架只负责定义、调度、进度与状态机；**仓库内置零个投递实现**，
任何具体目的地都通过下文的 SPI 以扩展方式接入。前端拿到 `jobId` 后轮询执行记录接口即可获得完成状态与产物地址。

> 完整教程（前置条件、curl 端到端示例、sink 编写与注册、故障排查）见 [data-task.md](data-task.md)，本章为速查。

> 完成后的推送式通知（WebSocket/SSE/Webhook）可在宿主应用监听 Spring 事件 `com.cs.core.datatask.DataTaskEvent`
> 自行实现；默认交互方式为轮询。

### 概念

| 概念 | 说明 |
| --- | --- |
| 任务定义 definition | 一条 SQL（支持 MyBatis 动态标签与 `#{}` 占位）、入参声明（`ItemParam`，与 API 配置同一套模型）、出参调整规则（命名策略/列别名/列顺序/类型格式化/是否字符串单元格）、投递目标（`sinkType` + 私有配置 `sinkConfig`）|
| 执行记录 job | 提交一次产生一行；提交时对定义内容做**快照**，之后编辑/删除定义不影响已在排队的任务；包含状态、行数、取消标记、产物地址等 |
| worker | executor 进程内可开关的后台角色：事务内把 PENDING 记录条件翻转为 RUNNING（只认领翻转成功的行，不依赖 `FOR UPDATE SKIP LOCKED`），执行期间周期刷新行数、由后台任务续租并对阻塞中的语句发起取消；worker 失联后其 RUNNING 任务由 reaper 按 `lease_expire_at` 记为 FAILED |
| 投递实现 sink | 外部扩展实现 `com.cs.common.datatask.DataTaskSink`，以 Spring Bean 或 `META-INF/services` 注册，任务定义按 `sinkType` 选择 |

状态机：`PENDING → RUNNING → SUCCESS | FAILED | CANCELED`。排队中的任务可直接取消（由 manager 发布 `CANCELED` 事件）；
运行中的取消是协作式的（worker 在进度心跳点识别 `cancel_requested` 后中止投递会话并记 CANCELED；阻塞在 `execute()`/`next()` 里的语句由后台续租任务直接 `Statement.cancel()`，间隔 `lease-seconds/3`，驱动不支持时退回批次边界）。

### REST 接口

前缀 `/datapoly/manager/api/v1/data-task`，经 gateway 访问，走统一登录态鉴权：

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/parse?sql=...` | 解析 SQL 入参列表（复用 API 配置同款能力）|
| POST | `/create` `/update` | 定义 CRUD |
| GET | `/detail/{id}` · DELETE `/delete/{id}` | |
| POST | `/list` | 定义分页搜索（`page/size/searchText`；省略 `page/size` 且未带 `enabled` 时默认 `{1, 1000}`）|
| POST | `/preview` | **试运行**：同步执行并返回整形后的列名与前 N 行（默认 50、上限 200），不创建任务、不触碰投递组件；**只读**——仅接受单条 `SELECT`/`WITH` 查询，写语句与多语句文本直接拒绝 |
| POST | `/submit` | `{defId, params}` → `jobId`；入参缺省校验、类型转换与 API 配置一致 |
| GET | `/job/{id}` | 执行记录详情（前端轮询此接口拿状态与 `artifactUri`）|
| POST | `/jobs/search` | `{defId?, status?, page/size}` 分页：省略 `page/size` 默认 `{1, 1000}`、`size` 上限 1000，`total` 为真实总数；需要全部记录须按页循环 |
| POST | `/job/{id}/cancel` | 取消 |

典型时序：

```text
前端                    manager                     executor worker
 │ POST /submit ───────▶ 校验+参数绑定+快照 ──▶ DATAPOLY_DATA_TASK_JOB(PENDING)
 │ ◀── jobId ───────────                              │
 │                          ▶ … 事务内条件翻转 PENDING→RUNNING（只认领翻转成功的行）
 │                                          渲染 SqlMeta → 流式读取 → 列整形 → sink 会话批量投递
 │                                          （心跳刷新 total_rows/lease）
 │ GET /job/{id} ───────▶ SUCCESS(+artifactUri) ◀──── sink.complete() 回传产物描述
```

### Worker 配置（executor 侧，`datapoly.data-task.*`）

| 键 | 默认 | 说明 |
| --- | --- | --- |
| `enabled` | `true`(executor) | 关闭后该节点不认领任务，仅剩 API 数据面 |
| `workers` | `2` | 单节点并发任务上限（专用有界线程池，长查询不会饿死其他 @Scheduled 任务）|
| `poll-interval-ms` / `reap-interval-ms` | 5000 / 30000 | 认领轮询 / 失联回收周期 |
| `lease-seconds` | 600 | 运行租约时长，随心跳续期 |
| `flush-interval-ms` | 5000 | 进度/取消检测/心跳的最小间隔 |
| `fetch-size` | 1000 | 非 MySQL 方言的 JDBC fetchSize（MySQL 自动用流式 `Integer.MIN_VALUE`）|
| `query-timeout-seconds` | 1800 | 语句级超时兜底 |
| `max-rows-default` | 1000000 | 定义未显式设置 `maxRows` 时生效的全局上限 |

### 扩展一个投递目的地（如“xlsx 转存 OSS”）

仓库不内置任何投递实现；在**executor 的 classpath**上放一个 jar，实现两个接口即可接入：

```java
public class ExcelOssSink implements com.cs.common.datatask.DataTaskSink {
    public String type() { return "excel-oss"; }                 // 任务定义里的 sinkType

    public SinkSession openSession(SinkRequest req) {
        // req.sinkConfig(): 定义里填写的私有配置 JSON（原样透传）
        // req.columns()/outputFormats()/submittedBy()：整形后的列头、类型格式与人
        return new ExcelOssSession(req);                          // 例如用 POI/EasyExcel 写工作簿，
    }                                                             // complete() 时上传 OSS 并返回下载地址
}
```

`SinkSession` 语义：`writeRows(Iterable<List<Object>>)` 按批次消费位置对应的单元格值（返回 false 可提前结束读取）；
`complete()` 收尾并返回 `SinkOutcome{artifactUri, info}`（原样写回执行记录）；异常路径引擎会调用 `abort(cause)`
清理资源。注册二选一：宿主 Spring Bean，或新建
`META-INF/services/com.cs.common.datatask.DataTaskSink` 文件登记实现类（推荐，零 Spring 依赖）。

更细粒度的逐格加工（脱敏、单位换算等）可实现 `com.cs.common.datatask.CellDecorator` 注册为 Bean，作用于投影之后、投递之前。

安全须知：
- `sink_config` 在元库中是**明文**存储并原样透传，请让扩展引用服务端托管的凭据/环境变量，不要把 AccessKey 明文写进任务定义。
- 能创建任务定义的用户等同拥有目标数据源的任意查询能力，请结合平台账号管理控制授权范围。
- `${}` 原生替换默认禁止，仅在定义显式 `dollarAllowed=true` 时可用；请优先使用 `#{}` 参数化。
- 行数上限与语句超时兜底（见配置表）不建议移除；超大结果集建议在 SQL 侧做归档过滤。

## API 配置扩展点（postDebug / postUpdate）

管理端 API 配置的**调试执行**（`/assignment/debug`）与**配置更新**（`/assignment/update`）在动作完成后留有后置扩展点：
更新在 DAO 事务提交后、调试在得到终态结果（成功或失败均算完成）后，框架会依次调用所有已注册的处理器，并通过标准
Spring 事件广播对应上下文。二开方可以在不改仓库代码的前提下实现审计留痕、调试结果转存、外部系统同步等增强。

处理器实现 `com.cs.core.extension.ApiAssignmentPostProcessor`（datapoly-core，两个方法均为 default 空实现，按需覆写）：

```java
public class AuditPostProcessor implements com.cs.core.extension.ApiAssignmentPostProcessor {
    @Override
    public void postDebug(ApiDebugPostContext ctx) {
        // ctx.request()/success()/answer()/logs()/types()/errorMessage()/elapsedMs()
        // 成功与失败的调试终态都会回调，answer 为完整查询结果
    }

    @Override
    public void postUpdate(ApiUpdatePostContext ctx) {
        // ctx.request()：通过校验的更新请求；ctx.entity()：落库后的实体快照
    }
}
```

注册二选一：宿主 Spring Bean（多个 Bean 按 `@Order` 顺序执行），或新建
`META-INF/services/com.cs.core.extension.ApiAssignmentPostProcessor` 文件登记实现类（推荐，零 Spring 依赖）；
同一类两通道都注册时以 Spring Bean 为准，只触发一次。

也可以不实现接口，直接在宿主应用用 `@EventListener` 监听 Spring 事件
`com.cs.core.extension.ApiAssignmentDebugEvent` / `ApiAssignmentUpdateEvent`（`getContext()` 取上下文）。

语义与边界：
- 钩子在 manager 请求线程**同步**执行，请保持轻量，耗时操作建议自行转异步。
- 单个处理器抛异常只记 warn 日志，不影响管理接口响应、其余处理器与事件发布；更新在钩子触发前已提交，扩展失败不会回滚业务更新。
- 调试上下文携带完整查询结果与执行日志，扩展 jar 属宿主信任域（与 DataTaskSink 同一信任模型），请勿转发到不受信目的地。

## 应用客户端认证算法扩展点

应用客户端（管理页 `/#/setting/client`）的认证算法**按客户端**选择，存于
`DATAPOLY_APP_CLIENT.auth_type`：内置 `token`（在 `/token/generate` 用 `appKey`/`appSecret`
换取 Bearer Token）是默认值并保留给宿主实现；其他取值由扩展注册，新建客户端时在下拉中选择。
存量客户端升级后自动为 `token`，认证行为不变。

扩展实现 `com.cs.common.auth.ClientAuthenticator`（datapoly-common）：

```java
public class HmacSha256Authenticator implements ClientAuthenticator {
    public String type() { return "hmac-sha256"; }          // 落库值，不超过 64 字符
    public String displayName() { return "HMAC-SHA256"; }   // 下拉显示名
    public boolean requiresRequestBody() { return true; }   // 需要签名请求体时开启
    public boolean supports(ClientAuthenticationContext ctx) {
        // 只按凭证形状判断（如 X-App-Key/X-Signature/X-Timestamp 同时存在），必须廉价且不读 body
    }
    public String authenticate(ClientAuthenticationContext ctx) {
        // ctx.request()（body 可重放）、ctx.apiPath()、ctx.body()、ctx.client(appKey)
        // 校验失败抛 UnAuthorizedException
    }
}
```

注册二选一（也可并存）：

1. `META-INF/services/com.cs.common.auth.ClientAuthenticator`（推荐，零 Spring 耦合）；
2. Spring Bean（扩展 jar 内 Boot 自动配置，或宿主可扫描的 `@Bean`）。

匹配顺序统一按 `order()` 升序；同为 Spring Bean 且 `order()` 相同时沿用 `@Order`。

语义与边界：

- 请求形状无人认领、多个实现同时认领、客户端 `auth_type` 对应实现缺失、或实际使用的算法与
  客户端行声明不一致，一律 401（fail-closed）；
- `token` 类型保留，扩展不能覆盖；非 `token` 客户端不能调用 `/token/generate`；
- 客户端到期由 executor 的 `AuthenticationFilter` 对**所有算法**统一判定（`ClientAccount.isExpired`，
  与 token 令牌同一规则）：过了 `expire_at` 即 401，实现不必也不应自行判断；「一次性」到期靠内置
  token 的一次性令牌兑现，仅 `token` 算法可选——服务端拒绝该组合，页面切到其他算法时该选项置灰；
- 扩展 jar 经 `lib-extra/` 进入 `lib/common/`，manager（配置/校验）与 executor（执行）都会加载；
  网关默认透传自定义请求头，无需改动；
- 声明 `requiresRequestBody()=true` 后，框架按 `datapoly.auth.max-body-bytes`（默认 1 MiB）缓存并
  重放请求体，超限返回 400；`ClientAccount` 会向实现暴露 `appSecret`（签名校验所需），实现不得
  记录或外传；
- 客户端行在本机有 10s 元数据缓存（`datapoly.executor.metadata-cache.*`），删除/修改的生效窗口
  与 API 上线、授权分组一致。

## MCP 服务（数据工具 + 管理实体增删改查）

manager 内置**两个相互独立的 MCP Server**，均通过 `?token=` 查询参数或 `Authorization: Bearer <令牌>`
请求头鉴权（校验失败返回 401；令牌在管理页"MCP令牌"中创建，经
`/datapoly/manager/api/v1/mcp/client/endpoint` 可查询地址前缀）：

| 服务 | 端点（Streamable HTTP / SSE） | 令牌要求 | 用途 |
| --- | --- | --- | --- |
| 数据 MCP 服务 `datapoly-mcp-server` | `/mcp` · `/mcp/sse` | 任意 MCP 令牌 | 调用已注册的数据 API tools（查询业务数据）|
| 管理 MCP 服务 `datapoly-mcp-admin-server` | `/mcp/admin` · `/mcp/admin/sse` | **manage 权限**令牌 | 对 DataPoly 实体做增删改查与上下线运维 |

`/mcp` 与 `/mcp/admin` 是同一 URL 上的 **dual-era Streamable HTTP** 端点（无会话、不签发
`Mcp-Session-Id`，响应恒为 `application/json`）：

- **现代客户端（协议 `2026-07-28`）**：无 initialize 握手，`server/discover` 可选地发现版本与能力；
  每个请求在 `_meta["io.modelcontextprotocol/protocolVersion"]` 与 `MCP-Protocol-Version`、
  `Mcp-Method`（`tools/call` 另有 `Mcp-Name`）请求头中携带版本与方法，头与 body 不一致返回
  400 + `HeaderMismatch`；不支持的版本返回 400 + `UnsupportedProtocolVersionError`（`data.supported`
  列出可用版本），未知方法返回 404 + JSON-RPC `-32601`。
- **传统客户端（协议 `2025-03-26` ~ `2025-11-25`）**：`initialize` 握手按请求版本回显（未知版本按
  `2025-11-25` 应答）；notification 一律返回 202 无 body；方法级错误以 HTTP 200 + JSON-RPC error
  返回（未知工具 `-32602`、未知方法 `-32601`）。
- `/mcp/sse`、`/mcp/admin/sse` 为旧 HTTP+SSE 传输（协议 `2024-11-05`，官方已弃用），仅为存量客户端
  保留；新接入一律用上面的单端点。连接时令牌缺失或无效同样返回 401；会话建立后**每条消息都会重新校验
  打开该会话的令牌**——令牌被删除（管理端点还包括令牌失去 manage 权限）后，下一条消息即返回 401 并
  关闭会话，该流上不再下发任何数据。

### 管理 MCP 服务（Agent 运维 DataPoly）

管理服务把 manager 的实体管理 REST 能力包装为 `dp_{entity}_{action}` 命名的 tools，覆盖完整生命周期：
数据源（列表/详情/创建/更新/删除/连通性测试/schema/表/字段元信息）、模块、授权分组、
API 定义（列表/详情/创建/更新/删除/SQL占位符解析/发布/上线/下线/批量改组/版本查询/版本详情/回退）、
应用客户端（创建/删除/密钥/授权分组）、MCP 配置（数据工具注册表、MCP 令牌管理）。

创建 manage 令牌（等同管理员权限，谨慎授予）：

```bash
# 1. 登录取会话 token
curl -X POST http://<manager>:8090/datapoly/manager/api/v1/user/login \
  -H 'Content-Type: application/json' -d '{"username":"admin","password":"***"}'
# 2. 创建 manage 令牌并取明文
curl -X POST 'http://<manager>:8090/datapoly/manager/api/v1/mcp/client/create?name=agent-admin&manage=true' \
  -H 'Authorization: Bearer <会话token>'
curl 'http://<manager>:8090/datapoly/manager/api/v1/mcp/client/token/<id>' -H 'Authorization: Bearer <会话token>'
```

Agent 客户端接入（以 Claude Desktop / Cline 类客户端为例）：

```json
{
  "mcpServers": {
    "datapoly-admin": {
      "url": "http://<manager>:8090/mcp/admin?token=<manage令牌明文>"
    }
  }
}
```

SSE 客户端使用 `http://<manager>:8090/mcp/admin/sse?token=<manage令牌明文>`。
典型 Agent 工作流：`dp_datasource_types` → `dp_datasource_create/test` → `dp_api_parse_sql` →
`dp_api_create` → `dp_api_publish` → `dp_api_deploy`（上线后可用 `dp_mcp_tool_create` 把 API
注册进数据 MCP 服务供大模型调用）。
SCRIPT 引擎的接口在创建、更新、导入、发布时即编译脚本并过沙箱检查：`dp_api_create` /
`dp_api_update` / `dp_api_publish` 会以参数错误返回第一条错误的行号、列号与原因。
`dp_api_validate_script` 与 `POST {V1}/assignment/script/validate` 相同，只做这一检查、不保存，
返回 `ok` 与诊断列表，且不执行脚本。脚本函数（第三轮 C2）有五个管理工具：`dp_script_function_list`（分页/关键字）、`dp_script_function_get`（按 ID 取函数体与参数声明）、`dp_script_function_create` / `dp_script_function_update`（与页面同一套校验：名字、参数、函数体编译；创建后不可改名，审计列记 `mcp-admin`）、`dp_script_function_delete`（被接口脚本调用时先返回引用数 `{deleted:false, usages:N}` 不删，确认后带 `force=true` 再调）。脚本接口的模块参考、沙箱边界与错误读法见 [Groovy 脚本接口指南](script.md)。SCRIPT 引擎的接口可单独设置脚本超时秒数（「接口配置」页签，
1~86400；留空用全局 `DATAPOLY_SCRIPT_TIMEOUT_SECONDS`），落在新列
`DATAPOLY_API_ASSIGNMENT.script_timeout_seconds`（Liquibase `V1_13_0`，仅加列）。编译后的脚本类会缓存
（`DATAPOLY_SCRIPT_CACHE_SIZE`，缺省 256，0 关闭），脚本线程池由 `DATAPOLY_SCRIPT_POOL_CORE_SIZE` /
`DATAPOLY_SCRIPT_POOL_MAX_SIZE` / `DATAPOLY_SCRIPT_QUEUE_CAPACITY` 设定（缺省 CPU 数 / 2×CPU / 256）。
脚本以 UTF-8 字节计不能超过 `DATAPOLY_SCRIPT_MAX_LENGTH`（缺省 65,535，即 `sql_text` 列的宽度；超限的脚本在保存、
发布与校验时以参数错误拒绝，编辑器 lint 显示为一条诊断）。executor 的管理端口 `/actuator/metrics` 暴露
`datapoly.script.compile{result}` / `datapoly.script.execute` / `datapoly.script.rejected` / `datapoly.script.timeout`。

脚本模块面（`db` / `req` / `resp`）：`db` 新增 `selectValue` / `selectInt`（单行单列）、手动分页 `page(sql, bindings, page, size)`、
事务模板 `db.transaction { … }`、单表链式 DSL `db.table(name)`（表名与列名只接受普通标识符，值全走 `?` 绑定；
无条件的 `update` / `delete` 拒绝执行）与存储过程 `db.call(sql[, bindings][, options])`（OUT 参数经
`options.registerOut` 声明，`sqlType` 用 `java.sql.Types` 常量名；写法随驱动，不做方言翻译）。`req` 能读
请求头（`getHeader` / `getHeaderValues` / `hasHeader` / `getHeaderNames`；`Authorization` / `Cookie` / `X-DATAPOLY-*`
在拒绝名单里，`DATAPOLY_SCRIPT_REQ_BLOCKED_HEADERS` 可追加，名单不可探测）、原始请求体 `getBody()`、
方法 `getHttpMethod()`、Content-Type 与客户端地址 `getClientIp()`（只作展示/审计，不作访问控制）。
新模块 `resp` 让脚本决定自己的响应：`resp.exit(code, message[, data])` 以自定义业务码结束（HTTP 200，
不抛异常、不记 ERROR、不计失败告警；业务码建议从 4000 起）、`resp.text` / `resp.redirect` 写原始体或
重定向（不进响应缓存）、`resp.status` / `resp.header` 叠加状态码与响应头（脚本自设的非 2xx 不告警）。

**调试抽屉**：SCRIPT 引擎多一个「轨迹」页签——执行时每条语句的行号按顺序出现（连续同一行聚合为「第 N 行 ×M」），SQL / 输出 / log 夹在其中可筛选，点一条在编辑器里高亮该行，运行中可「停止」（脚本在下个循环处被中断）；事件不落服务端日志、不含脚本文本。抽屉记着这个接口最近 10 次调试（参数、耗时、成败与出错行，下拉可回填；按接口存在浏览器 localStorage，不是登录态、登出不清），参数表上方有「复制为 cURL」（网关前缀 + 方法 + 路径 + 声明的入参 JSON，应用令牌留占位符），Cmd/Ctrl-Enter 在抽屉打开时执行调试。编辑器补全：`db.` 模块方法、`import ` 白名单包与类、`Math.`/`BigDecimal.` 类成员、SQL 字符串里 `#{` 入参、裸词先提脚本局部变量再提模块与关键字；悬停在模块方法、`db.table` 链式方法、白名单类名上显示签名与说明。调试后多一个「响应」页签（显示脚本决定的类型 / 状态码 / 响应头 / 业务码 / 原始体前 4 KB）；
脚本运行时失败时编辑器把出错行标红（`errorLine`：脚本类或其闭包的首帧所在行，模块内失败落在调用行），
调试响应同时回放失败前的日志。**内容检索**：接口列表搜索区多了「按脚本/SQL 内容检索」输入与引擎下拉，
`POST {V1}/assignment/search-content {keyword, engine?}` 对 `sql_text` 做字面匹配（`%` / `_` 按字面），
命中列出接口与首处匹配行，点一条打开详情。详见 [Groovy 脚本接口指南](script.md)。

**脚本函数**（「接口」菜单下的「脚本函数」，`/interface/function`）：把常用的 Groovy 片段登记成带参数的共享函数，接口脚本经 `fn.name(…)` 调用（编辑器里 `fn.` 后补全函数与签名，悬停看说明，info 里的链接直接打开函数页）。列表页按名称搜索、分页；编辑页填名称（保存后不可改名——调用方按名字找它）、描述、返回类型（只作文档）、参数表（名称/类型/必填/默认值/备注），函数体用与接口脚本相同的 Groovy 编辑器；「调试」抽屉把函数体当脚本跑（声明参数即输入，可选一个数据源供 `db`），右侧「引用」面板列出调用了它的接口与首处匹配行，点一条跳过去；删除前弹窗点名引用数。权限走矩阵的 `SCRIPT_FUNCTION` 模块：USER 默认只读（能看、能补全、能查引用），新建/修改/删除要显式授予 C/U/D。**随接口导入导出**（第三轮 C1）：导出接口时，脚本（含后置脚本）里 `fn.xxx(` 调用到的函数随该接口一起进导出文件（`functions[]`，没调用则不带）；导入时先建文件里库里没有的函数（与页面同一套校验），**已存在的同名函数不覆盖**——内容相同视为已在，内容不同则跳过并在导入结果里点名；接口照常导入，脚本引用了既不在文件也不在库里的函数时同样导入并在结果里列为「缺失」。导入成功后的提示会汇总函数的新建/跳过/缺失。

**脚本模板**（「接口」菜单下的「脚本模板」，`/interface/template`，第三轮 D）：模板是一份完整的接口配方——引擎、主体（SQL / SDL / Groovy 体）、入参声明、后置脚本——用来「从模板开始」。内置模板随版本发行（分页查询、事务内多表写入、HTTP 聚合、脱敏后置脚本、文件上传入库），manager 每次启动按名刷新、**不可改不可删**，用「复制」做成自己的；自己的模板可新建/编辑/删除。新建接口页顶部有「从模板开始」下拉（按引擎筛选拉满引擎、主体、参数表与后置脚本，**不保存**）；SCRIPT 引擎的脚本页签多一栏「模板填充脚本」（编辑器非空时先确认）与「存为模板」（把当前引擎、主体、参数表与后置脚本带到模板页，起个名字保存）。权限随 `SCRIPT_FUNCTION`：R 能看与用，C 新建/复制，U/D 改删自己的。

**后置脚本**：SQL / GraphQL 接口的「接口配置」页签多一个「后置脚本」编辑器（仅这两个引擎显示；校验、补全、片段与脚本编辑器相同）：引擎出结果后运行，`result` 是引擎结果，返回非 null 值替换结果、不返回保持原结果，`resp.exit` 可做业务校验，响应缓存保存的是替换后的值；调试抽屉会一并运行它，失败落在后置脚本的行就标在它自己的编辑器里。语义与坑见脚本指南的「后置脚本」。

**参数校验**：参数表多了「校验正则」与「校验表达式」两列（第三轮 B）。正则是 Java 正则、全匹配，STRING 与 STRING 数组可用（数组逐元素）；表达式是 SpEL，`#value` 为转换后的参数值、须为 `true`，只对标量（数组行禁用），只做运算与比较（同缓存键表达式的只读上下文：不支持方法调用、`T()` 与 `new`，`T(`/`new ` 在保存时即拒）；两者各至多 2,000 字符。保存、更新、导入时检查声明本身（正则可编译、表达式可解析、默认值能通过自己的校验），不合法报参数错误并点名参数与原因；网关调用与调试抽屉对未通过校验的值回 400「参数校验未通过」并列出参数名（类型不符的 400 仍优先报类型）。声明随接口的 JSON 一起保存、导入导出与 MCP `dp_api_create/update` 自动携带。

**文件上传**：接口的 Content-Type 下拉多了 `multipart/form-data`（表单字段 + 文件）：字段照常进参数表，文件经 `req.getFile(name)` / `req.getFiles(name)` 读进内存（大小上限见脚本指南）。调试抽屉没有上传，验证经网关 curl：`curl -X POST "$GATEWAY/api/demo" -H "Authorization: Bearer <APP_TOKEN>" -F 'name=alice' -F 'f=@a.csv'`。

安全须知：
- manage 令牌等同管理员：可读写全部实体、读取 appSecret 与 MCP 令牌明文，请像保管管理员密码一样保管。
- `/mcp/**`（含 admin 端点）不走管理页会话鉴权，网络暴露面与既有数据 MCP 端点一致，仅靠令牌区分权限；
  生产环境建议仅经内网/网关侧到达 manager。
- **数据工具的新增与修改仅 ADMIN**（`POST /mcp/tool/create`、`/mcp/tool/update` 不进权限矩阵）：工具一经
  注册，**任意** MCP 令牌都能通过 `/mcp` 调用其背后的在线接口（绕过网关的客户端分组授权与接口 `open`
  标记），因此被授予"MCP 工具"模块 C/U 的 USER 也不能自助注册；工具列表与删除仍按权限矩阵（R/D）。
- 工具执行遇到服务端异常时，只向调用方返回通用的内部错误文案，异常细节仅记入 manager 服务端日志。


## 权限管控（角色 × 模块 × 操作）

v1.8.0 起 manager 引入 Spring Security 完整接管认证与授权，`user_role` 从"只写不读"变为真正的管控依据：

- **角色**：`ADMIN` 全通过；`USER` 由权限矩阵决定。角色取自数据库行（每请求回查），改角色/锁定即时生效。
- **权限矩阵**：管理员在「用户管理」页按 **模块 × 操作** 精细配置 USER 的权限。模块对应管理页的功能区
  （数据源、接口配置、授权分组、接口模块、客户应用、数据任务、访问控制、MCP 令牌、MCP 工具、节点与对外地址、
  仪表盘统计、系统参数、告警配置、版本快照、脚本函数）；操作为 **R**（读）/ **C**（增）/ **U**（改，含发布、下线、恢复版本）/
  **D**（删）/ **X**（执行，含调试、预览、parse、连接测试）。
- **判定语义**（manager 的 `PermissionService` 唯一判据，配置存 `DATAPOLY_USER_PERMISSION`）：
  某模块**无配置行 = 默认只读**（可看列表与详情）；**有配置行 = 按行精确生效**（行里没有 R 连读也收回）；
  C/U/D/X 一律需显式授予。改动下一请求即生效。保存时**未出现在请求里的模块回到默认只读；出现但 `actions` 为空的行是显式「连读也收回」**。
  管理页的权限框展示的是**有效矩阵**（`GET {V1}/user/permission/effective?username=`：每个模块实际生效的动作，并区分「默认」与「自定义」），
  把某模块的全部勾选去掉并保存即收回该模块全部权限（含读）；切回「默认」则恢复只读。
- **不进矩阵的硬规则**：用户与权限管理、appSecret 与 MCP 令牌明文的读取、MCP 工具的新增/修改，仅 ADMIN（防 USER 借矩阵自我提权）。告警配置页对非管理员隐藏 Webhook 地址的查询串。
- **用户管理**（仅 ADMIN 可见）：创建账号、改角色、锁定/解锁、重置口令（该账号全部会话即吊销）、配置权限矩阵。
  保护规则：不能改自己的角色/锁定状态；系统必须保留至少一个可用（未锁定）的 ADMIN。
- **前端体验**：菜单与写操作按钮按权限显隐（判定集中在 `src/utils/permissions.js`）；后端 403 时弹
  「无权访问: 模块/操作」提示并留在当前页（不再误判为登录失效跳转登录页）。
- **REST 直接调用方**：被拒端点返回 HTTP 403 + `ResultEntity{code:403}`；未携带/失效会话返回 401。
