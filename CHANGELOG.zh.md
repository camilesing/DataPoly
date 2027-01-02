# 变更日志

本文件记录本项目所有值得关注的变更，仅按大版本收录。
格式基于 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)；英文版见 [CHANGELOG.md](CHANGELOG.md)。

### 说明

- 已知限制与运维约定见 `AGENTS.md`。

## [未发布]

### 新增

- 脚本 `db` 模块第二轮补齐：`selectValue(sql[, bindings])`（首行首列的值，驱动原生类型，查不到 `null`）与 `selectInt`（整数版；列不是整数类型报参数错误，不会悄悄变 0）、`page(sql, bindings, page, size)`（按脚本给出的页码与条数手动分页）、`transaction { … }` / `transaction(options) { … }`（事务模板：开事务、跑闭包、提交，Throwable 回滚后重抛，返回闭包结果）、`table(name)` 单表链式 DSL——`where()` 起一条新条件链，`eq/ne/lt/lte/gt/gte/like/notLike/in/notIn/isNull/isNotNull` 各带 `boolean condition` 前置重载（false 不拼），`or()/and()` 连接，`and { … }/or { … }` 嵌套，`orderBy/orderByDesc/groupBy`，`select/selectOne/count/exists/page/insert/batchInsert/update/delete`——表名列名只接受普通标识符（否则拼 SQL 前就报参数错误）、值全走 `?` 绑定、空 `in` 不匹配任何行而空 `notIn` 匹配全部、无条件的 `update`/`delete` 拒绝；`call(sql[, bindings][, options])` 按驱动写法调用存储过程，IN 参数经 `#{}` 绑定、OUT 参数经 `options.registerOut`（`{index, sqlType}`，`java.sql.Types` 常量名）声明，返回 `{out, updateCounts, results}`。
- 脚本 `req` 模块能读请求：`getHeader/getHeaderValues/hasHeader/getHeaderNames`（拒绝名单把 `Authorization`、`Cookie` 与全部 `X-DATAPOLY-*` 内部头从每一次读取里藏起来，名单不可探测；`DATAPOLY_SCRIPT_REQ_BLOCKED_HEADERS` 可追加，`name` 精确或 `prefix*` 前缀）、`getBody()`（解析出的原始请求体）、`getHttpMethod()`（叫这个名字是因为 `getMethod` 是沙箱按名拒绝的反射入口）、`getContentType()`、`getClientIp()`（网关写的 `X-DATAPOLY-Client-IP`，否则对端地址；只作展示/审计）与 `getRemoteAddr()`；调试时没有请求，这些读取一律 `null`。
- 脚本 `resp` 模块让脚本决定自己的响应：`exit(code, message[, data])` 以自定义业务码回答 `{code, message, data}`（HTTP 状态码不变；不抛异常、不记 ERROR、不计失败告警——业务码建议从 4000 起），`text(body[, contentType])` / `redirect(url[, status])` 用原始体或 Location 替代序列化结果（不进缓存），`status(code)` / `header(name, value)` 叠加其上（脚本自设的非 2xx 是它自己的回答，记录但不告警；容器管的头被拒绝）。
- 脚本运行时失败定位到行：调试响应带 `errorLine`（脚本类或其闭包的首帧所在行；模块内失败落在调用行）并回放失败前的日志；编辑器把该行标成错误（经 lint 渲染链）；服务端日志 WARN 一行带接口与行号、不带文本。
- `POST {V1}/assignment/search-content {keyword, engine?}` 在全部接口的脚本 / SQL / GraphQL 文本里找关键字（字面 `LIKE`，`%` 与 `_` 按字面）；接口列表搜索区多了内容关键字与引擎下拉，命中（接口、首处匹配行与前 80 字符）列在表格上方的面板里，点一条打开接口详情。
- 调试抽屉在 SCRIPT 引擎调试后多一个「响应」页签，显示脚本经 `resp` 决定的内容（类型、状态码、响应头、业务码、原始体前 4 KB）。
- SCRIPT 接口的调试抽屉多一个「轨迹」页签（执行轨迹，M2）：运行时每条语句的行号按顺序出现——连续同一行聚合为「第 N 行 ×M」——SQL / 输出 / log / 错误事件夹在其中（日志视图可按类型筛选，SQL 带参数与耗时）；点一条在编辑器里标出该行，运行中编辑器跟着最后一步走、结束后停在出错行；「停止」取消该次执行（脚本线程被中断），关闭抽屉同理。脚本不会暂停（没有断点、没有变量快照——决策 ④）。背后是调试会话（`POST {V1}/assignment/debug/session`、`GET …/{id}/events?seq=N` 每 500 ms 轮询、`POST …/{id}/stop`，均 `API:X`；一个会话只服务一次运行、只对打开它的用户可见）与**调试编译**——`ScriptCompiler.compile(text, true)` 在每条语句前注入 `__dp.step(line)`、过同一套沙箱检查，产物进独立缓存（`DATAPOLY_SCRIPT_DEBUG_CACHE_SIZE`，缺省 32）。`POST /assignment/debug` 契约不变、多了可选的 `debugSessionId`，不传就是现状。事件不含脚本文本、不落服务端日志；指标 `datapoly.script.debug.session{result=done|stopped|failed}` 与 `datapoly.script.debug.steps`。
- Groovy 编辑器的补全更多（M2，C1）：`import ` 后列白名单包与包里的 public 类（`GET {V1}/assignment/script/classes?package=`），`Math.` / `BigDecimal.` 后列类的 public 构造器/方法/字段与签名（`GET {V1}/assignment/script/class?name=`；两者均 `API:R`，都读沙箱自己的三份名单、不接收脚本文本；`datapoly.script.completion.extra-classes` 让宿主补充它担保的类），SQL 字符串里 `#{` 后列接口声明的入参，裸词先提脚本自己的局部变量再提模块与 Groovy 关键字——不做类型推断。悬停（C2）在模块方法、`db.table` 链式方法、白名单类名上显示签名与说明（补全目录多了 `chains`）。调试抽屉（C3）在独立的 localStorage 键里记住接口上次的参数值与最近 10 次运行（不是登录态，登出不清），可从历史回填参数，并把本次运行复制为 cURL（应用令牌留占位符）；Cmd/Ctrl-Enter 在抽屉打开时执行调试（C4）。
- 共享函数库（M3，D）：新表 `DATAPOLY_SCRIPT_FUNCTION`（Liquibase `V1_14_0`，MySQL/PG 双份）存放带参数的具名 Groovy 函数，在「接口」菜单的「脚本函数」页维护（`/interface/function`：列表、带参数表的编辑页、把函数体当脚本跑的调试抽屉（声明参数即输入，可选数据源供 `db`）、列出调用方接口与首处匹配行的引用面板；函数保存后不可改名——调用方按名字找它，删除前弹窗点名引用数）。接口脚本以 `fn.name(args…)` 或 `fn.name([a: 1, b: 2])` 调用：函数在当前线程内联运行、拿到调用方的同一组模块实例（同事务同连接）、只看自己的参数 + 模块 + `fn`；参数按声明顺序或按名绑定，声明默认值的取默认，必填缺失报参数错误，递归受深度上限 8 约束并点名调用链。`fn.names()` / `fn.all()` 列可调用的函数（编译不过的保存即拒、不列）。manager 与 executor 各自每 10 秒重载注册表（`DATAPOLY_SCRIPT_FUNCTION_REFRESH_SECONDS`，不加 manager→executor 直连）。权限：矩阵模块 `SCRIPT_FUNCTION`（R/C/U/D；USER 默认只读——`fn.` 补全与引用检索人人可用，改函数要矩阵授权）。补全目录多出 `functions[]`（编辑器 `fn.` 后列函数、签名作提示、info 带函数页链接）；`GET {V1}/script-function/{id}/usages` 列出调用该函数的 SCRIPT 上下文。
- SQL / GraphQL 接口的后置脚本（F4）：新列 `DATAPOLY_API_ASSIGNMENT.post_script`（Liquibase `V1_15_0`，可空；整行替换，留空即清空；随保存、详情、导入导出与管理 MCP `dp_api_create/update` 传递）。引擎拿到结果之后、写响应缓存之前运行一段 Groovy：全部模块可用，引擎结果绑定为 `result`（脚本变量，不是请求参数）；**返回非 null 值替换结果、null 保持原结果**（Groovy 里 `def x = 1` 的值是 1——只有循环、裸 `return`、未命中的 `if` 才无值），`resp.exit` 以业务码结束，原始体 / 重定向不进缓存，响应头与状态码叠加在结果之上，缓存里保存的是替换后的值。保存、更新、导入、发布都以 SCRIPT 引擎同一套沙箱检查编译它；SCRIPT 引擎忽略该列。「接口配置」页签在 SQL/GRAPHQL 引擎下显示该编辑器（切到 SCRIPT 再切回文本不丢）；调试抽屉一并运行后置脚本，失败落在它的行时标在它自己的编辑器里（`errorSource: post`）。
- 文件上传 `req.getFile(name)` / `req.getFiles(name)`（F3）：API servlet 自己解析 `multipart/form-data`，上限取 Spring 的 `spring.servlet.multipart.max-file-size / max-request-size`（executor 缺省 10MB / 20MB，环境变量 `DATAPOLY_UPLOAD_MAX_FILE_SIZE` / `DATAPOLY_UPLOAD_MAX_REQUEST_SIZE`）；表单字段照 form 的方式进参数表，文件一次性读进内存——`name`、`filename`（客户端提交的名字，只作展示）、`contentType`、`size`、`bytes()`（副本）、`text([charset])`——不进参数表，没有流、`transferTo` 与文件系统；全部文件总量不超过 `DATAPOLY_SCRIPT_REQ_MAX_FILE_BYTES`（缺省 10MB，≤0 不设脚本侧上限）。超出任一上限、或被容器拒绝的请求，都在接口逻辑运行之前回 400。接口的 Content-Type 下拉多了 `multipart/form-data`；调试抽屉没有上传（经网关验证）。
- 脚本 `resp` 模块：`download(bytes | text, filename[, contentType])` 以**文件下载**替代序列化结果（第三轮 A1）——`Content-Disposition: attachment`，文件名只取最后一段路径、去掉控制字符与引号，非 ASCII 名另按 RFC 5987 给 `filename*`；未给类型为 `application/octet-stream`；内容整体在内存里，一次最多 `DATAPOLY_SCRIPT_RESP_MAX_DOWNLOAD_BYTES`（缺省 10MB，≤0 不限）；不进响应缓存。来源都是脚本拿得到的：上传的文件（`req.getFile('f').bytes()`）、`http` 模块的 `expectBytes()` 二进制体、BLOB 列、拼出来的文本。调试抽屉的「响应」页签显示文件名与大小，不显示内容。
- 单表 DSL：`db.table(name).save(row[, primary])` 按主键插入或更新（第三轮 A2）。主键列：给了就用给的，没给则取**数据库声明的主键**（经 `DatabaseMetaData` 按连接池与表读一次，大小写折叠都试）；复合主键、或无主键又未给列名时拒绝，带条件的链也拒绝（save 按键查行）。行里必须带主键值；存在则更新其它列（空值跳过），不存在则整行插入；并发下插入撞唯一键改为一次更新。返回 `[action: insert|update, key, rows]`。顺带补齐了链式方法在编辑器里显示为 "undefined" 的英文说明文案。
- 脚本 `xml` 模块：`xml.parse(text)` 把 XML 读成 Map/List（`@属性`、重复子元素→List、`#text`）；拒绝 DTD/XXE，限 64 层、10 万元素、10 MB（第三轮 A3）。
- 脚本 `yaml` 模块：`yaml.parse(text)` 把 YAML 读成有序的 Map / List（小数按文本成 BigDecimal、整数成 Integer / Long / BigInteger、时间戳成 Date、多文档成 List），`yaml.stringify(obj)` 写成单行流式 YAML；重复键、全局 tag、超过 50 个集合别名、深于 50 层、超过 10 MB 与非法文本均报参数错误；`org.yaml.snakeyaml` 仍不在沙箱白名单里（第三轮 A4）。
- 接口入参可声明校验（第三轮 B）：`validationRegex`（Java 正则全匹配，STRING 与 STRING 数组逐元素）与 `validationExpr`（SpEL，`#value` 为转换后的值、须为 true——仅标量，缓存键表达式的只读上下文：只做运算与比较，不支持方法、类型与构造器，`T(`/`new ` 保存即拒）。保存、更新、导入检查声明本身（正则可编译、表达式可解析、默认值通过自己的校验）；executor 与调试抽屉对未通过的值回 400 `api.param.validation.failed` 并列参数名，类型不符仍先报类型。两列在接口参数表里，随 JSON、导入导出与管理 MCP 传递。
- 接口导出随带其脚本（含后置脚本）调用到的共享函数（第三轮 C1）：导入先建库里没有的函数（经函数服务同一套校验），**已存在的同名函数不覆盖**——内容相同视为已在、不同则跳过并点名——接口照常导入，脚本引用了无人提供的函数时同样导入并在结果里列出（`ExpImpReport`：assignments、functionsImported、functionsSkipped、functionsMissing）；导入提示汇总这些。旧文件不带函数，照旧导入。
- 管理 MCP 新增五个脚本函数工具（第三轮 C2）：`dp_script_function_list`、`dp_script_function_get`、`dp_script_function_create` / `dp_script_function_update`（与函数页同一套校验，审计列记 `mcp-admin`）与 `dp_script_function_delete`——被接口脚本调用时先返回引用数而不删，确认后带 `force=true` 再调。
- 调试轨迹改为 SSE 推送（第三轮 C3）：抽屉先取一次性票据（`POST …/debug/session/{id}/events/ticket`，API:X，30 秒单次有效、绑定会话与其用户），再以 `EventSource` 打开 `GET …/events/stream?ticket=…&after=<seq>`——EventSource 带不了会话头，所以该路径在会话令牌之外、以票据为鉴权；事件即到即推（`id` 为 seq，`Last-Event-ID`/`after` 续传，每 15 秒 keep-alive，终态后服务端结束流，响应头 `X-Accel-Buffering: no`）。流失败则换票据重开至多两次，再退回 500 ms 轮询；会话新增 follower、注册表新增票据。manager 前的反向代理须对该路径关闭缓冲（见 build-deploy.md）。
- 脚本模板（第三轮 D）：`DATAPOLY_SCRIPT_TEMPLATE`（Liquibase `V1_16_0`，MySQL/PG 双份）存放完整的接口配方——引擎、主体、入参声明、后置脚本——在「脚本模板」页维护（`/interface/template`，权限走 `SCRIPT_FUNCTION` 矩阵）。五个内置模板随 manager 的 `script-templates.json` 发行、每次启动按名刷新，不可改不可删（「复制」做成自己的）。新建接口页可「从模板开始」（拉满引擎、主体、参数表与后置脚本，不保存）；SCRIPT 编辑器可「模板填充脚本」与「存为模板」。
- SCRIPT 引擎的接口可单独设置脚本超时秒数（「接口配置」页签，1~86400；留空用全局 `DATAPOLY_SCRIPT_TIMEOUT_SECONDS`）：新列 `DATAPOLY_API_ASSIGNMENT.script_timeout_seconds`（Liquibase `V1_13_0`，仅加列；存量行沿用全局），随保存、详情、导入导出、管理 MCP 工具与调试一起传递。
- `POST {V1}/assignment/script/validate` 与管理 MCP 工具 `dp_api_validate_script` 在沙箱下编译脚本但不执行，返回 `ok` 与诊断列表（行、列、原因、是否沙箱拒绝）——与编辑器 lint、保存路径共用同一检查。
- 脚本引擎经 Micrometer 上报指标（executor 管理端口 `/actuator/metrics`）：`datapoly.script.compile{result=hit|miss|rejected}`、`datapoly.script.execute`（计时）、`datapoly.script.rejected`（池满 429）、`datapoly.script.timeout`；标签里没有脚本文本、参数值或接口名。池拒绝与超时各一条 WARN；运行时编译失败一条 WARN，只带接口与行号（不带文本）；沙箱关闭时 executor 启动与首次执行各告警一次。
- 超过 `DATAPOLY_SCRIPT_MAX_LENGTH` UTF-8 字节（缺省 65,535，即 `DATAPOLY_API_CONTEXT.sql_text` 这一 MySQL `text` 列的宽度——再长也存不进去；0 关闭上限）的脚本在编译入口、解析之前就被拒绝：保存、更新、导入、发布与编辑器校验返回带字节数与上限的参数错误，executor 同样拒绝——否则一个兆字节级的脚本就是一次编译期拒绝服务。
- 脚本只编译一次，之后从有界缓存取编译产物（`DATAPOLY_SCRIPT_CACHE_SIZE`，缺省 256，0 关闭）；脚本线程池可配（`DATAPOLY_SCRIPT_POOL_CORE_SIZE` / `DATAPOLY_SCRIPT_POOL_MAX_SIZE` / `DATAPOLY_SCRIPT_QUEUE_CAPACITY`，缺省 CPU 数 / 2×CPU / 256）。

- Groovy 编辑器边写边校验：停顿 500 ms 后（点「校验」或 Cmd/Ctrl-S 则立即）经 `POST {V1}/assignment/script/validate` 在沙箱下编译脚本，结果画成 lint 诊断——沙箱拒绝是在出错表达式上的警告并附兼容写法（`.class` 改 instanceof、http 响应用 `def` 接、Map 的键用 `map['class']`），语法错误是 error。
- 脚本 `db` 模块：`selectAll / selectOne / selectCount / insert / update / delete` 增加末尾的 `Map<String, Object> bindings` 重载（`#{name}` 先从 bindings 取、再从请求参数取；请求参数本身不变，循环里传计算值不必再 `req.setParam`）；`db.batchUpdate(sql, List<List> paramRows)` 是真正的 JDBC 批量，单事务内原子——任一行失败整批回滚，在脚本事务内则并入外层事务——与 `batchUpdate(List<String>)` 的非原子不同；`db.beginTx([isolation:, propagation:, readOnly:])` 按枚举名开启事务（不区分大小写；未知选项或非法值是参数错误）。
- 脚本 `http` 模块：`timeout(connectMs, readMs)` 指定单个请求的连接 / 读超时（缺省 2 秒 / 60 秒，0 = 不限；每个超时组合一个客户端、有界缓存），`basicAuth(user, pass)` 设置 HTTP Basic 的 `Authorization` 头——与 builder 其它选项一样只作用于本次请求，`connect(url)` 派生的新模块不继承。
- 脚本 `json` 模块：`json.parse(text)` 返回纯 JDK 容器（每层都是 `HashMap` / `ArrayList`，小数保留 `BigDecimal`，整数按大小为 `Integer` 或 `Long`），`json.stringify(obj)` 输出紧凑 JSON；不是 JSON 的文本报参数错误。`groovy.json` 包仍不在沙箱白名单内——脚本只经该模块读写 JSON（`groovy-json` 4.0.33 进入 `datapoly-core`）。
- 脚本 `cache` 模块接受后端能保存的任意类型的值（`get` 返回 `put` 写入时的类型），新增 `getOrLoad(key, ttlSeconds) { … }`——命中返回缓存值，未命中执行闭包并把结果按 TTL 写入；不保证同一 key 的闭包只跑一次。此前后端存不下的值（不可序列化，或 Redis 编解码器的类白名单不放行的类——GString、`groovy.json` 容器）会静默丢失、读回来是未命中；现在 `cache.put` 写后回读校验，存不下就报参数错误并点名类型。
- 脚本模块：`log.info/warn/error(message, args…)` 写服务端日志（不进调试面板，`print` 语义不变），行首带接口标识；`req.getParam(name)` / `req.hasParam(name)` 读请求参数；`ds.getDB(name)` 按唯一名称取数据源。
- `GET {V1}/assignment/completions` 返回目录：`items`（原扁平列表）、`modules`（各模块的方法、参数、返回类型与说明）与 `snippets`。编辑器在模块点号之后（`db.`）只提示该模块方法，返回类型作 detail、签名进提示框，方法插入后光标落在括号内，常用方法靠前。

### 变更

- 三个编辑器——SQL 多窗口、Groovy 脚本、GraphQL SDL——统一迁到 CodeMirror 6，经同一个 Vue 2 薄封装；CodeMirror 5、vue-codemirror、Ace（brace、vue2-ace-editor）退出产物。SQL 编辑器保留多窗口、高度设置与表/列补全（改由 `@codemirror/lang-sql` 提供：缺省 MySQL 方言，schema 来自数据源）；GraphQL 编辑器保留含 `@sql` 块字符串（`"""`）的高亮；Groovy 编辑器在 `db.` 之后只提示该模块的方法（Ace 的补全器切前缀时不带点，之前什么都不出）。Tab 在补全打开时接受、否则缩进——此前 Tab 会打开补全列表并吞掉键盘焦点。

- 编辑器的标签行分组：MyBatis 标签（foreach / if / choose / where / trim）归在「SQL 片段」一组——SQL 多窗口与 Groovy 编辑器都有（脚本里用于 `db.*` 的 SQL 字符串）；Groovy 编辑器新增「Groovy 片段」一组（事务模板、带超时的 http 调用、`log`/`json` 用法、分页查询），点即在光标处插入。

- 每个编辑器都有「放大」按钮：编辑器覆盖视口大部分、字号放大四分之一（CodeMirror 封装里的 Compartment 切换，文档与扩展都保留），「还原」浮在放大编辑器之上，Esc 也可交还；编辑器字号改为主题新增的 `--dp-font-code` 变量（13px），不再各写死一个数；长 Groovy / GraphQL 脚本按缩进折叠——补上流式语言缺失的折叠服务（折叠槽本来就在）。

升级须知：

- `GET {V1}/assignment/completions` 此前返回扁平列表的 JSON 数组，现返回对象（`{ items, modules, snippets }`）；按数组读取的扩展 UI 改读 `items`。
- SCRIPT 引擎的接口在保存、更新、导入、发布时即编译脚本（经沙箱），编译不过或被沙箱拒绝的脚本连同行号、列号与原因一并拒绝；此前这类脚本只在第一次调试或线上调用时才报错。由于更新是整行替换，存量脚本已不能编译的接口（例如依赖沙箱白名单后来不再放行的写法）必须先修好脚本，否则连改名都会被拒。
- 此前脚本用 `cache.put` 写入缓存后端存不下的值（GString、`groovy.json` 容器、任何不可序列化的对象）会静默丢失、读回是未命中；现在 `cache.put` 对这类值直接报参数错误——依赖「静默丢失」的脚本会从悄悄失败变成明确失败。GString 请先 `toString()` 再写入缓存（`json.parse` 返回的已是纯 JDK 的 Map/List）。

## [1.11.1] - 2027-01-01

### 新增

- 接口级「允许 ${} 替换」开关（「接口配置」页签，默认关闭）：关闭时保存、发布、部署、回滚一律拒绝接口 SQL/GraphQL 中的 `${}`，`open=true` 的公开接口无论开关如何都禁止；`#{}` 参数化不受影响。开关落在新列 `DATAPOLY_API_ASSIGNMENT.dollar_allowed`（Liquibase `V1_12_0`，仅加列，存量行为关闭）。
- 接口列表新增可清除的三态「允许 ${} 替换」筛选（全部 / 是 / 否，清除后所有接口可见）。

### 变更

升级须知：

- SQL 模板含 `${}` 的存量接口默认处于关闭状态：下一次保存、发布、部署或回滚之前，先在其「接口配置」页签开启「允许 ${} 替换」，否则该操作被拒绝。
- 许可证由 BSD 3-Clause 改为 MIT + No Capture License 1.1（MITNC-1.1）：source-available 许可（非 OSI 开源），对除许可证文本所定义的 Excluded Party 之外的所有人（含商用）授予 MIT 风格的权利。源文件许可头改为 `SPDX-License-Identifier: LicenseRef-MITNC-1.1` / `Rights-Reserved` 两行；vendored 第三方代码保留原声明，已发布的历史版本仍以 BSD 3-Clause 提供。

### 修复

- Groovy 脚本沙箱改为显式白名单而非黑名单：Hutool、`ProcessGroovyMethods`、`GroovySystem`、指向白名单之外类型的 cast/`as` 以及 `@ASTTest` 编译期闭包在编译期即被拒绝，依赖它们的脚本不再能编译；白名单内的面（`java.lang`、`java.util`、`java.math`、`java.text`、`java.time`、`groovy.lang`、`groovy.transform`）照常编译运行。

## [1.11.0] - 2026-12-20

### 新增

- manager 接入 Spring Security：按用户配置「模块 × 操作」权限矩阵（ADMIN 全通过；USER 未配置的模块默认只读，配置为空的模块连读也收回），端点统一标注 `@RequirePermission` / `@RequireAdmin`，新增管理员用户管理；`GET {V1}/user/permission/effective?username=` 返回某账号的有效权限矩阵。
- 客户端认证算法按客户端选择：`DATAPOLY_APP_CLIENT.auth_type`（默认 `token`），扩展实现经 SPI `ClientAuthenticator` 注册，无实现、多实现或与客户端声明不符一律 401。
- 数据任务枚举参数：`params[].isEnum` 标记的参数保存候选值，取值只经 SPI `DataTaskEnumValueProvider`（内置 SQL provider），非默认 provider 恰好一个命中才解析；带枚举内容的保存与枚举刷新仅管理员可做。
- 接口列表：「快速上线」（发布并部署最新版本）成为离线接口的主操作，选版本上线移入 More 菜单；工具栏只留「新建接口」，导出、导入、在线文档入口及其开关收进 More 菜单。客户端应用列表恢复 Token Life 列。
- 管理端：路由守卫把未登录的深链先送到 `/login?redirect=…`、登录后回跳，401 时清除本地登录态；下线与编辑页「快速上线」增加二次确认；下拉列表改为每页 50 条循环翻页，不再一次请求全量；管理 MCP 令牌可在令牌页创建与识别（仅管理员）；权限对话框展示有效矩阵并区分默认与自定义授权；登录失败提示不再被弹窗去重闸门吞掉。
- 每个请求带一个链路 ID（`X-DATAPOLY-Trace-Id`）：gateway 在入口定下它——调用方自带的值格式合法即沿用，否则生成 UUID——写入转发请求与响应头，并以它记录每请求两行日志（进入行与带状态码、耗时的完成行）；manager 与 executor 把它绑定到日志 MDC（脚本池线程同样带上），同一个 ID 串起 `gateway_server.log`、`executor_server.log` 与 `manager_server.log`。只做日志关联、不参与任何判定，格式不合法的值被替换、绝不进日志。
- 真实元库集成契约（`MetaStoreMySqlTest` / `MetaStorePostgresTest`，Testcontainers 起 MySQL 8.0 与 PostgreSQL 14）：两个引擎上跑全部 Liquibase 变更、把每条 mapper 注解 SQL 各执行一遍，并钉住两边必须一致的行为（update_time、整行替换更新、分批清理访问记录、建版本重试）。探测不到 Docker 时整体跳过，CI 有 Docker 所以会跑。
- 为此前只有 fake 的路径补回归测试：真实安全过滤链（豁免清单、`/error`、响应头、CORS、`@RequirePermission/@RequireAdmin` advisor）、网关来源过滤对伪造转发头的拒绝、数据任务引擎（阻塞语句的取消、资源回收、预览守卫、终态事件、真实库上的租约语句）、枚举取值 provider、畸形 JSON 请求体、HTTP 数据源空列表、防火墙 fail-closed、方法级 403 映射、接口文档开关缓存、`I18nUtils` 占位符、Jedis 连接归还。
- CI 增加与 Maven job 并行的前端 job（Node 24：`npm ci`、vitest、生产构建）。

### 变更

升级须知：

- CORS 缺省关闭（`DATAPOLY_CORS_ALLOWED_ORIGINS` 为空）：跨域的浏览器集成（包括本机 `npm run dev` 直连 manager）必须在 manager 与 gateway 上配置来源。
- 安全响应头回到 Spring Security 默认（`X-Frame-Options: DENY`、nosniff、no-store、HTTPS 下 HSTS）：内置 UI 不能再被 iframe 嵌入，静态资源每次页面加载都会重新拉取。
- 接口与数据任务定义的更新改为整行替换：`description`、`cache_key_expr`、`sink_config`、`enum_config` 每次更新都会写入（含 null），调用方必须回传完整行。
- 接口响应里的 BigDecimal 在未配置数值格式时保留数据库原精度，小数位数随数据变化。
- `apiPageSize` 上限 1000，与管理端列表一致。
- 数据任务预览只读：不是单条 `SELECT`/`WITH` 的定义在预览时被拒绝，不再被真实执行并提交；定义不再允许「OBJECT + 数组」参数；两个枚举取值 provider 同时命中直接报错，不再静默取先注册者。
- 取消数据任务时，阻塞在 `execute()`/`next()` 的语句也会被取消（续租任务检查取消标记）；被回收的作业与其它终态一样发布 FAILED 事件。
- 数据源凭据加密失败不再落明文，直接拒绝保存。
- Redis 缓存的值改用 Java 序列化存取，数值与时间类型与 Hazelcast 后端一致；旧版本写入的条目按未命中处理。连接池 `max-wait` 缺省 2 秒（不再无限等待），`connect-timeout` 未配置时跟随 `timeout`。
- 元库 JDBC URL 移除 `allowMultiQueries`；`useSSL` 与 `serverTimezone` 改由环境变量 `MYSQLDB_USE_SSL`、`MYSQLDB_SERVER_TIMEZONE` 决定（缺省不变）。
- actuator 迁到独立管理端口（manager 18090 / gateway 18091 / executor 18092，`DATAPOLY_MANAGEMENT_PORT` 可覆盖）并加开 `metrics`，拓扑页重新能显示 CPU/内存/磁盘；服务端口上不再有 `/actuator/**`，容器与 K8s 探针须改打管理端口。
- 启动器支持 `JAVA_OPTS` 整体替换内置的 4G 堆参数（留空维持原样）；gateway 访问日志改为异步写盘；删除无效配置（gateway 的 `/dashboard/**` 路由、`datapoly.datasource.encrypt`、`datapoly.cache.*`，manager 的 `spring.mvc.static-path-pattern`）。
- 根 `Dockerfile` 在构建上下文带 `datapoly-extension/` 时于镜像内构建宿主扩展。
- 模板表达式只能按字面量名读取属性（`x.name`、`x['name']`、`x[0]`），`x[someVar]` 在保存时以安全限制拒绝。
- MCP 工具的新增/修改仅管理员可做。
- 登录与令牌的失败锁定键改用可信网关/反向代理透传的客户端地址（`X-DATAPOLY-Client-IP`），网关之后的客户端不会再被任何知道其 ID 的人锁死；访问控制仍只看对端地址。
- PostgreSQL 的 `update_time` 由触发器（V1_11_0）刷新，与 MySQL 的 `ON UPDATE CURRENT_TIMESTAMP` 同义。
- `#{}` 内联字面量在除 MaxCompute 外的引擎上改用通用的单引号翻倍。
- 访问记录清理改为分批删除（`access.log.clean.batch-size`，缺省 5000）。
- 失败告警按接口路径节流：60 秒窗口内每个路径只发一条。
- 已弃用的 SSE 传输在令牌错误时回 401，并对会话内每条消息重新校验令牌；工具执行失败只返回通用错误文案。
- 认证算法需要读取请求体的接口收到 multipart 上传时直接 400，不再让接口拿到缺失 parts 的请求。
- `views/service/interface.vue` 与 `views/interface/swagger.vue` 标记为废弃（它们从未挂路由）。

### 修复

- `/error/…` 子路径此前被登录闸门拦住（`/error**` 只覆盖同一段内的兄弟路径）。
- 编辑页的接口地址在网关地址未知时不再回退到 `http://127.0.0.1:8081/api/`，改为提示网关地址未配置。
- 抽屉里查看版本快照会把 `commitId` 写进路由，刷新后仍停在快照；「切换线上版本」成功后同步更新它。
- 告警页不再把带凭据的 Webhook 地址交给普通用户：非管理员只看到去掉查询串的地址，回写脱敏值时沿用已存地址。
- 告警 Webhook 的主机名解析到回环/内网/云 metadata 地址时，在建立连接时被拒绝。
- 所有列表页删除末页最后一条后都会回退一页。
- 数据接口收到无法解析的 JSON 请求体时此前回 500，现在以 400（`ERROR_INVALID_ARGUMENT`）拒绝且不执行任何内容。
- HTTP 类型数据源的响应不含任何行时此前回 500（解包时的 `IndexOutOfBoundsException`），现在回 200 与空结果。
- 执行引擎只返回一个 `null`（脚本最后一条语句没有返回值）时此前回 500（`NullPointerException`），现在回空结果。
- Redis 连接上的命令失败时不再被「归还连接失败」掩盖：命令的异常向外传播，归还失败的异常作为 suppressed 保留。
## [1.10.0] - 2026-11-22

### 新增

- GraphQL 引擎：每个接口就是一份 SDL 文档，`type Query` 根字段经 `@sql` 指令绑定 SQL 模板——SQL、SCRIPT 之外的第三种执行引擎。
- 管理 MCP 服务 `/mcp/admin`（实体增删改查工具，仅 manage 权限令牌可用）；`/mcp` 升级为 dual-era Streamable HTTP 单端点（兼容 legacy initialize 客户端与 2026-07-28 无状态版）。
- 登录会话落库 `DATAPOLY_LOGIN_TOKEN`（7 天绝对有效期）：manager 重启不再把所有人踢下线。
- 对外网关/Manager 地址可在管理页修改，逐请求查库、即时生效。
- 接口列表：草稿与在线合并为一张表（状态下拉筛选），新增历史版本查看与快速上线。
- DataTask 语句级投递 Sink：MaxCompute `UNLOAD` 等源端导出跳过行式管线、直接在源引擎内执行，阻塞期间代为续租。
- 用户角色、登录页扩展钩子；管理 UI 暗色重构、侧边菜单重组、同因错误弹窗去重。

### 变更

- 基线升级：Boot 3.5.16 + Cloud 2025.0.3 + JDK 25；测试集中到 `datapoly-test` 模块（覆盖率 26% → 47%）。
- 模板 SQL 按原样书写：裸 `<`、`&` 无需转义；解析失败以 400 返回具体原因。
- 执行过的语句连同绑定参数以 INFO 级别落日志。

### 修复

- 安全：数据源口令以密文导出（未启用加密时直接剥离）、分页大小上限 1000、脚本 `env` 模块白名单化，封堵 SSRF、接口文档解码与沙箱等多处绕过。
- 正确性：Sentinel 限流计数、Redis/Hazelcast 缓存操作、`Instant` JSON 序列化、任务时间戳北京时间、连接测试透出驱动报错、调度线程池优雅停机、UI 裁切。

## [1.9.0] - 2026-09-19

### 新增

- DataTask Sink 契约（净扩展）：`SinkRequest` 新增 `columnMetadata`（逐列 JDBC 类型提示，与列走同一套投影整形），终态 `DataTaskEvent` 携带 `sinkType`——类型化渲染器（表格类目标）可为采样值全为 null 的列定型，推送通知方可按提供方过滤。
- 文档：`docs/{zh,en}/data-task.md` 记录扩展后的 Sink 契约（`columnMetadata`、`DataTaskEvent.sinkType`）。
- 新增数据源类型 ODPS（阿里云 MaxCompute）：`ProductTypeEnum` 注册 `ODPS`（驱动 `com.aliyun.odps.jdbc.OdpsDriver`，URL 模板 `jdbc:odps:http(s)://{host}/api?project=...`，项目名即 schema）。连接属性携带 MaxCompute 2.0 类型开关（`odps.sql.type.system.odps2=true`），连接预检执行真实 `SELECT 1 FROM dual`，即刻验证 AccessKey 鉴权。不做 SQL 级分页改写：MaxCompute 仅支持与 `ORDER BY` 连用的 `LIMIT m OFFSET n`，`apiPageNum`/`apiPageSize` 落到驱动侧结果上限（默认 1 万行）。驱动构件位于 `drivers/odps/odps-3/`；UI 新增 ODPS 类型图标与 About 词条。

### 修复

- 数据任务流式内存与完整性：单条语句现在在显式事务中执行（归还连接前恢复自动提交，DML 先提交），PostgreSQL 系驱动（含 Hologres）因此尊重 `fetch-size`、按有界批次拉取，而不是把整个结果集缓冲在堆里——大导出曾因此报 `Java heap space` / 反复 `GC overhead limit exceeded`。同时修复结果集正常结束时不足 1000 行的尾批被丢弃的问题；两项均由 `DataTaskJobEngineStreamQueryTest` 锁定。
- 部署时区对齐：compose MySQL 以 `--default-time-zone=+08:00` 启动（`build-docker/install`、`.devcontainer`），devcontainer PostgreSQL 设 `timezone=Asia/Shanghai`，与 JDBC `serverTimezone=Asia/Shanghai` 及容器 `TZ=Asia/Shanghai` 一致。此前 MySQL 会话时区默认 UTC，`TIMESTAMP` 列（如 `DATAPOLY_DATA_TASK_DEF.create_time`/`update_time`）读回偏移 8 小时。
- 异步数据任务框架（DataTask）：manager 侧 `/datapoly/manager/api/v1/data-task/**` 端点覆盖任务定义（SQL + 入参声明 + 输出整形：命名策略/列别名/列顺序/类型格式）与执行记录（提交/状态轮询/协作取消）。executor 经认领 worker 基于 `DATAPOLY_DATA_TASK_JOB`（`FOR UPDATE SKIP LOCKED`，租约 + 回收）执行任务，不新增 manager 与 executor 之间的直连。投递目标一律由外部 `com.cs.common.datatask.DataTaskSink` 扩展提供（Spring bean 或 `META-INF/services`）；完成情况可经标准 Spring `DataTaskEvent` 与轮询任务记录端点观察。Liquibase 迁移 `log-v1.1.0` 建两张元数据表（MySQL 与 PostgreSQL 双份）。
- 文档：docs（中/英）新增「异步数据任务」章节，覆盖 REST 接口面、生命周期、worker 配置键（`datapoly.data-task.*`）与 Sink 扩展指南。
- 文档：独立 DataTask 指南 `docs/{zh,en}/data-task.md`（前置条件、端到端 curl 演练、Sink 编写与注册、worker 配置、安全约束与排错 FAQ）。
- 接口配置后扩展点：管理面 `debug` 与 `update` 操作现在扇出到已注册的 `com.cs.core.extension.ApiAssignmentPostProcessor` 提供方（宿主 Spring bean 按 `@Order` 排序，或 `META-INF/services`，重复注册时 bean 优先；逐钩子异常隔离，扩展抛错不影响接口流程），并发布携带完整结果的 Spring 事件 `ApiAssignmentDebugEvent` / `ApiAssignmentUpdateEvent`（调试答案/日志/类型/错误/耗时，更新请求 + 保存后实体快照）。docs（中/英）usage 章节已记录。

### 修复

- `DataTaskSinkRegistry` 缺少 Spring 构型注解，manager/executor 启动即报 bean 无法解析；现已改为 `@Component` 并注入可选的 sink 列表，且重复 `type()` 时 Spring bean 优先于 ServiceLoader 发现的实现（与文档一致）。
