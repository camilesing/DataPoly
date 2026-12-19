# Async Data Tasks (DataTask) — A Usage Guide

Language: [简体中文](../zh/data-task.md) [English](data-task.md)

A DataTask turns "one configured SQL query + output reshaping rules + one delivery target" into an
**asynchronous job**: submission returns a `jobId` immediately, an executor-side background worker claims and runs it,
and the reshaped result is streamed to a **delivery provider (sink) implemented as an external extension** — xlsx to
object storage, message-queue producers, CSV files, and so on. The framework itself owns definition management,
claim-based scheduling, progress heartbeats, the state machine and the completion event; **no delivery provider ships
with the repository** — every destination plugs in through the SPI in [Section 5](#5-authoring-and-registering-a-sink).

> This is the full guide; the "Async Data Tasks" chapter in `usage.md` remains as a quick reference.

## 1. What problem it solves

Synchronous APIs fit small result sets and interactive latency. When a query runs for minutes, its output is a file or
a queue message, or the consumer is a backend system, waiting synchronously stops making sense. DataTask targets that
space:

- **Submit async, poll for the outcome**: submission returns a `jobId`; the job record exposes progress (delivered
  rows) and terminal status.
- **Reshaping is built in**: naming strategy (camel/underline/case), column aliases, column order/subset and type
  formatting are applied before delivery, so sinks always receive headers and cells in their final shape.
- **Pluggable destinations**: delivery logic lives outside the framework; deployers extend it per destination without
  touching each other.
- **Consistent with the deployment model**: manager owns definition/record CRUD, executor executes, and **no new HTTP
  connection is introduced** between them — workers claim jobs by polling the meta store (a conditional
  `PENDING → RUNNING` flip inside a transaction; only the rows a worker actually flipped are its claims, no
  `FOR UPDATE SKIP LOCKED` needed, so MySQL 5.7 works), so multiple executors share load naturally and never
  double-deliver.
- **Reliability backstops**: run lease + lost-worker reaping, row caps, statement timeout, cooperative cancellation.

End-to-end sequence:

```text
caller                  manager                    executor worker
  │ POST /submit ───────▶ validate + bind params + snapshot definition
  │ ◀── jobId ──────────        │
  │                       DATAPOLY_DATA_TASK_JOB (PENDING)
  │                                    │ conditional PENDING → RUNNING flip inside a transaction (only rows actually flipped)
  │                                    │ render SQL → stream rows → reshape → sink session in batches
  │                                    │ (periodic heartbeat: refresh total_rows / renew lease / check cancel, cancel a blocked statement)
  │ GET /job/{id} ───────▶ SUCCESS + artifactUri ◀── sink.complete() reports the artifact
  │        (DataTaskEvent on terminal states: by the executor that ran the job, or by the manager for a queued cancel)
```

## 2. Prerequisites

| Requirement | Notes |
| --- | --- |
| Services deployed | the three services interconnect via Eureka with the gateway (default `8091`) as the only external entry; executor and manager publish no ports — every request below goes through the gateway |
| Login token | manager enforces unified auth; requests carry `Authorization: Bearer <token>`. The factory demo account `admin/DataPoly@123456` is **for demos only — change it for any real deployment** |
| Registered datasource | definitions reference a `datasourceId`; register the target database (and its account permissions) in the management UI first |
| Meta-store migration | `log-v1.1.0` (tables `DATAPOLY_DATA_TASK_DEF` / `DATAPOLY_DATA_TASK_JOB`, MySQL & PostgreSQL DDL) is applied automatically by manager via Liquibase at startup — no manual step |
| executor worker | enabled by default (`datapoly.data-task.enabled=true`); if explicitly disabled, jobs queue forever — see [Section 6](#6-worker-configuration-reference) |
| A delivery provider | at least one sink extension jar on **every** executor's classpath ([Section 5](#5-authoring-and-registering-a-sink)), otherwise jobs fail at the delivery step with `datatask.sink.unknown` |

## 3. Core concepts

| Concept | Description |
| --- | --- |
| Definition | one SQL statement (MyBatis dynamic tags + `#{}` placeholders), input parameter declarations (same `ItemParam` model as API assignments), output reshaping rules, and the delivery target (`sinkType` + opaque `sinkConfig`); names are unique; definitions can be enabled/disabled |
| Job | one row per submission; the definition content is **snapshotted** at submit time so later edits — even deletion — never affect queued or running work; carries status, delivered-row counter, cancel flag, artifact URI, failure reason, executing node |
| Worker | switchable role inside executor: claims PENDING rows by flipping them to RUNNING inside a transaction (`UPDATE … WHERE status = 'PENDING'`; only the rows a worker actually flipped are its claims — multi-node safe, one job per node, and no `FOR UPDATE SKIP LOCKED` required), refreshes the row count every `flush-interval-ms`, and a background task renews the lease every `lease-seconds/3`; RUNNING jobs of lost workers (crash/network partition) are marked FAILED by the reaper once `lease_expire_at` passes |
| Sink | external extension implementing `com.cs.common.datatask.DataTaskSink`, registered as a Spring bean or via `META-INF/services`; definitions select one by `sinkType` |

**State machine**: `PENDING → RUNNING → SUCCESS | FAILED | CANCELED` (the last three are terminal).

- Cancelling a PENDING job takes effect immediately, and the node handling the cancel request (the manager) then
  publishes the `CANCELED` `DataTaskEvent`. Cancelling a RUNNING job is **cooperative**: the request sets
  `cancel_requested`; on the data-stream side the worker aborts the delivery session at its next progress tick
  (≤ `flush-interval-ms`, 5 s by default), recording CANCELED — and a statement blocked inside `execute()`/`next()`
  is stopped outright by the background lease task calling JDBC `Statement.cancel()` on it (checked every
  `lease-seconds/3`, at least 1 s), without waiting for the next batch or the statement timeout. A driver that
  cannot cancel (it throws, or drops the connection) falls back to the former behavior: the cancel is noticed at
  the latest at the next batch boundary, and the failure a dropped connection causes is recorded as CANCELED too —
  the job never turns FAILED over it. Statement sinks (Section 5) still can only be stopped before submission.
- Non-query statements (INSERT/UPDATE/DELETE) are supported by a **submitted run**; the affected count lands in
  `artifact_info.updateCount`. The preview is read-only — see ④ in Section 4.

**How you write the SQL**: the statement is still parsed as MyBatis dynamic SQL (dynamic tags and `#{}`/`${}`
placeholders behave as before), but **XML/HTML escaping is not required** — comparison operators and `&` are written
the way SQL spells them: `amount <= 100`, `dt >= #{dt}`, `status <> 1`, `name like 'A&B%'`. Only the dynamic tags
count as markup, and their names are a fixed nine (`trim`, `where`, `set`, `foreach`, `if`, `choose`, `when`,
`otherwise`, `bind`); they are case sensitive and must be closed — a misspelled or unclosed tag fails the save/parse
with the offending name in the message (`</iff>`, `<IF>`). Escaping happens only on the way into the parser: **the
statement handed to the driver is exactly what you wrote**, and nothing rewrites your text on save — what the editor
shows is what the table stores. Definitions saved the old escaped way keep working (`&lt;=`, `&gt;=`,
`<![CDATA[ < ]]>` parse to the very same SQL as the plain spelling); whether to clean them up is your call. The one
thing that still needs escaping is a dynamic tag name inside a string literal (`where tag = '<if>'` becomes
`where tag = '&lt;if>'`); `<` and `&` inside SQL comments are written as they are. The same rules cover assignment
SQL and the `db` module of Groovy scripts.

**Artifact description**: on success the sink returns `SinkOutcome{artifactUri, info}`, written back onto the job
record verbatim — `artifactUri` is whatever the frontend needs to consume the payload (download URL, object-store
key, ...); `artifactInfo` is a merged JSON of engine-side statistics (`sinkType`, `deliveredRows`, `truncated`,
`updateCount`, ...) plus sink-defined fields.

**Parameter enums (optional)**: an export definition may mark top-level scalar/array parameters as enum
(`params[].isEnum`). The server stores the candidate values in `DATAPOLY_DATA_TASK_PARAM_ENUM` and returns them as
`enumValues` from `GET {V1}/data-task/detail/{id}` — the run/preview dialog of the frontend pages renders a dropdown
for them (the host UI ships no data-task pages; a frontend extension provides them); execution still goes through the
same `DataTaskParamBinder`, so the enum only changes where the value comes from, not the type rules. The enum config
is the JSON in `DATAPOLY_DATA_TASK_DEF.enum_config` (the `enumConfig` field of the save endpoint). Two key shapes are
accepted today (an unknown key fails the save):

- `distinct_sql_<param>`: the value SQL for that parameter — one SELECT statement, no `#{}`/`${}` placeholders
  and no semicolon;
- `refresh_cron`: a scheduled refresh expression. Seconds must be the literal `0` and minutes a single fixed
  number (at most hourly); macros such as `@daily` are allowed. Second- or minute-granularity expressions
  (`*/5`, `0/5`, lists, ranges) are rejected on save.

Without a `distinct_sql_*` override the built-in SQL provider takes the table after the **first** `FROM` of the
definition SQL and the parameter name as the column, rendering
`SELECT DISTINCT <param> FROM <table> LIMIT 32`; for MaxCompute (ODPS) it appends
`WHERE dt = (SELECT MAX(dt) FROM <table>)` (write an override when the table has no `dt` or the table cannot be
parsed). A datasource type without a `LIMIT` clause (Oracle, SQL Server, DB2, Sybase) cannot run the default
statement: the save is refused with a parameter error asking for `distinct_sql_<param>` (a refresh that meets
one says the same instead of reporting a connectivity failure). `POST {V1}/data-task/enum/refresh` (administrator
only) fetches once; the same "datasource + schema/table
written in the SQL" is allowed once per minute (429 otherwise). On an existing definition a successful refresh is
stored immediately; on the create page the values are shown first and stored with the save (`enumValues`: `null` =
leave untouched, `{}` = clear). Saving enum content (an `isEnum` parameter, or a non-empty `enumConfig`) is
administrator-only as well (403 otherwise): holding only C or U, a USER could otherwise have statements run against
business datasources by the scheduled refresh and read the results back from `detail`. `refresh_cron` is evaluated by
the manager's once-a-minute tick and the actual reads
run one at a time on a **single-threaded** executor (120-second per-statement timeout); a failing parameter only logs
a WARN and keeps its old values.

Acquisition is a replaceable SPI: `com.cs.common.datatask.DataTaskEnumValueProvider` (Spring Bean or
`META-INF/services`, same discovery as `DataTaskSink`). The built-in `JdbcDataTaskEnumValueProvider` has
`type() == "sql"` and only executes SQL; a future remote-metadata provider that `supports(request)` is preferred,
with storage, throttling, scheduling and the UI unchanged. **At most one non-default provider may claim a request**:
two or more whose `supports` answers yes are an error (fail-closed, the same rule the client-auth registry
applies), never settled silently by registration order; only when nothing claims it does the built-in SQL
provider serve the request.

## 4. End-to-end walkthrough (curl)

Examples assume the gateway at `http://localhost:8091` (docker-compose default):

```bash
GW=http://localhost:8091
BASE=$GW/datapoly/manager/api/v1/data-task
```

**① Log in for a token** (take `data.accessToken` from the response):

```bash
TOKEN=$(curl -s -X POST $GW/datapoly/manager/user/login \
  -H 'Content-Type: application/json' \
  -d '{"username": "admin", "password": "<your password>"}' | jq -r .data.accessToken)
AUTH="Authorization: Bearer $TOKEN"
```

**② Parse SQL parameters** (optional; reuses the API-assignment parser and lists the placeholders to ease authoring
the parameter declarations):

```bash
curl -s -X POST "$BASE/parse?sql=SELECT%20order_id%2C%20amount%20FROM%20t_order%20WHERE%20dt%20%3E%3D%20%23%7Bdt%7D" -H "$AUTH"
```

**③ Create a definition**. Example: export paid orders by date, with reshaping and CSV delivery:

```bash
curl -s -X POST $BASE/create -H "$AUTH" -H 'Content-Type: application/json' -d '{
  "name": "paid-order-export",
  "description": "Export paid orders by day",
  "datasourceId": 1,
  "sqlText": "SELECT order_id, order_no, amount, created_at FROM t_order WHERE created_at >= #{dt} AND status = #{status}",
  "params": [
    {"name": "dt", "type": "STRING", "location": "REQUEST_FORM", "required": true, "remark": "start time"},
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
}'        # → data is the new definition id, e.g. 1
```

Notes:

- Parameter declarations share the API-assignment model: `name/type/location/isArray/required/defaultValue/remark`;
  `type` is one of `LONG/DOUBLE/STRING/DATE/TIME/BOOLEAN/OBJECT` (OBJECT requires `children`; submit accepts nested
  maps or flat `parent.sub` keys). Submission enforces required checks and type conversion; undeclared extra
  parameters are ignored; **a submitted value that fails its conversion is rejected as an argument error** whatever
  the parameter's required flag says (it is never silently read as not submitted).
- Array parameters (`isArray=true`) accept a JSON array, a pre-serialized JSON array string (e.g.
  `"[\"YANWEN\",\"SHUNYOU\"]"`), or a comma-separated string (e.g. `"YANWEN,SHUNYOU"`); elements are still
  converted one by one to the declared type.
- Reshaping order is **naming strategy → alias → column order**: `columnAlias` keys match column names **after** the
  naming strategy is applied; `columnOrder` fixes the output order and subset — unlisted columns are dropped.
- In `formatMap`, date/time types take a pattern string and `BIG_DECIMAL` takes a scale (HALF_UP, default 6); with
  `applyFormatToString=true` cells are delivered as formatted strings, otherwise sinks receive raw JDBC objects.
- `sinkConfig` is a **JSON string** whose schema belongs to the sink; it is passed through verbatim
  (see [Section 5](#5-authoring-and-registering-a-sink)).
- Defaults: `namingStrategy=CAMEL_CASE`, `dollarAllowed=false`, `enabled=true`.

**④ Dry-run preview** (executes synchronously and returns the shaped headers plus up to N rows; no job row, no sink;
**read-only** — it accepts a single statement starting with `SELECT` or `WITH` only. UPDATE/DELETE/INSERT/DDL, and
text with anything after the first semicolon, are refused with `ERROR_INVALID_ARGUMENT` before the business
datasource is even connected to; to run a write, submit it — see ⑤):

```bash
curl -s -X POST $BASE/preview -H "$AUTH" -H 'Content-Type: application/json' -d '{
  "defId": 1, "params": {"dt": "2026-01-01 00:00:00"}, "previewSize": 100
}'        # → data: {columns, rows, totalPreviewed, truncated}; previewSize defaults to 50, max 200
```

**⑤ Submit the job**:

```bash
curl -s -X POST $BASE/submit -H "$AUTH" -H 'Content-Type: application/json' -d '{
  "defId": 1, "params": {"dt": "2026-01-01 00:00:00"}
}'        # → data is the jobId, e.g. 1001
```

**⑥ Poll the job record** until a terminal state:

```bash
curl -s $BASE/job/1001 -H "$AUTH"
# data.status: PENDING → RUNNING → SUCCESS
# terminal example: status=SUCCESS, totalRows=3281, artifactUri=file:///data/exports/orders-1001.csv,
#                  artifactInfo={"sinkType":"csv","deliveredRows":3281,"truncated":false,...}
```

Remaining endpoints: `POST /list` (paged definitions, `{page, size, searchText}`), `GET /detail/{id}`,
`DELETE /delete/{id}` (refused while PENDING/RUNNING jobs exist), `POST /update`, `POST /jobs/search`
(`{defId?, status?, page, size}`), `POST /job/{id}/cancel`.

**Paging contract**: `POST /list` and `POST /jobs/search` are paged — one request never returns more than one
page. For `/jobs/search` both the page window and the total are resolved in the database: an omitted `page`/`size`
(or a non-positive one) takes the defaults `{page: 1, size: 1000}`, `size` is capped at 1000,
`pagination.total` is always the real number of matching records, and the last page carries only the remainder.
`/list` behaves the same when `enabled` is omitted (defaults `{1, 1000}`); with `enabled` given, the query runs
first and the flag is filtered in memory before paging, so an omitted `page`/`size` then returns every match
(`{page: 0, size: 0}`). A caller that needs every record (an export, say) must loop over pages until it has
`total` records — these endpoints do not hand out more than one page at a time.

## 5. Authoring and registering a sink

A delivery provider is a jar on the executor classpath implementing two interfaces. The contract:

```java
public interface DataTaskSink {
    String type();                                  // unique registration id = sinkType in definitions
    SinkSession openSession(SinkRequest request);   // one session per job invocation
}

public interface SinkSession extends Closeable {
    // The engine feeds batches of positional cell values matching SinkRequest.getColumns();
    // consume them within the call. Return false to stop the engine reading further rows.
    boolean writeRows(Iterable<List<Object>> batch);
    SinkOutcome complete();                         // finish and report the artifact
    default void abort(Throwable cause) { ... }     // best-effort cleanup on failure/cancel; overridable
}
```

`SinkRequest` carries: `jobId / taskName / sinkType / sinkConfig` (the definition's opaque config JSON, verbatim),
`columns` (headers **after reshaping**), `columnMetadata` (per-column JDBC type hints — `jdbcType` /
`className` — parallel to `columns` and shaped through the same alias/order projection; entries may be null
and the list may be empty on drivers without type metadata), `outputFormats` (patterns declared on the task),
`submittedBy`.

A complete example (CSV-file sink, contract illustration only — use a real CSV library and streaming writes in
production):

```java
public class CsvFileSink implements DataTaskSink {

    @Override
    public String type() { return "csv"; }

    @Override
    public SinkSession openSession(SinkRequest request) throws Exception {
        // the sinkConfig schema belongs to this implementation; example: {"outputDir": "...", "fileNamePrefix": "..."}
        JsonNode cfg = new ObjectMapper().readTree(request.getSinkConfig());
        Path dir = Paths.get(cfg.path("outputDir").asText("."));
        String prefix = cfg.path("fileNamePrefix").asText("data-task-" + request.getJobId());
        return new CsvSession(dir.resolve(prefix + "-" + request.getJobId() + ".csv"), request.getColumns());
    }

    static class CsvSession implements SinkSession {
        private final Path file;
        private final BufferedWriter writer;
        private long rows;

        CsvSession(Path file, List<String> columns) throws IOException {
            this.file = file;
            Files.createDirectories(file.getParent());
            writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8);
            writer.write(String.join(",", columns));
            writer.newLine();
        }

        @Override
        public boolean writeRows(Iterable<List<Object>> batch) throws IOException {
            for (List<Object> row : batch) {                    // consume eagerly; never hold the reference
                writer.write(row.stream().map(String::valueOf).collect(Collectors.joining(",")));
                writer.newLine();
                rows++;
            }
            return true;                                        // false = stop reading early
        }

        @Override
        public SinkOutcome complete() throws IOException {
            writer.flush();
            return SinkOutcome.builder()
                    .artifactUri(file.toUri().toString())              // whatever the frontend needs
                    .info(Collections.singletonMap("rows", rows))      // merged into the job's artifactInfo
                    .build();
        }

        @Override
        public void abort(Throwable cause) {                   // cleanup on failure/cancel
            SinkSession.super.abort(cause);                    // default implementation just close()s; delete the file here
        }

        @Override
        public void close() throws IOException { writer.close(); }
    }
}
```

Registration — one of the two:

1. **`META-INF/services` (recommended, zero Spring coupling)**: inside the extension jar create
   `META-INF/services/com.cs.common.datatask.DataTaskSink` listing implementation class names (one per line).
2. **Spring bean**: annotate the implementation with `@Component` covered by the executor's component scan, or
   register it via a `@Bean` method.

On duplicate `type`s, the **Spring bean wins** over ServiceLoader-discovered implementations (a warn is logged at
registration). The extension jar must be deployed on **every** executor (otherwise jobs claimed by that node fail at
delivery); placing it on manager is optional and only enables the local resolvability check when saving definitions
(unresolvable types warn, never block).

Two auxiliary extension points:

- **Per-cell processing**: implement `com.cs.common.datatask.CellDecorator`
  (`decorate(column, columnIndex, value)`) as a Spring bean; it runs after reshaping and before delivery — put
  masking, unit conversion or enrichment here instead of repeating it inside every sink.
- **Completion push**: when a job reaches a terminal state the Spring event
  `com.cs.core.datatask.DataTaskEvent` (fields: `jobId/defId/defName/status/totalRows/artifactUri/errorMessage/sinkType`)
  is published — by **the executor node that ran it**, or, for a job **cancelled while still queued**, by the node
  that handled the cancel request (the manager), which no executor ever saw: a listener deployed on the executors
  alone does not receive that one. A job the **reaper** collected (lease expired) is announced by **the node that
  reaped it**, with a `FAILED` event whose `errorMessage` is the reap reason: reaping flips each job by its own guarded
  statement (`UPDATE … WHERE id = ? AND status = 'RUNNING' AND lease_expire_at < NOW()`), so when several nodes reap at
  once only the one whose flip succeeded announces — one event per job. Listen for the event in the host application
  to wire WebSocket/SSE/webhooks; the default interaction remains frontend polling of `/job/{id}`.

### Statement sinks (server-side exports)

Some deliveries should never be produced by this process at all: a warehouse's own export command (MaxCompute's
`UNLOAD ... INTO LOCATION 'oss://...'`) writes the data into object storage inside the source engine, so a whole
table never has to travel through the executor. Implement the optional interface
`com.cs.common.datatask.DataTaskStatementSink` for those:

```java
public interface DataTaskStatementSink extends DataTaskSink {

    @Override
    default SinkSession openSession(SinkRequest request) {   // no session on this path
        throw new UnsupportedOperationException(type() + ": driven through executeStatement");
    }

    /** Claim this definition, or leave it on the row pipeline */
    boolean handlesStatement(DataTaskStatementRequest request);

    SinkOutcome executeStatement(DataTaskStatementRequest request) throws Exception;
}
```

`handlesStatement` is consulted once per job, after the template is rendered and before any JDBC work (no
connection exists yet, so the decision must be cheap). Returning `true` makes the engine **skip the entire row
pipeline** — no session, no result set, no row limit or column reshaping — and call `executeStatement` instead,
merging the returned `artifactUri`/`info` into the job record exactly like any other sink outcome. Returning
`false` keeps the ordinary path, so one sink can serve both modes (see the extension module's `oss` delivery,
which switches on the datasource type).

`DataTaskStatementRequest` carries `jobId / taskName / sinkType / sinkConfig / sql` (already rendered; handed over
with `#{}` rendered as literals when the sink declares `requiresInlinedParameters()`) / `sqlParameters` (the `#{}`
bind values the rendering left behind — empty once inlined, and non-empty only when the host did not inline or a
value has no literal form) / `query` (whether the rendered statement is a query — `SELECT`/`WITH`
after leading whitespace, parens and comments) / `params` (raw boundary values, for diagnostics) /
`datasourceId / product / dataSource` (the definition's pooled datasource, shared with the synchronous API path) /
`submittedBy` / `cancelled` (the same cooperative-cancel predicate the row pipeline uses).

These engines usually accept no bind parameters (`UNLOAD` does not), which a sink declares through
`requiresInlinedParameters()`: once `handlesStatement` returns `true`, the engine renders the same statement a
second time with every `#{}` turned into a SQL literal — strings quoted and escaped, numbers,
booleans and null in their own shape, with `${}` and `dollarAllowed` semantics untouched — and asks
`handlesStatement` again about the rewritten statement (declining it discards the rewrite and returns to the row
pipeline). Definitions therefore keep the parameterized `#{}` style and only reach for `${}` to splice structural
fragments such as table names or ordering; `<foreach>` IN lists, dynamic tags and object sub-parameters all work,
because the placeholders and values are the ones the row pipeline renders. Inputs that cannot be inlined **fail
loudly** instead of being guessed at: an array/object bound to a single placeholder (the message points at
`<foreach>`), `NaN`/`Infinity`, or a placeholder count that does not match the value count. Sinks that do not
declare the capability keep the bound rendering untouched — implementations executing the statement themselves
through a `PreparedStatement` are unaffected.

The escape spelling follows the target engine. MaxCompute (ODPS) keeps its backslash escapes (`\` and `\'`);
every other engine gets the portable form — a quote written twice (`''`), a backslash left as it is — which is the
only form PostgreSQL (`standard_conforming_strings`), Oracle and DB2 parse. The engine picks the spelling from the
product type of the definition's datasource; nothing needs to be configured for it.

Server-side export commands usually accept **queries only** (`UNLOAD FROM (<sql>)` does), so
`handlesStatement` should include `isQuery()` in its decision: DML, DDL and definitions that already spell out a
full export command then stay on the execution they had before, instead of changing behaviour because this path
was introduced.

Two behaviours differ from the row pipeline and implementations must know them:

- **Lease**: while the statement blocks, a background keeper in the engine refreshes the job lease every
  `lease-seconds/3`, so a server-side export may run for tens of minutes without the reaper failing it — but
  `totalRows` stays 0, since there is no row stream to count.
- **Cancellation**: the probe can only stop a statement *before* submission. Once the source engine accepted it
  (an UNLOAD already submitted), MaxCompute finishes writing the files regardless; the job is still marked
  SUCCESS with `artifactInfo.cancelRequested=true` so that files in the object store never end up without a
  recorded artifact. Deliveries needing true mid-flight cancellation should not take this path.

Cleanup on failure is the implementation's responsibility — there is no session to `abort`.

## 6. Worker configuration reference

Executor-side prefix `datapoly.data-task.*` (every key can be overridden with a `DATAPOLY_DATA_TASK_*` environment
variable in `application.yaml`):

| Key | Default | Meaning |
| --- | --- | --- |
| `enabled` | `true` | activates the worker role; when false the node only serves the API data plane and claims nothing |
| `workers` | `2` | per-node concurrency cap on a dedicated bounded pool (long queries never starve other scheduled threads) |
| `poll-interval-ms` | `5000` | claim polling cadence |
| `reap-interval-ms` | `30000` | lost-worker reap cadence |
| `lease-seconds` | `600` | run lease length, renewed via heartbeats; expired leases are reaped to FAILED |
| `flush-interval-ms` | `5000` | minimum interval between progress ticks and the data-stream cancel check; lease renewal and the cancel of a blocked statement run on the background task every `lease-seconds/3` |
| `fetch-size` | `1000` | per-fetch row bound: the engine executes the single statement in an explicit transaction (DML is committed afterwards) so PostgreSQL-family drivers (incl. Hologres) honor it and pull rows in bounded batches instead of buffering the whole result set under autocommit; MySQL dialects switch to streaming `Integer.MIN_VALUE` |
| `query-timeout-seconds` | `1800` | statement-level timeout backstop |
| `max-rows-default` | `1000000` | global row cap when a definition sets no `maxRows` (or ≤ 0) |

Multi-node semantics: claiming happens inside a meta-store transaction through a conditional flip
(`UPDATE … WHERE status = 'PENDING'`; only the rows a worker actually flipped are its claims — no
`FOR UPDATE SKIP LOCKED`, so MySQL 5.7 works), which distributes PENDING jobs across executors without duplication; scaling out is just more executor instances with the
worker enabled. A job executes on a **single** node only — the engine does not resume partial deliveries across
nodes; jobs of lost workers are marked FAILED once the lease expires and callers resubmit.

## 7. Security and operational constraints

- `sink_config` is stored **in plain text** in the meta store and passed through verbatim: extensions should reference
  server-hosted credentials/environment settings (credential aliases, KMS references) rather than embedding access
  keys or passwords in definitions.
- Anyone able to author definitions effectively gains **arbitrary query power over the target datasource** (the SQL
  runs as-is); use the platform account model to control who may create tasks and reach which datasources.
- `${}` raw substitution is disabled by default (injection/concatenation risk) and only allowed when a definition
  explicitly opts in via `dollarAllowed=true`; prefer `#{}` parameterization — statement sinks included: the engine
  renders bind values as escaped literals for them (in the spelling of the target engine, see Section 5), so the switch stays off.
- The row cap (`maxRows` / `max-rows-default`) and statement timeout (`query-timeout-seconds`) are resource
  backstops — **do not remove or unbound them**; filter or archive in SQL for very large result sets.
- Definitions with PENDING/RUNNING jobs cannot be deleted; edits never affect submitted jobs (snapshot isolation).
- Delivery sessions run inside the executor process, outside the script sandbox — sink extensions are
  **deployer-vetted code**: review their provenance and permissions like any production dependency.

## 8. Troubleshooting FAQ

| Symptom | Cause and fix |
| --- | --- |
| Job stuck in PENDING | no executor alive, the worker disabled (`DATAPOLY_DATA_TASK_ENABLED=false`), or concurrency full (`workers`); check executor logs for claim activity first |
| FAILED with `datatask.sink.unknown` | the claiming node has no implementation for that `sinkType` on its classpath — deploy the extension jar on **every** executor and resubmit |
| FAILED with `data task lease expired, executor lost` | the worker went missing (crash, long GC, network partition to the meta store) and the reaper collected the job; resubmit for one-offs, investigate executor stability or raise `lease-seconds` if frequent |
| `artifactInfo.truncated=true` | output hit the row cap (definition `maxRows` or `max-rows-default`); raise the cap or split the SQL into batches for full extracts |
| Cancellation is slow to take effect | cancelling a RUNNING job is cooperative: on the data-stream side it lands at the next progress tick (≤ `flush-interval-ms`, 5 s by default); a statement blocked inside `execute()`/`next()` is stopped outright by the background lease task calling `Statement.cancel()`, checked every `lease-seconds/3` (about 200 s with the default 600 s lease, at least 1 s). A driver that cannot cancel falls back to the batch boundary or the `query-timeout-seconds` timeout. PENDING jobs cancel immediately |
| Preview fails with a read-only refusal | the preview accepts a single `SELECT`/`WITH` query only: the definition SQL is an UPDATE/DELETE/INSERT/DDL, or what `${}` renders to starts with another keyword, or there is text after the first semicolon. The preview never runs a write — submit the job to execute one |
| Preview works but the submitted job fails | preview never touches the sink — the failure is almost certainly on the delivery side (sink missing, invalid `sinkConfig`, target-side auth); check `errorMessage` and executor logs |
| FAILED with `accepts no bind placeholders` | the host jars predate the `requiresInlinedParameters()` contract and did not inline `#{}` for that sink: upgrade host and extension jars, or rewrite the definition with `${param}` inlining plus the `dollarAllowed` switch |
| FAILED with `not a scalar and cannot be inlined` | an array/object was bound to a single placeholder: expand arrays with `<foreach>` and reference object fields individually |
| FAILED with `EntityNotExist.Role` | MaxCompute lacks the role it needs to write the bucket: run the project's one-key authorization (which creates `AliyunODPSDefaultRole`), or create a RAM role trusted by MaxCompute and name its ARN in `odps.role-arn` (`ODPS_ROLE_ARN`) / the task's `sinkConfig.roleArn`; the OSS endpoint inside the `UNLOAD ... LOCATION` is MaxCompute's, so the platform process's own OSS keys do not authorize this write |
| FAILED with `Java heap space` / executor repeated `GC overhead limit exceeded` | first check executor heap vs host memory overcommit (the release script `datapolyctl.sh` defaults to a 4G heap per service — leave headroom when co-locating); the engine now keeps PostgreSQL-family drivers fetching in `fetch-size` batches, while the row cap (`maxRows`) and the sink's own memory behavior stay under your control |
| Duplicate deliveries after deploying multiple executors? | Not possible: claiming is a conditional update in a meta-store transaction (`UPDATE … WHERE status = 'PENDING'`) — only the one node whose flip succeeded owns the job, so it is RUNNING on at most one node |
| A server-side ODPS export succeeded but `totalRows=0` | the row count comes from a `COUNT(1)` probe, so read `artifactInfo` first: a `countError` means the probe was refused, timed out or answered with nothing (the export is still SUCCESS and keeps every other artifact key), while a missing `countSql` means the probe was switched off — server-side `odps.count-rows=false`, or the task's `sinkConfig.countRows=false`; host jars older than the `SinkOutcome.rowCount` contract cannot land the value on the record either |
| A downloaded export CSV has **columns shifted** (rows whose values hold a comma carry extra fields, rows whose values hold a line break are cut into several lines) | the extension jar predates this fix: MaxCompute's text handlers add **no quotes by default**, so a separator or a line break inside a value pushes every later column aside (a break also ends the record early). The fixed statement always carries `'odps.text.option.use.quote'='true'` in its SERDEPROPERTIES (RFC 4180 quoting, the same rules the streaming CSV delivery writes), and a `format=TEXTFILE` export is written by the built-in `TextStorageHandler` instead — the open-format `STORED AS TEXTFILE` flavour accepts those text options and ignores them. Self-check: does `artifactInfo.unloadSql` carry the key; rebuild the extension jar (`build-extension.sh`) and re-run |
| Clicking Download does nothing: `/export/files/{id}/link` answers normally with an `http://…` link, and curl fetches that very URL | the link is the presigned URL minted when the export finished, and **its scheme is the scheme of the extension's `oss.yaml` `endpoint`**: the OSS SDK resolves a scheme-less endpoint to `http`, and a browser blocks such a download from an https page as mixed content (nothing downloads, the tab opens and closes, one console warning, the server side never fails — curl gets 206 with `Content-Disposition: attachment` over either scheme). Write the endpoint with its scheme (`https://oss-cn-shenzhen.aliyuncs.com`) or inject a non-blank `OSS_ENDPOINT=https://…`; newer extension builds qualify a scheme-less presigning endpoint as https with a WARN and leave the upload endpoint as configured, and an explicit `http://` still wins. Links already recorded are returned as they are — never rewritten — and a presigned URL expires after 7 days, so re-run the export |
| Saving or parsing SQL fails with `Error creating document instance … well-formed character data` | The host jar predates this fix: a bare `<` (`amount <= 100`, `a<b`) or `&` (`like 'A&B%'`) was read as a broken XML document, which is what forced `&lt;=` / CDATA. After upgrading, write them the SQL way; **existing escaped and CDATA definitions need no change** (they parse to the very same SQL, and nothing rewrites your text). What is left of this error shape after upgrading is a dynamic-tag problem — a misspelled or unclosed tag is named in the message (`</iff>`, `<IF>` both are), while `<` and `>` by themselves no longer fail |
