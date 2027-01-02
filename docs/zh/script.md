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

3. 编辑器的补全与悬停：输入 `db.` 列出模块方法（签名在提示里）；`import ` 后列白名单包、再列包里的 public 类；`Math.` / `BigDecimal.` 后列类的 public 成员；SQL 字符串里 `#{` 后列接口声明的入参；裸词先提脚本里已声明的局部变量（`def`、赋值、循环变量、闭包参数），再提模块与 Groovy 关键字。**不做类型推断**——`def x = …` 变量的成员不提示。悬停在模块方法、`db.table` 链式方法（`.eq(` 等）和白名单类名上显示签名、返回类型与说明。点「校验」（或保存）：脚本会在沙箱下**编译但不执行**，有语法错误或用了白名单之外的东西会直接报出行号与原因（编辑器边写边校验，停顿 500 ms 后把结果显示为诊断）。编辑器上方的标签行有「SQL 片段」（MyBatis 标签，用于 `db.*` 的 SQL 字符串）与「Groovy 片段」（事务模板、http 调用、log/json 用法、分页查询）两组，点即在光标处插入；「放大」把编辑器铺满视口，Esc 或「还原」退出。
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
| `db.selectValue(sqlOrXml)` | 同上 | 首行首列的值（驱动原生类型：`Integer` / `Long` / `BigDecimal` / `String` / 日期…），没有则 `null` | 取单个值：`count(*)`、`max(price)` 之类；多行取第一行 |
| `db.selectInt(sqlOrXml)` | 同上 | `Integer`，没有则 `null` | `selectValue` 的整数版：列不是整数类型（小数、文本、日期）报参数错误，不会悄悄变 0 |
| `db.page(sqlOrXml)` | 同上 | `List<Map>` | 分页查询，分页参数来自请求（apiPageNum/apiPageSize） |
| `db.page(sqlOrXml, bindings, page, size)` | bindings + 页码 + 每页条数 | `List<Map>` | **手动分页**：页码与条数由脚本给出（从 1 起；小于 1 或偏移溢出报参数错误），不再只看请求参数；`bindings` 可为 `null` |
| `db.insert(sqlOrXml)` | 同上 | `Map`（生成的主键） | 插入 |
| `db.update(sqlOrXml)` | 同上 | `int` 受影响行数 | 更新 |
| `db.delete(sqlOrXml)` | 同上 | `int` | 删除 |
| `db.batchUpdate(List<String>)` | SQL 列表 | `int` | 逐条批量执行，**不在同一事务内、非原子** |
| `db.batchUpdate(sqlOrXml, List<List> paramRows)` | 一条语句 + 多行参数 | `int` | **真批量**：单事务内原子，任一行失败整批回滚；在脚本事务内调用则并入外层事务 |
| `db.beginTx()` | — | `tx` | 开启事务，见下节 |
| `db.beginTx(Map options)` | `isolation` / `propagation` / `readOnly`，均可选 | `tx` | 按选项开启事务，非法值报参数错误 |
| `db.transaction { … }` | 闭包 | 闭包的返回值 | **事务模板**：开事务 → 跑闭包 → 提交；闭包抛出 `Throwable`（含 Error）则回滚并原样重抛。等价于下面的手写模板，不会忘记 commit |
| `db.transaction(Map options) { … }` | `db.beginTx(options)` 的选项 + 闭包 | 闭包的返回值 | 同上，按选项开事务 |
| `db.table(table)` | 表名（可带 `schema.`） | `DbTable` | **单表链式 DSL**，见下文「单表 DSL」 |
| `db.call(sql)` / `db.call(sql, bindings)` / `db.call(sql, bindings, options)` | 存储过程调用文本 | `Map`：`{out, updateCounts, results}` | **存储过程**，见下文「存储过程」 |

`selectValue / selectInt / page(手动) / call` 也都带 `bindings` 重载，语义同上：`#{name}` 先从 bindings 取、再从请求参数取。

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

上面手写的「开事务 → try → commit → catch → rollback → 重抛」就是 `db.transaction { … }` 做的事，直接用它：

```groovy
// 闭包里的 db.* 与 db.batchUpdate(sql, rows) 都在同一事务内；闭包的返回值就是 transaction 的返回值
def moved = db.transaction {
    db.update('update t_account set balance = balance - #{amount} where id = #{id}')
    db.update('insert into t_flow(account_id, amount) values (#{id}, #{amount})')
    return db.selectValue('select balance from t_account where id = #{id}')
}
// 按选项：
def n = db.transaction([isolation: 'SERIALIZABLE', readOnly: true]) {
    return db.selectInt('select count(*) from t_account')
}
```

闭包自己再 `db.beginTx()` 留下的事务，仍由脚本结束时的清理回滚（兜底不变）。

### 单表 DSL：`db.table(name)`

不想为一条单表查询拼 SQL 时，用链式 DSL：`db.table('t_user')` 返回 `DbTable`，`where()` 起一条**新的**条件链（同一个 `DbTable` 多次 `where()` 互不累积条件），比较方法都带一个 `boolean condition` 前置重载——`false` 时该条件不拼（相当于 MyBatis 的 `<if test>`）：

```groovy
// 查：按条件取一行 / 多行 / 计数 / 是否存在 / 分页
def user = db.table('t_user').where().eq('id', id).selectOne()
def rows  = db.table('t_user').where().eq('status', 'active', status != null)
                            .like('name', "%${kw}%", kw != null)
                            .in('dept_id', deptIds, deptIds != null)
                            .orderByDesc('created_at').select('id', 'name', 'created_at')
def total = db.table('t_user').where().eq('status', 'active').count()
def any   = db.table('t_user').where().isNull('deleted_at').exists()
def page  = db.table('t_user').orderBy('id').page(2, 20)          // 脚本给页码；page() 则取请求的 apiPageNum/apiPageSize

// 条件连接：默认 AND；or() 让下一个条件用 OR；and { … } / or { … } 嵌套一组
// （平铺的 a OR b AND c 按数据库优先级是 a OR (b AND c)，要另一种读法就用括号组）
def either = db.table('t_user').where().eq('dept', 'a').or().eq('dept', 'b')
def nested = db.table('t_user').where().gt('age', 20).and { eq('name', 'dan').or().eq('name', 'alice') }.select()

// 写
 def keys    = db.table('t_user').insert([name: 'dan', age: 1])                 // 返回生成的主键（同 db.insert）
 def n       = db.table('t_user').batchInsert([[name: 'a', age: 1], [name: 'b', age: 2]]) // 真批量，原子；各行同列
 def updated = db.table('t_user').where().eq('name', 'dan').update([age: 9])      // null 与空串默认不写；update(row, true) 才写
 def deleted = db.table('t_user').where().eq('name', 'dan').delete()
 def saved   = db.table('t_user').save([id: id, name: 'dan', age: 2])      // 按主键插入或更新：[action: insert|update, key: id, rows: n]
```

`save(row[, primary])` 的主键列：给了就用给的；没给则取**数据库声明的主键**（按连接池与表缓存一次）——复合主键、或没有主键又没给列名时拒绝；行里必须带主键值（列名大小写可与数据库的不同）。存在则按主键更新其它列（空值同 `update` 跳过），不存在则整行插入；并发下插入撞上唯一键会改为一次更新。链上的条件对 `save` 无效（它按键查行），带条件的链会被拒绝。

比较方法：`eq / ne / lt / lte / gt / gte / like / notLike / in / notIn / isNull / isNotNull`（`in` 接单个值或 List；**空 List 的 `in` 不匹配任何行、`notIn` 匹配全部**）。子句：`orderBy(col)` / `orderBy(col, 'ASC'|'DESC')` / `orderByDesc(col)` / `groupBy(col)`。

**安全**：表名与列名只接受普通标识符（字母、数字、下划线，可带一个 `.`）——`db.table('x').where().eq('id; drop table user', 1)` 在拼 SQL 之前就报参数错误；值一律走 `?` 绑定。`update` / `delete` **没有条件时拒绝执行**（整表写必须显式 `where().eq(...)`，或故意用 `db.update(sql)`）。`DebugExecuteLogger` 与 `print-sql-log` 的行为与其它 `db.*` 相同（方法名形如 `db.table.select`）。

### 存储过程：`db.call(sql[, bindings][, options])`

```groovy
// 只有 IN 参数：与其它 db 方法一样用 #{} 绑定（或直接写 ?，模板不碰裸 ?）
def r = db.call('{call dp_double(#{n})}', [n: 21])
// r = [out: [:], updateCounts: [-1], results: [[[DP_DOUBLE: 42]]]]

// 带 OUT / INOUT：在 options.registerOut 里声明——index 是该 ? 在文本里的序号（从 1 起），
// sqlType 是 java.sql.Types 的常量名（VARCHAR / INTEGER / DECIMAL / DATE …，缺省 VARCHAR）
def r = db.call('{call dp_double(#{n}, ?)}', [n: 21], [registerOut: [[index: 2, sqlType: 'INTEGER']]])
// r.out[2] == 42；被声明的 ? 不绑值，其余 ? 按顺序取 #{} 的值
```

返回 `{out, updateCounts, results}`：`out` 是声明的 OUT 参数按序号取值（驱动原生对象）；`updateCounts` 是过程执行的每条语句的影响行数（返回结果集的那条记 -1）；`results` 是它回答的每个结果集（与 `selectAll` 同款行）。调用的**写法随驱动**：MySQL 是 `{call proc(?, ?)}`，PostgreSQL 是 `call proc(?, ?)` 或 `select func(?, ?)`，不做方言翻译。IN 占位符数与 `#{}` 给出的值数不一致时报参数错误；`?` 在引号里是文本不算占位符，在注释里则算（驱动不解析注释，`#{}` 模板也不解析）。options 里除 `registerOut` 外的键报参数错误。


### `fn`——共享函数

接口脚本可以调用管理员在「脚本函数」里登记的共享 Groovy 函数（有 R 权限即可调用；创建/修改要在权限矩阵里授予 `SCRIPT_FUNCTION` 的 C/U/D）：

```groovy
def doubled = fn.double(3)          // 按声明的顺序传参
def total   = fn.sum([a: 1, b: 2])  // 或按名传参（一个 Map）
def names   = fn.names()           // 可调用的函数名
```

| 方法 | 说明 |
|---|---|
| `fn.<name>(args...)` | 调用共享函数；参数按声明顺序绑定，或用一个 Map 按名绑定。必填参数缺失（或传 `null`）报参数错误；可选参数缺省取声明的默认值（按声明的类型转换），没有默认值为 `null`；多传、传了未声明的名字、类型装不下的值都报参数错误并点名函数 |
| `fn.names()` | 可调用的函数名（已启用且编译通过的） |
| `fn.all()` | 每个函数的声明 `{name, description, returns, parameters[]}` |

**函数在当前线程内联运行**，拿到的是**调用方的同一组模块实例**（`db`/`tx`/`http`/`req`/`log`…）：函数里的 `db.*` 与调用方同一事务、同一连接，SQL 与 `print` 进同一份调试记录与执行轨迹。函数**只看自己的参数 + 模块 + `fn`**——调用方的请求参数与局部变量不继承（函数读请求用 `req`）。递归（含互相递归）受调用深度上限 8 约束，超过报错并点名调用链。编译不过的函数（保存时会被拒；存量数据被改坏时）调用时报错点名函数与行号，不在 `fn.names()` 里；被禁用的函数等同不存在。服务里每 10 秒（`DATAPOLY_SCRIPT_FUNCTION_REFRESH_SECONDS`）重载一次，改完最多 10 秒生效。

### `ds`——其它数据源

| 方法 | 参数 | 返回 | 说明 |
|---|---|---|---|
| `ds.getDB(id)` | 数据源 ID | `db` 同款模块 | 换库查询，方法与 `db` 相同 |
| `ds.getDB(name)` | 数据源名称（唯一） | `db` 同款模块 | 同上，按名取库 |

### `req`——请求参数与请求本身

| 方法 | 说明 |
|---|---|
| `req.setParam(name, value)` | 新增/覆盖参数，之后的 `#{name}` 绑定取新值 |
| `req.getParam(name)` | 读参数，请求没带则为 `null` |
| `req.hasParam(name)` | 请求是否带了该参数（值为 `null` 也算带了） |
| `req.getHeader(name)` | 请求头的第一个值，没带则为 `null`；**拒绝名单**里的头（`Authorization`、`Cookie`、`X-DATAPOLY-` 前缀的全部内部头，以及 `datapoly.script.req.blocked-headers` 配置追加的）也回答 `null`，并在服务端日志 WARN 一次（每次执行一次，不逐次刷） |
| `req.getHeaderValues(name)` | 请求头的全部值（同名多值按顺序），没带或被拒绝则为空列表 |
| `req.hasHeader(name)` | 是否带了该头；被拒绝的头恒为 `false`（名单不可探测） |
| `req.getHeaderNames()` | 可读的请求头名列表（按顺序；拒绝名单里的不在其中） |
| `req.getBody()` | 请求体按 Content-Type 解析出的**原始** Map / List（声明的入参挑值之前）；GET 或无可解析体为 `null`；**调试时**等于参数表；multipart 请求下是**字段表**（不含文件） |
| `req.getFile(name)` | `multipart/form-data` 请求里该字段名下的**第一个文件**（见下文「文件上传」），没有则 `null`；非 multipart 请求与调试时恒 `null` |
| `req.getFiles(name)` | 该字段名下的全部文件（按上传顺序），没有则空列表；非 multipart 请求与调试时为空 |
| `req.getHttpMethod()` | HTTP 方法（大写 `GET` / `POST` …）；调试时 `null`。叫 `getHttpMethod` 而不是 `getMethod`——后者是沙箱按名拒绝的反射入口 |
| `req.getContentType()` | 请求的 Content-Type，没带为 `null`；调试时 `null` |
| `req.getClientIp()` | 客户端地址：经网关时取网关写入的 `X-DATAPOLY-Client-IP`，否则是对端地址；调试时 `null`。**只作展示/审计，不作访问控制**（直连 executor 的请求可以随便写这个头） |
| `req.getRemoteAddr()` | 对端地址（经网关时是网关自身）；调试时 `null` |

拒绝名单缺省：`Authorization`、`Cookie`、`X-DATAPOLY-*`（覆盖 Trace-Id / Client-IP / Gateway-Token）。可用 `DATAPOLY_SCRIPT_REQ_BLOCKED_HEADERS`（逗号分隔）追加，支持 `name` 精确与 `prefix*` 前缀两种写法、大小写不敏感。凭证只留在网关与过滤器之间，脚本读不到。

**文件上传**：接口的 Content-Type 选 `multipart/form-data` 时，表单字段与 `application/x-www-form-urlencoded` 一样进参数表（按声明的入参绑定），文件 part **不进参数表**，脚本经 `req.getFile(name)` / `req.getFiles(name)` 读：

```groovy
def f = req.getFile('f')                       // 该字段名下的第一个文件；没有则 null
if (f == null) { resp.exit(4000, '缺少文件 f'); return }
def n = req.getFiles('f').size()                 // 同名字段上传了几个
return [name: f.name, filename: f.filename, type: f.contentType, size: f.size,
        n: f.bytes().length, text: f.text(), gbk: f.text('GBK')]
```

| 属性 / 方法 | 说明 |
|---|---|
| `name` / `filename` / `contentType` / `size` | 字段名、客户端提交的文件名（只作展示，不作路径）、类型、字节数 |
| `bytes()` | 全部内容（副本，改它不影响文件） |
| `text()` / `text(charset)` | UTF-8 或指定字符集的文本（未知字符集报参数错误） |

文件在解析请求时**一次性读进内存**：没有流、没有 `transferTo`、不碰文件系统，`toString()` 不带内容（它会进调试面板与日志）。**两级上限**：容器级取 executor 的 `spring.servlet.multipart.max-file-size` / `max-request-size`（缺省 10MB / 20MB，环境变量 `DATAPOLY_UPLOAD_MAX_FILE_SIZE` / `DATAPOLY_UPLOAD_MAX_REQUEST_SIZE`），超出由容器拒绝、接口回 400；脚本级是全部文件读进内存的总量 `DATAPOLY_SCRIPT_REQ_MAX_FILE_BYTES`（缺省 10MB，≤0 不设脚本侧上限），超出同样回 400，且**在接口逻辑运行之前**拒绝。调试抽屉没有上传（经网关 curl 验证）：

```bash
curl -X POST "$GATEWAY/api/demo" -H "Authorization: Bearer <APP_TOKEN>" -F 'name=alice' -F 'f=@a.csv'
```


### `resp`——脚本决定响应

脚本可以决定自己的响应怎么写（每次执行独立，互不影响）。所有方法只**记录**，脚本跑完后由 executor 写出：

| 方法 | 说明 |
|---|---|
| `resp.exit(code, message[, data])` | 以脚本自定义的**业务码**结束响应：响应体为 `{code, message, data}`，HTTP 状态码不变（200，除非 `resp.status` 设过）。**不抛异常**——服务端日志不记 ERROR 堆栈、不计失败告警。系统自己的码是 0（成功）与 1xxx（`ResponseErrorCode`），脚本的业务码建议从 **4000** 起。调用后脚本继续执行，通常紧跟 `return` |
| `resp.text(body[, contentType])` | 用原始文本体替代序列化结果（缺省 `text/plain; charset=UTF-8`）。**不进接口的响应缓存** |
| `resp.redirect(url[, status=302])` | 重定向替代序列化结果，状态码只能 300–308。**不进响应缓存** |
| `resp.download(bytes \| text, filename[, contentType])` | 以**文件下载**替代序列化结果：`Content-Disposition: attachment`，文件名只取最后一段路径、去掉控制字符与引号（空则为 `download`），非 ASCII 名另按 RFC 5987 给 `filename*`；内容类型缺省 `application/octet-stream`（两参的文本写法为 `text/plain; charset=UTF-8`）。内容整体在内存里，一次最多 `DATAPOLY_SCRIPT_RESP_MAX_DOWNLOAD_BYTES`（缺省 10MB，≤0 不限），超出报参数错误。**不进响应缓存**。来源都是脚本拿得到的：`req.getFile('f').bytes()`、`http…expectBytes()` 的二进制体、BLOB 列、拼出来的文本/CSV |
| `resp.status(code)` | HTTP 状态码（100–599，最后一次生效）。脚本自设的非 2xx **是脚本自己的回答**：访问记录带该状态码，但**不触发失败告警**（异常逃出脚本才会） |
| `resp.header(name, value)` | 加响应头（同名第二个值替换第一个）；容器管的 `Content-Length` / `Transfer-Encoding` / `Host` / `Connection` 被拒绝（返回 `false`、WARN 一次） |

```groovy
// 业务码：余额不足
def balance = db.selectValue('select balance from t_account where id = #{id}')
if (balance < amount) {
    resp.exit(4001, '余额不足', [balance: balance, required: amount])
    return
}
return [ok: true]

// 原始体 / 重定向 / 头
resp.header('X-Trace-Id', 'abc')
resp.text('<xml><ok/></xml>', 'application/xml; charset=UTF-8')
// 或
resp.redirect('/login?next=%2Fx', 307)
```

调试抽屉执行后多一个「响应」页签，显示脚本决定的类型 / 状态码 / 响应头 / 业务码 / 原始体前 4 KB。带 `text` / `redirect` 的响应每次都重新执行脚本（不进缓存），所以副作用（如扣款）不要写在这类响应的脚本里依赖缓存。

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

### `xml` — XML

`xml.parse(text)` 把 XML 读成 Map/List（`@属性`、重复子元素→List、`#text`）；拒绝 DTD/XXE；限 64 层、10 万元素、10 MB。

| `xml.parse(text)` | Map / List |

### `yaml`——YAML 解析

`yaml.parse(text)` 把 YAML 读成按文档顺序的 Map / List：整数为 Integer / Long / BigInteger，小数为 BigDecimal（按文本，不走 Double），时间戳为 Date，`yes/no/on/off` 为布尔（YAML 1.1），加引号的标量是字符串；多文档成 List；`null` 文本返回 `null`。`yaml.stringify(obj)` 写成单行流式 YAML（GString 转字符串、BigDecimal 保留 scale）。

| 方法 | 说明 |
|---|---|
| `yaml.parse(text)` | YAML 文本 → Map / List |
| `yaml.stringify(obj)` | Map / List / 标量 → 单行 YAML |

**安全**：snakeyaml 的 `SafeConstructor`——重复键、全局 tag（`!!com.x.Class`）、超过 50 个集合别名（锚点炸弹）、深于 50 层、超过 10 MB 均报参数错误；别名是副本而非共享容器。`org.yaml.snakeyaml` 不在沙箱白名单里。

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

## 后置脚本（SQL / GraphQL 接口）

SQL 与 GraphQL 引擎的接口可以配一段 Groovy「后置脚本」（「接口配置」页签，仅这两个引擎显示；与 SCRIPT 引擎同一套编辑器：校验、补全、片段）：引擎拿到结果之后、**写响应缓存之前**运行，拿得到全部模块（`req`/`resp`/`db`/`fn`…）与请求参数，引擎结果绑定在变量 `result` 上——它是脚本变量而不是请求参数，`req.hasParam('result')` 为 `false`，请求里真有叫 `result` 的参数也不受影响。

```groovy
// 脱敏：返回非 null 值就替换结果
return result.collect { row -> row + [phone: String.valueOf(row.phone).replaceAll('(\\d{3})\\d{4}(\\d{4})', '$1****$2')] }
```

- **替换语义**：脚本**返回值非 `null` 则替换结果，`null` 则保持原结果**——忘写 `return` 不会把结果变成 `null`。注意 Groovy 的口径：**声明的值是初始化式**，末行写 `def x = 1` 会把结果替换成 `1`；末行是循环、裸 `return`、未命中的 `if` 才是「无值」。
- **`resp` 决定响应**：`resp.exit(code, message[, data])` 以业务码结束（「余额不足」一类校验），`resp.text` / `resp.redirect` 用原始体或重定向替代结果，`resp.status` / `resp.header` 叠加在引擎结果之上——与 SCRIPT 引擎同一套含义；SQL/GraphQL 引擎本身不会产生这些决定，所以不存在冲突。
- **缓存**：响应缓存保存的是**替换后**的值（命中即脱敏值）；`resp.exit` 与原始体 / 重定向的响应不进缓存。
- **校验**：保存、更新、导入、发布都在沙箱下编译后置脚本（与 SCRIPT 引擎同一判据，拒绝时带行列）；SCRIPT 引擎的接口忽略该列（它的结果本来就是脚本给的，不校验也不运行）。
- **调试**：调试抽屉把编辑器里的后置脚本一并带上（`postScript`），结果与线上一致；运行时失败落在后置脚本的行时，响应的 `errorSource` 为 `post`，页面把该行标在**后置脚本编辑器**里。执行轨迹不覆盖后置脚本（候选）。
- **传递**：随保存、详情、导入导出与管理 MCP `dp_api_create/update` 的 `postScript` 一起传递；整行替换，留空即清空。

## 执行轨迹（调试）

调试抽屉对 SCRIPT 接口多一个「轨迹」页签：执行时脚本**每条语句执行前**都会记一条 `step{行号}`，SQL/`print`/`log` 记录按顺序夹在其中，所以能看到脚本走了哪些行、每行几次、每一步跑了什么 SQL——**脚本不会暂停**（没有断点、没有变量快照，那是下个版本的事），按接口超时跑完。

- **怎么开**：打开调试抽屉时自动建一个调试会话（`POST {V1}/assignment/debug/session`），执行请求带上 `debugSessionId`；事件**优先走 SSE 事件流**（第三轮 C3）——抽屉先取一张一次性票据（`POST …/events/ticket`，30 秒内单次有效），再以 `GET …/events/stream?ticket=…&after=<seq>` 打开 `EventSource`（EventSource 带不了会话头，票据就是它的鉴权；事件即到即推，`id` 为 seq，断线按 `Last-Event-ID`/`after` 续传，每 15 秒一行 keep-alive，终态后服务端结束流）；流打开失败就换票据重开至多两次，再退回每 500 ms 读一次 `GET …/events?seq=N` 的轮询。不传 id 的调试与现状完全一致（不建会话、不注入钩子）。一个会话只服务一次运行；会话只对打开它的用户可见。manager 前的反向代理须对该路径关闭缓冲（见 build-deploy.md）。
- **能看什么**：按时间顺序的行号列表，**连续同一行聚合为「第 N 行 ×M」**（循环次数一眼可见）；点一条在编辑器里高亮该行（带底色的行标记，随文本编辑移动）；运行中编辑器跟着最后一步走，结束后停在最后一步（失败则停在出错行）；日志视图按 SQL / 输出 / log / 错误筛选，SQL 带参数与耗时。事件环缓冲 2000 条，超出时最早的被覆盖、顶部提示。
- **停止**：运行中点「停止」取消该次执行（脚本线程在下个循环/休眠处被中断），响应是 `Script execute stopped`，状态显示「已停止」。关闭抽屉等同停止。
- **它是什么**：钩子只在**调试编译**里——`ScriptCompiler.compile(text, true)` 在每条语句前注入 `__dp.step(line)`，产物进独立缓存（`DATAPOLY_SCRIPT_DEBUG_CACHE_SIZE`，缺省 32，key 前缀 `D`），生产编译与生产缓存不受影响；沙箱对调试编译的拒绝与生产完全一致（同一套检查看到注入后的 AST）。脚本声明的类内部不注入（它们看不到脚本的 binding，在轨迹里如模块调用一样不可见）。**范围**：只有 SCRIPT 引擎的接口开调试会话；SQL/GraphQL 接口的后置脚本不进轨迹（候选）。轨迹跑的是调试执行的那份文本（编辑器里的），事件不含脚本文本，SQL 参数与 `print` 内容与调试日志同一敏感级别，**不落服务端日志**。
- **指标与日志**：`datapoly.script.debug.session{result=done|stopped|failed}`、`datapoly.script.debug.steps`（钩子触发次数）；会话开始/结束各一行 DEBUG（会话 id、状态、事件数、耗时，不含用户与内容）。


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

- **保存即校验**：保存、更新、导入、发布都会在沙箱下编译脚本（SQL/GraphQL 接口的**后置脚本**同样编译，同一判据）；编译不过或被沙箱拒绝，操作被拒绝（参数错误），消息带**行、列与原因**。更新是整行替换，所以存量脚本已不能编译的接口，必须先修好脚本才能做别的修改。
- **校验按钮 / `POST {V1}/assignment/script/validate`**：只编译不执行，返回 `ok` 与诊断列表（行、列、原因、是否沙箱拒绝）。管理 MCP 的 `dp_api_validate_script` 相同。
- **拒绝的文本**形如 `Script sandbox rejected method ['ls'.execute()]: only the script modules and the allowed JDK/Groovy types are available to scripts`，方括号里是被拒绝的表达式，前面的词是拒绝的类别（type / method / property / receiver type … / annotation / import）。
- **长度上限**：脚本以 UTF-8 字节计不得超过 `DATAPOLY_SCRIPT_MAX_LENGTH`（缺省 65,535，即 `DATAPOLY_API_CONTEXT.sql_text` 这一 MySQL `text` 列的宽度——再长也存不进去）。超限的脚本在编译入口就拒绝（参数错误，消息带字节数与上限），编辑器 lint 显示为一条诊断；超过上限的文本连解析都不会解析，以免每次保存、调试、调用都在编译上被拖垮。0 = 不限。
- **运行时失败的行号**：脚本在跑的时候抛了异常（或某个模块调用失败），调试响应里带 `errorLine`——失败来自脚本类（含闭包，闭包是脚本类的内部类）的第一个堆栈帧所在的行；模块内部失败（如 SQL 语法错）落在**调用它的那一行**。编辑器把该行标成错误（与编译诊断同一条渲染链，`source: runtime`，下一次校验替换）；响应里的 `errorSource`（`script` / `post`）说明失败来自接口脚本还是后置脚本，标在对应的那一个编辑器里。服务端日志同时 WARN 一行 `Script failed at run time (api=…, line=N): 异常类名`，不带脚本文本。线上响应的 message 不变（仍是通用码）。
- **内容检索**：接口列表的搜索区多了「按脚本/SQL 内容检索」输入与引擎下拉，`POST {V1}/assignment/search-content {keyword, engine?}` 对 `DATAPOLY_API_CONTEXT.sql_text` 做字面 `LIKE`（`%` / `_` 按字面；转义符是 `!`，MySQL 与 PG 读法一致），命中按接口列出首处匹配所在行与前 80 字符，点一条打开接口详情。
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
| 调试编译缓存 | 32 条 | `DATAPOLY_SCRIPT_DEBUG_CACHE_SIZE`：调试会话编译的脚本（每条语句前带 `__dp.step(line)`）单独缓存，key 前缀 `D`，与生产缓存互不可见 |
| 脚本长度上限 | 65,535 字节 | `DATAPOLY_SCRIPT_MAX_LENGTH`（UTF-8 字节），0 = 不限 |
| 函数重载间隔 | 10 秒 | `DATAPOLY_SCRIPT_FUNCTION_REFRESH_SECONDS`：manager/executor 各自重载共享函数（`fn` 模块）的间隔 |
| `req` 拒绝名单 | `Authorization`, `Cookie`, `X-DATAPOLY-*` | `DATAPOLY_SCRIPT_REQ_BLOCKED_HEADERS`（逗号分隔，`name` 或 `prefix*`），在缺省之上追加 |
| 上传上限（容器级） | 10MB / 20MB | executor `spring.servlet.multipart.max-file-size` / `max-request-size`（env `DATAPOLY_UPLOAD_MAX_FILE_SIZE` / `DATAPOLY_UPLOAD_MAX_REQUEST_SIZE`）；超出由容器拒绝、接口回 400 |
| 上传上限（脚本级） | 10MB 总量 | `DATAPOLY_SCRIPT_REQ_MAX_FILE_BYTES`：一次请求里全部文件读进内存的总量，超出回 400 且在接口逻辑之前拒绝；≤0 不设脚本侧上限 |
| 后置脚本 | 无 | SQL/GraphQL 接口「接口配置」页签的「后置脚本」：引擎出结果后、写缓存前运行，非 null 返回值替换结果 |
| 下载上限 | 10MB | `DATAPOLY_SCRIPT_RESP_MAX_DOWNLOAD_BYTES`：一次 `resp.download` 在内存里的字节上限，超出报参数错误；≤0 不限（executor 缺省 10MB，env `DATAPOLY_SCRIPT_RESP_MAX_DOWNLOAD_BYTES`） |
| 指标 | — | executor 管理端口 `/actuator/metrics`：`datapoly.script.compile{result=hit\|miss\|rejected}`、`datapoly.script.execute`（计时）、`datapoly.script.rejected`（池满 429）、`datapoly.script.timeout`、`datapoly.script.debug.session{result=done\|stopped\|failed}`、`datapoly.script.debug.steps`；标签里没有脚本文本、参数值、接口名或会话 id |

脚本按文本只编译一次：之后的执行直接用缓存的编译产物，改了脚本文本就是另一个条目，回滚到旧版本无需任何失效处理。脚本在独立线程池里执行，超时取消、事务清理都在线程池线程上完成；trace id 随请求带进日志。
