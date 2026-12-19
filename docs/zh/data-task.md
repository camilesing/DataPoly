# 异步数据任务（DataTask）使用指南

语言: [简体中文](data-task.md) [English](../en/data-task.md)

DataTask 把"一段配置好的 SQL 查询 + 出参整形规则 + 一个投递目的地"变成**异步作业**：提交后立刻拿到
`jobId`，executor 侧后台 worker 认领执行，结果流式整形后交给**外部扩展实现的投递组件（sink）**——转存
xlsx 上传对象存储、写入消息队列、生成 CSV 文件等。框架本身只负责定义管理、调度抢占、进度心跳、状态机与
完成事件，**仓库内置零个投递实现**，一切目的地都通过 [第 5 节](#5编写并注册投递目的地sink) 的 SPI 接入。

> 本文是完整教程；`usage.md` 的「异步数据任务」章节保留为速查表。

## 1、它解决什么问题

同步 API 适合小结果集、低延迟交互；当查询要跑几分钟、结果要落成文件/进消息队列、或消费方是后台系统时，
同步等待不再合适。DataTask 面向这类场景：

- **异步提交、轮询结果**：提交即返回 `jobId`，执行记录可查进度（已投递行数）与终态。
- **结果整形内建**：命名策略（驼峰/下划线/大小写）、列别名、列顺序/裁剪、类型格式化在投递前统一完成，
  sink 拿到的永远是"最终形态"的列头与单元格。
- **目的地可插拔**：投递逻辑不在框架里，由部署方按需扩展，互不干扰。
- **与现有部署模型一致**：manager 负责定义与记录 CRUD，executor 负责执行，两者之间**不新增任何 HTTP
  直连**——worker 直接轮询元库抢占任务（事务内把 PENDING 行条件翻转为 RUNNING，只认领翻转成功的行；
  不依赖 `FOR UPDATE SKIP LOCKED`，MySQL 5.7 也可用），多 executor 天然分担且不会重复投递。
- **可靠性兜底**：运行租约 + 失联回收（reaper）、行数上限、语句超时、协作式取消。

整体时序：

```text
调用方                  manager                    executor worker
  │ POST /submit ───────▶ 校验 + 参数绑定 + 定义快照
  │ ◀── jobId ──────────        │
  │                       DATAPOLY_DATA_TASK_JOB (PENDING)
  │                                    │ 事务内条件翻转 PENDING → RUNNING（只认领翻转成功的行）
  │                                    │ 渲染 SQL → 流式读取 → 列整形 → sink 会话分批投递
  │                                    │ （周期心跳：刷新 total_rows / 续租 / 检查取消，阻塞中的语句直接 cancel）
  │ GET /job/{id} ───────▶ SUCCESS + artifactUri ◀── sink.complete() 回传产物描述
  │        （终态时发布 DataTaskEvent：执行它的 executor，或排队中被取消时处理取消的 manager）
```

## 2、前置条件

| 条件 | 说明 |
| --- | --- |
| 服务已部署 | 三服务经 Eureka 互联、gateway（默认 `8091`）是唯一对外入口；executor 与 manager 不对外发布端口，下文所有请求都经 gateway |
| 登录态 | manager 统一鉴权，请求需带 `Authorization: Bearer <token>`；出厂演示账号 `admin/DataPoly@123456` **仅限演示，正式部署必须修改** |
| 已注册数据源 | 任务定义引用 `datasourceId`，需先在管理端登记目标库（含账号权限） |
| 元库迁移 | `log-v1.1.0`（`DATAPOLY_DATA_TASK_DEF` / `DATAPOLY_DATA_TASK_JOB` 两表，MySQL/PG 双份 DDL）由 manager 启动时经 Liquibase 自动执行，无需手工操作 |
| executor worker | 默认启用（`datapoly.data-task.enabled=true`）；若被显式关闭则任务一直排队，见[第 6 节](#6worker-配置参考) |
| 投递实现 | 至少一个 sink 扩展 jar 已部署到**每个 executor** 的 classpath（[第 5 节](#5编写并注册投递目的地sink)），否则任务执行到投递一步会以 `datatask.sink.unknown` 失败 |

## 3、核心概念

| 概念 | 说明 |
| --- | --- |
| 任务定义 definition | 一条 SQL（单语句，支持 MyBatis 动态标签与 `#{}` 占位符）、入参声明（与 API 配置同一套 `ItemParam` 模型）、出参整形规则、投递目标（`sinkType` + 私有配置 `sinkConfig`）；名称唯一，可启用/停用 |
| 执行记录 job | 每次提交产生一行；提交时对定义内容做**快照**，之后编辑甚至删除定义都不影响已排队/运行中的任务；记录状态、已投递行数、取消标记、产物地址、失败原因、执行节点等 |
| worker | executor 进程内可开关的后台角色：事务内把 PENDING 记录条件翻转为 RUNNING（`UPDATE … WHERE status = 'PENDING'`，只认领翻转成功的行；多节点安全，一个任务只被一个节点执行，不依赖 `FOR UPDATE SKIP LOCKED`），执行期间按 `flush-interval-ms` 心跳刷新行数，并由后台续租任务按 `lease-seconds/3` 续租；worker 失联（崩溃/网络分区）后，reaper 按 `lease_expire_at` 到期把其 RUNNING 任务记为 FAILED |
| 投递实现 sink | 实现 `com.cs.common.datatask.DataTaskSink` 的外部扩展，以 Spring Bean 或 `META-INF/services` 注册，任务定义按 `sinkType` 选择 |

**状态机**：`PENDING → RUNNING → SUCCESS | FAILED | CANCELED`，后三者为终态。

- 排队中（PENDING）取消立即生效，处理取消请求的节点（manager）随即发布 `CANCELED` 的 `DataTaskEvent`；
  运行中（RUNNING）取消是**协作式**的：取消请求置位 `cancel_requested`，worker 的数据流一侧在下一个进度心跳点
  （间隔 ≤ `flush-interval-ms`，默认 5 秒）识别后中止投递会话并记 CANCELED；阻塞在 `execute()`/`next()` 里的语句
  由后台续租任务直接调用 JDBC `Statement.cancel()`（检查间隔为 `lease-seconds/3`，最小 1 秒），不必等到下一个
  批次或语句超时。驱动不支持取消（抛异常或断开连接）时退回原有行为：最迟在下一个批次边界识别，断连导致的失败
  也记为 CANCELED，任务不会因此变成 FAILED。语句型投递（见第 5 节）的取消仍只在提交前拦得住。
- 非查询语句（INSERT/UPDATE/DELETE）在**提交执行**时同样支持，影响行数记入 `artifact_info.updateCount`；
  预览（试运行）是只读的，见第 4 节④。

**SQL 怎么写**：定义里的 SQL 仍按 MyBatis 动态 SQL 解析（动态标签、`#{}`/`${}` 占位符都照旧），但**不要求 XML/HTML 转义**——比较符与 `&` 照 SQL 的样子直接写：`amount <= 100`、`dt >= #{dt}`、`status <> 1`、`name like 'A&B%'`。算标记的只有动态标签，名字是固定的九个（`trim`、`where`、`set`、`foreach`、`if`、`choose`、`when`、`otherwise`、`bind`）、区分大小写、必须成对闭合；名字写错或没闭合会在保存/解析时指名报错（`</iff>`、`<IF>` 都在消息里）。转义只发生在交给解析器的那一步：**真正下发的语句就是你写的样子**，保存也不改写你的文本——编辑器里看到什么，库里就存什么。存量按转义写法保存的定义照常可用（`&lt;=`、`&gt;=`、`<![CDATA[ < ]]>` 与裸写法解析结果完全一致），要不要改成裸写由你决定。唯一需要转义的是字符串字面量里出现了标签名本身（`where tag = '<if>'` 写成 `where tag = '&lt;if>'`），SQL 注释里的 `<`、`&` 直接写即可。同一套规则也适用于接口配置的 SQL 与 Groovy 脚本的 `db` 模块。

**产物描述**：sink 完成时返回 `SinkOutcome{artifactUri, info}`，原样写回执行记录——`artifactUri` 是前端
消费产物所需的任何标识（下载地址、对象存储 key 等）；`artifactInfo` 另含引擎侧统计（`sinkType`、
`deliveredRows`、`truncated`、`updateCount` 等）与 sink 自定义字段的合并 JSON。

**参数枚举（可选）**：导出配置可把顶层标量/数组参数标记为枚举（`params[].isEnum`），服务端把候选值另存在
`DATAPOLY_DATA_TASK_PARAM_ENUM`，随 `GET {V1}/data-task/detail/{id}` 的 `enumValues` 返回——前端页面的
「执行/预览」弹窗对这些参数改为下拉选择（宿主 UI 不含数据任务页面，页面由前端扩展提供）；运行时仍走原来的
`DataTaskParamBinder` 绑定，枚举只改变取值来源，不改变参数类型规则。枚举配置是
`DATAPOLY_DATA_TASK_DEF.enum_config` 里的 JSON（保存接口的 `enumConfig` 字段），当前只支持两类键（未知键在保存时
报错）：

- `distinct_sql_<参数名>`：该参数的取值 SQL，必须是单条 SELECT，不能含 `#{}`/`${}` 或分号；
- `refresh_cron`：定时刷新表达式。秒必须是字面量 `0`、分必须是单个固定数字（最低每小时一次），
  支持 `@daily` 等宏；秒/分粒度的表达式（`*/5`、`0/5`、列表、区间）在保存时拒绝。

没有 `distinct_sql_*` 时，内置 SQL provider 从定义 SQL 的**第一个** `FROM` 取表、参数名作列，生成
`SELECT DISTINCT <参数> FROM <表> LIMIT 32`；数据源是 MaxCompute（ODPS）时再追加
`WHERE dt = (SELECT MAX(dt) FROM <表>)` 取最新分区（表没有 `dt` 或表名无法解析时，为该参数写
`distinct_sql_*` 覆盖）。数据源类型没有 `LIMIT` 子句（Oracle、SQL Server、DB2、Sybase）时默认 SQL 无法执行，
保存即报参数错误并要求为该参数写 `distinct_sql_*`（刷新时遇到同样明确报错，不会伪装成连接失败）。
`POST {V1}/data-task/enum/refresh`（仅管理员）执行一次取值：同一「数据源 + SQL 中写出的
schema/table」每分钟只允许一次（超限返回 429）；编辑已有配置时刷新成功即落库，新建页先展示、随保存落库
（`enumValues`：`null` = 不修改，空对象 = 清空）。
带枚举内容的保存（`isEnum` 参数，或非空的 `enumConfig`）同样仅限管理员，非管理员得到 403：否则持有 C/U 的
USER 可以借定时刷新让 manager 代为执行业务库查询，再从 `detail` 读回结果。
`refresh_cron` 由 manager 每分钟的 tick 判定到期，实际取值在**单线程池**里逐条执行（单条 SQL 超时默认 120 秒），
某个参数失败只记 WARN 并保留旧值。

取值来源是可替换的 SPI：`com.cs.common.datatask.DataTaskEnumValueProvider`（Spring Bean 或
`META-INF/services` 注册，照 `DataTaskSink` 的口径）。内置实现 `JdbcDataTaskEnumValueProvider` 的
`type()` 是 `sql`，只负责“执行 SQL 取数”；后续远程元数据实现只要能 `supports(request)` 就会被优先选中，
存储、节流、定时调度与前端都不用改。**同一个请求最多只能有一个非默认实现认领**：两个及以上同时 `supports`
会直接报错（fail-closed，与客户端认证实现的选法一致），不会按注册顺序悄悄取第一个；没有任何实现认领时才
回落内置 SQL provider。

## 4、端到端上手（curl）

以下示例假设 gateway 在 `http://localhost:8091`（docker-compose 默认），变量：

```bash
GW=http://localhost:8091
BASE=$GW/datapoly/manager/api/v1/data-task
```

**① 登录拿 token**（返回体取 `data.accessToken`）：

```bash
TOKEN=$(curl -s -X POST $GW/datapoly/manager/user/login \
  -H 'Content-Type: application/json' \
  -d '{"username": "admin", "password": "<你的口令>"}' | jq -r .data.accessToken)
AUTH="Authorization: Bearer $TOKEN"
```

**② 解析 SQL 入参**（可选；复用 API 配置同款解析器，返回占位符列表便于填写入参声明）：

```bash
curl -s -X POST "$BASE/parse?sql=SELECT%20order_id%2C%20amount%20FROM%20t_order%20WHERE%20dt%20%3E%3D%20%23%7Bdt%7D" -H "$AUTH"
```

**③ 创建任务定义**。示例：按日期导出已支付订单，列整形 + CSV 投递：

```bash
curl -s -X POST $BASE/create -H "$AUTH" -H 'Content-Type: application/json' -d '{
  "name": "paid-order-export",
  "description": "按日导出已支付订单",
  "datasourceId": 1,
  "sqlText": "SELECT order_id, order_no, amount, created_at FROM t_order WHERE created_at >= #{dt} AND status = #{status}",
  "params": [
    {"name": "dt", "type": "STRING", "location": "REQUEST_FORM", "required": true, "remark": "起始时间"},
    {"name": "status", "type": "STRING", "location": "REQUEST_FORM", "required": false, "defaultValue": "PAID"}
  ],
  "namingStrategy": "CAMEL_CASE",
  "columnAlias": {"amount": "orderAmount"},
  "columnOrder": ["orderNo", "orderId", "orderAmount", "createdAt"],
  "formatMap": [
    {"key": "TIMESTAMP", "value": "yyyy-MM-dd HH:mm:ss"},
    {"key": "BIG_DECIMAL", "value": "2"}
  ],
  "applyFormatToString": true,
  "maxRows": 50000,
  "sinkType": "csv",
  "sinkConfig": "{\"outputDir\": \"/data/exports\", \"fileNamePrefix\": \"orders\"}"
}'        # → data 为新定义 id，例如 1
```

要点：

- 入参声明字段与 API 配置一致：`name/type/location/isArray/required/defaultValue/remark`，`type` 取
  `LONG/DOUBLE/STRING/DATE/TIME/BOOLEAN/OBJECT`（OBJECT 需声明 `children`，支持嵌套 Map 或 `parent.sub`
  扁平键提交）；提交时按声明做必填校验与类型转换，未声明的多余入参被忽略；**提交了但转换失败的值一律报参数错误**（无论该参数
  是否必填，不会静默当作未提交）。
- 数组入参（`isArray=true`）接受 JSON 数组、序列化后的 JSON 数组字符串（如 `"[\"燕文\",\"顺友\"]"`）以及逗号
  分隔字符串（如 `"燕文,顺友"`）三种提交形式，元素仍逐项按声明类型转换。
- 整形顺序为**命名策略 → 别名 → 列顺序**：`columnAlias` 的 key 匹配命名策略转换**之后**的列名；
  `columnOrder` 给出输出列的顺序与子集，未列出的列被丢弃。
- `formatMap` 中日期/时间类型给格式串，`BIG_DECIMAL` 给小数位数（HALF_UP，默认 6）；
  `applyFormatToString=true` 时单元格按格式转为字符串投递，`false` 时 sink 收到原始 JDBC 对象。
- `sinkConfig` 是**字符串形式的 JSON**，结构由对应 sink 自定义，原样透传（见[第 5 节](#5编写并注册投递目的地sink)）。
- 默认值：`namingStrategy=CAMEL_CASE`、`dollarAllowed=false`、`enabled=true`。

**④ 试运行**（dry-run：同步执行并返回整形后的列与前 N 行，不建任务、不触碰 sink；**只读**——只接受单条以
`SELECT` 或 `WITH` 开头的查询，UPDATE/DELETE/INSERT/DDL，以及第一个分号之后还有内容的文本，都在连接业务数据源
之前被拒绝并返回 `ERROR_INVALID_ARGUMENT`；要执行写语句请走 ⑤ 提交执行）：

```bash
curl -s -X POST $BASE/preview -H "$AUTH" -H 'Content-Type: application/json' -d '{
  "defId": 1, "params": {"dt": "2026-01-01 00:00:00"}, "previewSize": 100
}'        # → data: {columns, rows, totalPreviewed, truncated}；previewSize 默认 50、上限 200
```

**⑤ 提交执行**：

```bash
curl -s -X POST $BASE/submit -H "$AUTH" -H 'Content-Type: application/json' -d '{
  "defId": 1, "params": {"dt": "2026-01-01 00:00:00"}
}'        # → data 为 jobId，例如 1001
```

**⑥ 轮询执行记录**至终态：

```bash
curl -s $BASE/job/1001 -H "$AUTH"
# data.status: PENDING → RUNNING → SUCCESS
# 终态示例：status=SUCCESS, totalRows=3281, artifactUri=file:///data/exports/orders-1001.csv,
#           artifactInfo={"sinkType":"csv","deliveredRows":3281,"truncated":false,...}
```

其余接口：`POST /list`（定义分页，`{page, size, searchText}`）、`GET /detail/{id}`、`DELETE /delete/{id}`
（存在 PENDING/RUNNING 任务时拒绝删除）、`POST /update`、`POST /jobs/search`
（`{defId?, status?, page, size}`）、`POST /job/{id}/cancel`。

**分页约定**：`POST /list` 与 `POST /jobs/search` 都是分页接口，一次请求最多返回一页。`/jobs/search` 的页窗口与
总数都在数据库里解析：省略 `page`/`size`（或传 ≤0）时取默认值 `{page: 1, size: 1000}`，`size` 上限 1000，
`pagination.total` 始终是符合条件的真实总数，最后一页只返回余下的记录。`/list` 在省略 `enabled` 时同样如此
（默认 `{1, 1000}`）；带上 `enabled` 时先查询再在内存里过滤、之后才分页，此时省略 `page`/`size` 会返回全部匹配项
（`{page: 0, size: 0}`）。需要拿到全部记录（例如导出）的调用方必须按页循环，直到取满 `total`——接口不会一次
返回超过一页的数据。

## 5、编写并注册投递目的地（Sink）

投递组件是一个放在 executor classpath 上的 jar，实现两个接口。契约：

```java
public interface DataTaskSink {
    String type();                                  // 唯一注册标识 = 任务定义里的 sinkType
    SinkSession openSession(SinkRequest request);   // 每个任务执行开一个会话
}

public interface SinkSession extends Closeable {
    // 引擎分批喂入位置对应 SinkRequest.getColumns() 的单元格值；必须在本调用内消费完
    // 返回 false 可让引擎提前停止读取（例如按大小分卷后主动截断）
    boolean writeRows(Iterable<List<Object>> batch);
    SinkOutcome complete();                         // 收尾，返回产物描述
    default void abort(Throwable cause) { ... }     // 失败/取消路径的兜底清理，可覆盖
}
```

`SinkRequest` 携带：`jobId / taskName / sinkType / sinkConfig`（定义里的私有配置 JSON，原样透传）、
`columns`（**整形后**的列头）、`columnMetadata`（按列的 JDBC 类型提示——`jdbcType`/`className`，与 `columns`
平行对齐并经同样的别名/顺序投影；驱动不支持时条目可为 null、列表可为空）、`outputFormats`（任务声明的类型
格式）、`submittedBy`。

完整示例（CSV 文件 sink，仅演示契约，生产请换真正的 CSV 库与流式写法）：

```java
public class CsvFileSink implements DataTaskSink {

    @Override
    public String type() { return "csv"; }

    @Override
    public SinkSession openSession(SinkRequest request) throws Exception {
        // sinkConfig 结构由本实现自定义；示例: {"outputDir": "...", "fileNamePrefix": "..."}
        JsonNode cfg = new ObjectMapper().readTree(request.getSinkConfig());
        Path dir = Paths.get(cfg.path("outputDir").asText("."));
        String prefix = cfg.path("fileNamePrefix").asText("data-task-" + request.getJobId());
        return new CsvSession(dir.resolve(prefix + "-" + request.getJobId() + ".csv"), request.getColumns());
    }

    static class CsvSession implements SinkSession {
        private final BufferedWriter writer;
        private long rows;

        CsvSession(Path file, List<String> columns) throws IOException {
            Files.createDirectories(file.getParent());
            writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8);
            writer.write(String.join(",", columns));
            writer.newLine();
        }

        @Override
        public boolean writeRows(Iterable<List<Object>> batch) throws IOException {
            for (List<Object> row : batch) {                    // 必须即时消费，不要持有引用
                writer.write(row.stream().map(String::valueOf).collect(Collectors.joining(",")));
                writer.newLine();
                rows++;
            }
            return true;                                        // false = 主动提前结束
        }

        @Override
        public SinkOutcome complete() throws IOException {
            writer.flush();
            return SinkOutcome.builder()
                    .artifactUri(file.toUri().toString())              // 前端消费产物所需的地址
                    .info(Collections.singletonMap("rows", rows))      // 合并进执行记录 artifactInfo
                    .build();
        }

        @Override
        public void abort(Throwable cause) {                   // 失败/取消时清理半成品
            SinkSession.super.abort(cause);                    // 默认实现即 close()，可在此先删文件
        }

        @Override
        public void close() throws IOException { writer.close(); }
    }
}
```

> 上例为节省篇幅省略了 import 与字段声明（`file`/`rows` 为会话成员变量）；语义以 `SinkSession` 契约为准。

注册二选一：

1. **`META-INF/services`（推荐，零 Spring 耦合）**：在扩展 jar 内新建文件
   `META-INF/services/com.cs.common.datatask.DataTaskSink`，内容为实现类全限定名（每行一个）。
2. **Spring Bean**：实现类加 `@Component` 并保证被 executor 的组件扫描覆盖，或用 `@Bean` 方法注册。

同名 `type` 冲突时 **Spring Bean 优先**于 ServiceLoader 发现的实现（注册时打 warn 日志）。扩展 jar 需要
放到**每一个** executor 上（否则该节点认领的任务投递失败）；manager 上可选放置，仅用于保存定义时对
`sinkType` 做本地可解析性检查（不可解析只告警不阻断）。

两个补充扩展点：

- **逐格加工**：实现 `com.cs.common.datatask.CellDecorator`（`decorate(column, columnIndex, value)`）注册为
  Spring Bean，作用于列整形之后、投递之前——脱敏、单位换算、富化等横切需求放这里，不必侵入每个 sink。
- **完成推送**：任务到达终态时会发布 Spring 事件 `com.cs.core.datatask.DataTaskEvent`
  （字段：`jobId/defId/defName/status/totalRows/artifactUri/errorMessage/sinkType`）。由 worker 执行的任务在**执行它的
  executor 节点**上发布；**排队中被取消**的任务没有执行节点，改由处理取消请求的节点（manager）发布同样的
  `CANCELED` 事件——只部署在 executor 上的监听器收不到这一条。被 reaper 回收（租约过期）的任务由**执行回收的节点**
  逐个发布 `FAILED` 事件（`errorMessage` 即回收原因）：回收是逐条条件翻转（`UPDATE … WHERE id = ? AND status = 'RUNNING'
  AND lease_expire_at < NOW()`），多个节点同时回收时只有翻转成功的那个节点发布，一个任务只会有一条事件。
  在宿主应用监听即可对接 WebSocket/SSE/Webhook；默认交互仍是前端轮询 `/job/{id}`。

### 语句型投递（服务端导出）

有些投递根本不该由本进程产出：数据仓库自带的导出命令（MaxCompute 的
`UNLOAD ... INTO LOCATION 'oss://...'`）在源引擎里跑完就把数据写进对象存储，整表数据不必穿过 executor
再转发一次。这种需求实现可选接口 `com.cs.common.datatask.DataTaskStatementSink`：

```java
public interface DataTaskStatementSink extends DataTaskSink {

    @Override
    default SinkSession openSession(SinkRequest request) {   // 语句型 sink 不走会话
        throw new UnsupportedOperationException(type() + ": driven through executeStatement");
    }

    /** 本次定义是否交给 sink 直接执行；false = 照常走行式管线 */
    boolean handlesStatement(DataTaskStatementRequest request);

    SinkOutcome executeStatement(DataTaskStatementRequest request) throws Exception;
}
```

`handlesStatement` 在模板渲染之后、任何 JDBC 动作之前被调用一次（此时尚未建立连接，判定必须廉价）；
返回 `true` 时引擎**跳过整个行式管线**——不开会话、不读结果集、不施行数上限与列整形——改为调用
`executeStatement`，把返回的 `artifactUri`/`info` 与普通 sink 一样合并进执行记录。返回 `false` 则走常规路径，
因此同一个 sink 可以两种模式并存（按数据源类型切换的现成例子见扩展模块的 `oss` 投递）。

`DataTaskStatementRequest` 携带：`jobId / taskName / sinkType / sinkConfig / sql`（**已渲染**的语句；sink 声明
`requiresInlinedParameters()` 时，语句以 `#{}` 字面量化后的形式交给它） / `sqlParameters`（渲染遗留的 `#{}`
绑定值，内联后为空；非空只说明宿主尚未内联、或该值无法内联） / `query`
（渲染后的语句是否为查询，忽略前导空白/括号/注释后的 `SELECT`/`WITH`） / `params`（原始参数，诊断用）/
`datasourceId / product / dataSource`（定义所指向数据源的连接池，与 API 数据面共用）/
`submittedBy` / `cancelled`（与行式路径同一判据的取消探针）。

这类引擎通常不接受绑定参数（`UNLOAD` 即如此），所以 sink 用 `requiresInlinedParameters()` 声明该事实：引擎在
`handlesStatement` 返回 true 后，把同一语句以**字面量化**形式再渲染一次——`#{}` 的值按类型转成 SQL 字面量
（数字/布尔/null 各按其形；字符串加引号并转义，写法随目标数据源：MaxCompute/ODPS 用反斜杠转义 `\` 与 `'`，
其余引擎用标准写法——单引号写成两个 `''`、反斜杠原样保留，这是 PostgreSQL/Oracle/DB2 唯一认的形式），
`${}` 与 `dollarAllowed` 的语义不变——然后用新
语句再问一次 `handlesStatement`（改判 false 则丢弃改写、回到行式管线）。于是定义可以照常使用 `#{}`，`${}` 只
在需要拼接表名/排序等结构片段时使用；`<foreach>` 展开的 IN 列表、动态标签、OBJECT 子参数都照常工作，因为
占位符与取值和行式路径用的是同一套渲染结果。

无法安全内联的输入会让任务**明确失败**而不是猜：数组/对象整体绑定到单个占位符（提示改用 `<foreach>` 展开）、
`NaN`/`Infinity`、占位符数量与绑定值数量不一致（例如 SQL 里写了裸 `?`）。未声明该能力的 sink 保持原有绑定
语义——自己用 `PreparedStatement` 执行的实现不受影响。

服务端导出命令通常只接受**查询语句**（`UNLOAD FROM (<sql>)` 即如此），所以 `handlesStatement` 应把
`isQuery()` 纳入判定：DML、DDL 以及用户已手写完整导出命令的定义都会因此留在原有执行路径上，不会因为
新增这条通道而改变行为。

两处与行式路径不同的语义，实现前必须知道：

- **租约**：语句阻塞期间由引擎的后台续租线程按 `lease-seconds/3` 刷新租约，服务端导出跑几十分钟也不会被
  reaper 判失联；但 `totalRows` 恒为 0，没有行流可计数。
- **取消**：探针只在**提交前**拦得住——语句一旦被源引擎接受（UNLOAD 已提交），MaxCompute 会照常把文件写完。
  此时引擎仍记 SUCCESS，并在 `artifactInfo.cancelRequested=true` 标注，避免出现"OSS 里有文件、记录里没产物"
  的孤儿数据。需要行级取消语义的投递不要走这条路。

失败清理由实现方负责（没有会话可以 `abort`）。

## 6、Worker 配置参考

executor 侧前缀 `datapoly.data-task.*`（`application.yaml` 均可用 `DATAPOLY_DATA_TASK_*` 环境变量覆盖）：

| 键 | 默认 | 说明 |
| --- | --- | --- |
| `enabled` | `true` | 是否启用 worker 角色；关闭后该节点只剩 API 数据面，不认领任务 |
| `workers` | `2` | 单节点并发执行上限（专用有界线程池，长查询不挤占其他调度线程）|
| `poll-interval-ms` | `5000` | 认领轮询周期 |
| `reap-interval-ms` | `30000` | 失联任务回收检查周期 |
| `lease-seconds` | `600` | 运行租约时长，随心跳续期；到期未续即被 reaper 记 FAILED |
| `flush-interval-ms` | `5000` | 进度刷新与数据流一侧取消检测的最小间隔；续租与阻塞语句的取消由后台任务按 `lease-seconds/3` 执行 |
| `fetch-size` | `1000` | JDBC 单次网络抓取行数上限：引擎把单条语句放进显式事务执行（DML 事后自动提交），PostgreSQL 系驱动（含 Hologres）才会真正按该值分批拉取，而不是 autocommit 下把整个结果集缓冲进堆；MySQL 方言自动改用流式 `Integer.MIN_VALUE`|
| `query-timeout-seconds` | `1800` | 语句级超时兜底 |
| `max-rows-default` | `1000000` | 定义未显式设置 `maxRows`（或 ≤0）时生效的全局行数上限 |

多节点语义：认领在元库事务内以条件翻转（`UPDATE … WHERE status = 'PENDING'`，只认领翻转成功的行）完成，
不依赖 `FOR UPDATE SKIP LOCKED`（MySQL 5.7 可用），天然把 PENDING 任务分发给不同 executor 且不重复；横向扩容只需加 executor 实例并保持 worker 开启。任务只会在**单个**节点上执行——引擎不做跨节点
断点续投，节点失联的任务按租约超时记 FAILED 后由调用方重新提交。

## 7、安全与运维约束

- `sink_config` 在元库中**明文存储**并原样透传：扩展应引用服务端托管的凭据/环境变量（如凭据别名、KMS
  引用），不要把 AccessKey、口令写进任务定义。
- 能创建任务定义的用户**等同拥有目标数据源的任意查询能力**（SQL 在数据源上原样执行），请用平台账号
  体系控制谁能建任务、谁能访问哪些数据源。
- `${}` 原生替换默认禁止（存在注入拼接风险），仅在定义显式 `dollarAllowed=true` 时放行；优先使用 `#{}`
  参数化——语句型投递也不例外：绑定值由引擎按目标数据源的写法渲染成转义字面量（见第 5 节），无需打开该开关。
- 行数上限（`maxRows` / `max-rows-default`）与语句超时（`query-timeout-seconds`）是资源兜底，**不建议
  移除或调到失控**；超大结果集应在 SQL 侧做归档/过滤。
- 定义存在 PENDING/RUNNING 任务时禁止删除；编辑定义不影响已提交任务（快照隔离）。
- 投递会话运行在 executor 进程内、脚本沙箱约束之外——sink 扩展属于**部署方自证代码**，请像对待生产
  依赖一样评审其来源与权限。

## 8、故障排查 FAQ

| 现象 | 原因与处置 |
| --- | --- |
| 任务一直 PENDING | 无 executor 存活、worker 被关闭（`DATAPOLY_DATA_TASK_ENABLED=false`）或并发已满（`workers`）；先看 executor 日志有无认领记录 |
| FAILED，错误含 `datatask.sink.unknown` | 认领该任务的节点 classpath 上没有对应 `sinkType` 的实现——把扩展 jar 部署到**每个** executor 后重新提交 |
| FAILED，`data task lease expired, executor lost` | worker 失联（进程崩溃、长时间 GC、与元库网络分区）被 reaper 回收；偶发可重提，频发需查 executor 稳定性或上调 `lease-seconds` |
| `artifactInfo.truncated=true` | 命中行数上限被截断（定义 `maxRows` 或 `max-rows-default`）；需要全量就调大上限或改写 SQL 分批 |
| 取消迟迟不生效 | RUNNING 任务的取消是协作式的：数据流一侧在下一个进度心跳点识别（≤ `flush-interval-ms`，默认 5 秒）；阻塞在 `execute()`/`next()` 里的语句由后台续租任务直接 `Statement.cancel()`，检查间隔为 `lease-seconds/3`（默认 600 秒租约下约 200 秒，最小 1 秒）。驱动不支持取消时退回批次边界或语句超时 `query-timeout-seconds`。PENDING 任务取消立即生效 |
| preview 报「预览只执行只读查询」 | 预览只接受单条 `SELECT`/`WITH` 查询：定义 SQL 是 UPDATE/DELETE/INSERT/DDL，或 `${}` 渲染后以其他关键字开头、或第一个分号之后还有内容。预览不会执行写语句——需要执行请走「提交执行」 |
| preview 正常但正式任务失败 | preview 不触碰 sink——失败几乎必然在投递侧（sink 未部署、`sinkConfig` 不合法、目标端鉴权失败），看 `errorMessage` 与 executor 日志 |
| FAILED，错误含 `accepts no bind placeholders` | 宿主 jar 早于 `requiresInlinedParameters()` 契约、未把 `#{}` 内联给该 sink：升级宿主与扩展 jar，或把定义改为 `${param}` 内联并打开「允许 ${} 替换」 |
| FAILED，错误含 `not a scalar and cannot be inlined` | 数组/对象整体绑定到了单个占位符：数组用 `<foreach>` 展开成多个 `#{}`，对象按子字段分别引用 |
| FAILED，错误含 `EntityNotExist.Role` | MaxCompute 写 OSS 的角色授权缺失：给项目做「一键授权」（生成 `AliyunODPSDefaultRole`），或创建受信于 MaxCompute 的 RAM 角色并在 `odps.role-arn`（`ODPS_ROLE_ARN`）/ 任务 `sinkConfig.roleArn` 指定其 ARN；注意 UNLOAD 的 `LOCATION` 里出现的是 MaxCompute 侧的 OSS endpoint，与平台进程用哪对 AK 无关 |
| FAILED，`Java heap space` / executor 反复 `GC overhead limit exceeded` | 先核对 executor 堆与宿主内存是否超配（发行脚本 `datapolyctl.sh` 默认每服务 4G 堆，同机多服务需留余量）；引擎已保证 PostgreSQL 系驱动按 `fetch-size` 分批拉取，行数上限（`maxRows`）与 sink 自身内存行为仍需控制 |
| 多 executor 部署后任务重复投递？ | 不会。认领是元库事务内的条件更新（`UPDATE … WHERE status = 'PENDING'`），只有翻转成功的那一个节点拿到任务，一条任务只会被一个节点置为 RUNNING |
| ODPS 服务端导出成功但 `totalRows=0` | 行数由 `COUNT(1)` 探针给出，先看 `artifactInfo`：有 `countError` 说明探针被拒、超时或没返回可用的值（导出本身仍是 SUCCESS，记录里保有行数之外的其余产物信息）；没有 `countSql` 则说明探针被关掉了——服务端 `odps.count-rows=false` 或任务 `sinkConfig.countRows=false`；宿主 jar 早于 `SinkOutcome.rowCount` 契约时该值也不会落到记录上 |
| 下载到的导出 CSV **列错位 / 字段漂移**（值里带逗号的记录多出列、带换行的记录被劈成几行） | 扩展 jar 早于本次修复：MaxCompute 的文本处理器**默认不给字段加引号**，值里的分隔符或换行会把后面的列顶开（换行连行边界都破坏）。修复后的语句在 SERDEPROPERTIES 里固定带 `'odps.text.option.use.quote'='true'`（规范 RFC 4180 引号，与流式产物同一套规则），`format=TEXTFILE` 也改由内置 `TextStorageHandler` 写出——开源 SERDE 的 `STORED AS TEXTFILE` 写法会原样接受这些文本选项却不生效。自查：`artifactInfo.unloadSql` 里有没有这一条；重建扩展 jar（`build-extension.sh`）并重跑即可 |
| 点「下载」没反应：`/export/files/{id}/link` 正常返回、链接是 `http://…`，curl 同一个 URL 也能下 | 链接是导出完成时生成的预签名 URL，**它的 scheme 取自扩展 `oss.yaml` 的 `endpoint`**：只写主机名时 OSS SDK 按 `http` 生成，而浏览器在 https 页面上按混合内容拦掉这种下载（现象就是点了没反应、标签页一闪即关、控制台一条 mixed content 拦截，服务端一切正常——curl 走 http/https 都能拿到 206 + `Content-Disposition: attachment`）。修法：`endpoint` 写成带 scheme 的地址（`https://oss-cn-shenzhen.aliyuncs.com`），或注入非空 `OSS_ENDPOINT=https://…`；扩展新版本对预签名按 https 兜底并打 WARN，上传端点不受影响，明确写 `http://` 的仍按所写值。**存量记录里的链接按原样返回、不会被改写**，且预签名 7 天过期，重跑一次导出即得新链接 |
| 保存/解析 SQL 报 `Error creating document instance … well-formed character data` | 宿主 jar 早于本次修复：裸 `<`（`amount <= 100`、`a<b`）或裸 `&`（`like 'A&B%'`）被判成 XML 语法错误，逼着人写 `&lt;=`/CDATA。升级后照 SQL 直接写即可；**存量转义写法与 CDATA 不用改**（解析结果与裸写完全一致，且系统不会改写你的文本）。升级后同一类报错只剩动态标签问题：标签名写错或没闭合会在消息里指名（`</iff>`、`<IF>` 都会被点出来），`<`、`>` 本身不再报错 |
