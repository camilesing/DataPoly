# Groovy 脚本接口（SCRIPT 引擎）

> 本文面向接口作者。沙箱的维护者视角（编译期白名单的实现、与运行时守卫的分工）见 [agents-notes.md](agents-notes.md)。

SCRIPT 引擎用一段 Groovy 脚本实现一个接口：读请求参数、查库、调外部 HTTP、写缓存，最后把结果作为接口响应返回。脚本运行在带超时的独立线程池里，并被沙箱限制在**显式白名单**内——只能用到本文列出的模块与 JDK/Groovy 的一个子集，其它一律在编译期拒绝。

## 快速开始

1. 新建接口，「执行引擎」选 **Groovy 脚本**。
2. 写脚本。脚本的最后一个表达式（或 `return` 的值）就是接口响应：

```groovy
// 请求参数直接以变量名绑定：id、page 来自接口入参定义
def user = db.selectOne('select * from t_user where id = #{id}')
def orders = db.selectAll('select * from t_order where user_id = #{id} order by created_at desc')
return [user: user, orders: orders]
```

3. 点「校验」（或保存）：脚本会在沙箱下**编译但不执行**，有语法错误或用了白名单之外的东西会直接报出行号与原因（编辑器边写边校验，停顿 500 ms 后把结果显示为诊断）。编辑器上方的标签行有「SQL 片段」（MyBatis 标签，用于 `db.*` 的 SQL 字符串）与「Groovy 片段」（事务模板、http 调用、log/json 用法、分页查询）两组，点即在光标处插入；「放大」把编辑器铺满视口，Esc 或「还原」退出。
4. 调试 → 保存 → 发布 → 上线，与 SQL 接口相同。

SQL 文本里用 `#{name}` 绑定请求参数（与 SQL 引擎一致，支持 MyBatis 动态标签，比较符与 `&` 直接写）；`selectOne` 没查到返回 `null`。

## 模块参考

脚本里可用的对象都是预绑定变量。下表以源码里的 `@Comment` 为准。

### `db`——本接口数据源上的 SQL

| 方法 | 参数 | 返回 | 说明 |
|---|---|---|---|
| `db.selectAll(sqlOrXml)` | SQL 或带动态标签的 XML 文本 | `List<Map>` | 查全部 |
| `db.selectOne(sqlOrXml)` | 同上 | `Map`，没有则 `null` | 查单条 |
| `db.selectCount(sqlOrXml)` | 同上 | `Integer` | 计数 |
| `db.page(sqlOrXml)` | 同上 | `List<Map>` | 分页查询，分页参数来自请求（page/size） |
| `db.insert(sqlOrXml)` | 同上 | `Map`（生成的主键） | 插入 |
| `db.update(sqlOrXml)` | 同上 | `int` 受影响行数 | 更新 |
| `db.delete(sqlOrXml)` | 同上 | `int` | 删除 |
| `db.batchUpdate(List<String>)` | SQL 列表 | `int` | 逐条批量执行，**不在同一事务内、非原子** |
| `db.batchUpdate(sqlOrXml, List<List> paramRows)` | 一条语句 + 多行参数 | `int` | **真批量**：单事务内原子，任一行失败整批回滚；在脚本事务内调用则并入外层事务 |
| `db.beginTx()` | — | `tx` | 开启事务，见下节 |
| `db.beginTx(Map options)` | `isolation` / `propagation` / `readOnly`，均可选 | `tx` | 按选项开启事务，非法值报参数错误 |

`selectAll / selectOne / selectCount / insert / update / delete` 都有第二个重载：末尾多传一个 `Map<String,Object> bindings`，`#{name}` 先从 bindings 取、再从请求参数取。它是复制出来的参数表，`req` 与请求参数本身不变——循环里传计算值不必再 `req.setParam`：

```groovy
for (id in [1, 2]) {
    def user = db.selectOne('select * from t_user where id = #{id}', [id: id])
}
// 一条语句多行参数：整批原子，任一行失败全部回滚
def inserted = db.batchUpdate('insert into t_order(user_id, amount) values(#{userId}, #{amount})',
        [[1, 10], [2, 20], [3, 30]])
```

### `tx`——事务

| 方法 | 说明 |
|---|---|
| `tx.commit()` | 提交 |
| `tx.rollback()` | 回滚 |

事务模板（脚本结束时未 commit/rollback 的事务会被自动回滚，但请显式处理）：

```groovy
def tx = db.beginTx()
try {
    db.update('update t_account set balance = balance - #{amount} where id = #{id}')
    db.update('insert into t_flow(account_id, amount) values (#{id}, #{amount})')
    tx.commit()
} catch (e) {
    tx.rollback()
    throw e
}
```

不带选项时隔离级别是 READ_COMMITTED、传播行为是 REQUIRED。`db.beginTx(options)` 可按名指定：`isolation` 取 `READ_UNCOMMITTED` / `READ_COMMITTED` / `REPEATABLE_READ` / `SERIALIZABLE` / `DEFAULT`（数据源默认），`propagation` 取 `REQUIRED` / `SUPPORTS` / `MANDATORY` / `REQUIRES_NEW` / `NOT_SUPPORTED` / `NEVER` / `NESTED`，`readOnly` 取 `true` / `false`（连接被置为只读，由数据库拒绝写入）。名称不区分大小写、可带 Spring 常量的 `ISOLATION_` / `PROPAGATION_` 前缀；写了别的键或值是参数错误，不会悄悄按默认值开事务。

```groovy
def tx = db.beginTx([isolation: 'SERIALIZABLE', readOnly: true])
```

### `ds`——其它数据源

| 方法 | 参数 | 返回 | 说明 |
|---|---|---|---|
| `ds.getDB(id)` | 数据源 ID | `db` 同款模块 | 换库查询，方法与 `db` 相同 |
| `ds.getDB(name)` | 数据源名称（唯一） | `db` 同款模块 | 同上，按名取库 |

### `req`——请求参数

| 方法 | 说明 |
|---|---|
| `req.setParam(name, value)` | 新增/覆盖参数，之后的 `#{name}` 绑定取新值 |
| `req.getParam(name)` | 读参数，请求没带则为 `null` |
| `req.hasParam(name)` | 请求是否带了该参数（值为 `null` 也算带了） |

### `http`——调用外部 HTTP

builder 式链式调用，每次执行都是新实例：

```groovy
def res = http.connect('https://api.example.com/users')
        .param('page', 1)
        .header('X-Token', env.get('example.token'))
        .get()
return res.body
```

| 方法 | 说明 |
|---|---|
| `http.connect(url)` | 创建请求 |
| `http.param(key, values…)` / `http.param(Map)` | URL 参数 |
| `http.data(key, values…)` / `http.data(Map)` | 表单参数 |
| `http.header(key, value)` / `http.header(Map)` | 请求头 |
| `http.method(method)` | 请求方法，缺省 GET |
| `http.body(obj)` | 请求体 |
| `http.contentType(type)` | Content-Type |
| `http.timeout(connectMs, readMs)` | 连接 / 读超时（毫秒），只作用于本次请求；缺省 2 秒 / 60 秒；0 = 不限 |
| `http.basicAuth(user, pass)` | HTTP Basic 认证头（替换之前设置的 `Authorization`） |
| `http.expectBytes()` / `http.expectString()` | 响应类型为 `byte[]` / `String`，缺省按 JSON 反序列化 |
| `http.get()` / `post()` / `put()` / `delete()` / `execute()` | 发送，返回 `ResponseEntity` |

响应请用 `def` 接收再取 `res.body`：`ResponseEntity` 本身不在白名单里，写成 `ResponseEntity res = …` 会被拒绝。

### `json`——JSON

| 方法 | 说明 |
|---|---|
| `json.parse(text)` | 解析 JSON 文本，返回**纯 JDK 容器**（每层都是 `HashMap` / `ArrayList`，不是 `groovy.json.internal.LazyMap`）；小数保留 `BigDecimal`，整数按大小是 `Integer` / `Long`（超出 Long 范围不会升为 `BigInteger`，会溢出——超大数字请用字符串传）；`null` 文本返回 `null`，不是 JSON 的文本报参数错误 |
| `json.stringify(obj)` | 把 Map / List / 字符串 / 数字 / 布尔 / `null` 序列化为**紧凑**的 JSON 文本 |

`groovy.json` 包本身不在白名单里（脚本写 `new JsonSlurper()` 会被拒绝），JSON 只经这个模块读写。

```groovy
def payload = json.parse('{"price": 1.25, "tags": ["a", "b"]}')
return json.stringify([price: payload.price, count: payload.tags.size()])
```

### `env`——配置

| 方法 | 说明 |
|---|---|
| `env.get(key)` / `env.get(key, defaultValue)` | 读 `datapoly.script.env.*` 下的配置，脚本看不到其它任何配置项（Redis 口令、AES key 等） |

### `cache`——缓存

| 方法 | 说明 |
|---|---|
| `cache.get(key)` | 取值：类型与写入时一致（String、数字、Map、List…），没有则 `null` |
| `cache.put(key, value, ttlSeconds)` | 写入并设过期；值经缓存后端的类白名单（Redis 后端：`java.util` / `java.lang` / `java.math` / `java.sql` / `java.time` 与本项目类型，可序列化）——写不进去的值（GString、`groovy.json` 容器、非序列化对象、`null`）当场报参数错误，不会悄悄丢失 |
| `cache.getOrLoad(key, ttlSeconds) { … }` | 未命中时执行闭包、把结果写入并返回；**不保证同一 key 只跑一次**闭包（并发未命中会各跑各的）；闭包返回 `null` 不写入 |
| `cache.evict(key)` | 删除 |

```groovy
def user = cache.getOrLoad('user:' + id, 300) { -> db.selectOne('select * from t_user where id = #{id}') }
```

### `log`——调试输出

| 方法 | 说明 |
|---|---|
| `log.print(message)` / `log.print(message, args…)` | 写进**调试面板**的输出记录；线上请求里不做任何事 |
| `log.info(message, args…)` / `log.warn(…)` / `log.error(…)` | 写**服务端日志**（不进调试面板），`{}` 占位；行首带 `[script <接口id/名称>]`，日志里同时有请求的 trace id。末尾的 Throwable 作为异常附上、不进消息文本。口令类入参不要顺手写进去 |

## 沙箱边界

沙箱是**白名单**：下面没有列出的类型、方法、属性，不管来自 JDK、Spring 还是第三方库，都在编译期拒绝，不会因为 classpath 上多了什么而放宽。

**可用的包**：`java.lang`、`java.util`、`java.util.regex`、`java.util.stream`、`java.util.function`、`java.math`、`java.text`、`java.time`（含 chrono/format/temporal/zone）、`groovy.lang`、`groovy.transform`。静态导入可用 `java.lang.Math` 与 `java.util.`、`java.math.`、`java.text.`、`java.time.` 下的类。

**可用的注解**：`@Override`、`@Deprecated`、`@SuppressWarnings` 等 JDK 注解，`@Field`、`@ToString`、`@EqualsAndHashCode`、`@Canonical`、`@TupleConstructor`、`@MapConstructor`、`@Immutable`、`@Lazy`、`@Singleton`、`@Memoized`、`@Synchronized`、`@Delegate` 等 Groovy 变换。

**被拒绝的写法**（按向量归类）：

| 想做的事 | 会拒绝的写法 | 兼容写法 |
|---|---|---|
| 取类型 | `x.class`、`x.getClass()`、`'x' instanceof` 之外的类型判断 | `x instanceof String`（白名单内类型）；Map 的 `class` 键用 `map['class']` |
| 反射 / 类加载 | `Class.forName`、`x.classLoader`、`getMethod`、`newInstance` | 无——脚本不做反射 |
| 跑命令 / 读文件 / 开网络 | `'ls'.execute()`、`new File(…)`、`'url'.toURL()`、`java.nio.file.Files` | 外部调用只走 `http` 模块 |
| 线程 / 进程 | `new Thread(…)`、`System.exit`、`Runtime`、`ProcessBuilder`、`Thread.sleep` | 无——脚本受超时约束，不起线程 |
| 嵌套脚本 / 元编程 | `'1+1'.evaluate()`、`new GroovyShell()`、`Eval.me`、`x.metaClass`、`x.&method`、`x.@field`、动态方法名 `x."$n"()` | 无 |
| 编译期变换 | `@ASTTest`、`@TypeChecked`、`@CompileStatic`、`@Grab` | 不需要 |
| 容器 / 第三方 | `org.springframework.*`、`cn.hutool.*`、`java.util.concurrent.*`、`java.sql.*`、`java.io.*`、`java.net.*` | 用模块：`db`/`http`/`cache`/`env` |

脚本作者受信——沙箱不是给不可信用户用的隔离边界，部署方不要把脚本编写权开放给不可信的人。

## 校验、保存与错误读法

- **保存即校验**：保存、更新、导入、发布都会在沙箱下编译脚本；编译不过或被沙箱拒绝，操作被拒绝（参数错误），消息带**行、列与原因**。更新是整行替换，所以存量脚本已不能编译的接口，必须先修好脚本才能做别的修改。
- **校验按钮 / `POST {V1}/assignment/script/validate`**：只编译不执行，返回 `ok` 与诊断列表（行、列、原因、是否沙箱拒绝）。管理 MCP 的 `dp_api_validate_script` 相同。
- **拒绝的文本**形如 `Script sandbox rejected method ['ls'.execute()]: only the script modules and the allowed JDK/Groovy types are available to scripts`，方括号里是被拒绝的表达式，前面的词是拒绝的类别（type / method / property / receiver type … / annotation / import）。
- **长度上限**：脚本以 UTF-8 字节计不得超过 `DATAPOLY_SCRIPT_MAX_LENGTH`（缺省 65,535，即 `DATAPOLY_API_CONTEXT.sql_text` 这一 MySQL `text` 列的宽度——再长也存不进去）。超限的脚本在编译入口就拒绝（参数错误，消息带字节数与上限），编辑器 lint 显示为一条诊断；超过上限的文本连解析都不会解析，以免每次保存、调试、调用都在编译上被拖垮。0 = 不限。
- **超时**：`Script execute timeout after [N] seconds`，脚本被中断。
- **池满**：HTTP 429 `Script execute rejected: too many concurrent scripts`——并发脚本超过线程池与队列，稍后重试或调池参数。

## 运行方式与配置

| 项 | 缺省 | 配置 |
|---|---|---|
| 沙箱 | 开 | `DATAPOLY_SCRIPT_SANDBOX_ENABLED`（escape hatch，关闭后不再有白名单；不要在生产关闭） |
| 全局超时 | 60 秒 | `DATAPOLY_SCRIPT_TIMEOUT_SECONDS` |
| 按接口超时 | 空=全局 | 「接口配置」页签「脚本超时(秒)」，1~86400 |
| 线程池 | CPU 数 / 2×CPU / 队列 256 | `DATAPOLY_SCRIPT_POOL_CORE_SIZE` / `DATAPOLY_SCRIPT_POOL_MAX_SIZE` / `DATAPOLY_SCRIPT_QUEUE_CAPACITY` |
| 编译缓存 | 256 条 | `DATAPOLY_SCRIPT_CACHE_SIZE`，0 = 每次执行都重新编译 |
| 脚本长度上限 | 65,535 字节 | `DATAPOLY_SCRIPT_MAX_LENGTH`（UTF-8 字节），0 = 不限 |
| 指标 | — | executor 管理端口 `/actuator/metrics`：`datapoly.script.compile{result=hit\|miss\|rejected}`、`datapoly.script.execute`（计时）、`datapoly.script.rejected`（池满 429）、`datapoly.script.timeout`；标签里没有脚本文本、参数值或接口名 |

脚本按文本只编译一次：之后的执行直接用缓存的编译产物，改了脚本文本就是另一个条目，回滚到旧版本无需任何失效处理。脚本在独立线程池里执行，超时取消、事务清理都在线程池线程上完成；trace id 随请求带进日志。
