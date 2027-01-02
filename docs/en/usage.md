# Usage

Language: [简体中文](../zh/usage.md) [English](usage.md)

The built-in management UI guides you through the main workflows (datasource → API assignment → publish). A dedicated
user guide is being prepared.

> Illustrated guide materials are staged under `docs/images/en_US/`, to be organized into the official guide.
---

## GraphQL APIs (GRAPHQL engine)

For authors who want **typed inputs/outputs and on-demand field selection** without writing scripts: switch the
execute engine to **GraphQL API** in the API editor and define the interface as one SDL document. Every root field
of `type Query` (and the optional `type Mutation`) carries its SQL template via the built-in `@sql` directive;
the schema is assembled at runtime (no physical classes are generated) and clients query per the GraphQL spec.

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

**Rules and conventions**

- One GraphQL API = **exactly one SDL document** (a single template). Saving validates syntax, the presence of
  `Query`, and `@sql` on every root field; the method is fixed to **POST**; request parameters are the fixed pair
  `query` (the GraphQL document, required) and `variables` (an object, optional), generated automatically on save.
- SQL inside `@sql` behaves exactly like the SQL engine: `#{}` binds prepared-statement placeholders,
  `<if>/<where>/<foreach>` dynamic tags work; field arguments merged over `variables` feed the template;
  `${}` literal substitution requires "Allow ${} substitution" in the Interface Config tab (off by default);
  open=true public APIs still forbid `${}`.
- Scalars: built-in `Long`, `Date` (yyyy-MM-dd), `Time` (HH:mm:ss), `DateTime`
  (ISO `yyyy-MM-dd'T'HH:mm:ss`); everything else is standard GraphQL. User declarations of the same
  names win over the built-ins.
- Output type field names must match the SQL column labels (after the naming strategy); the selected field set
  prunes the output automatically.
- `apiPageSize` is capped at 1000 (a larger value is served as 1000; `total` is unaffected), the same bound as the console lists.
- Pagination follows the `apiPageNum`/`apiPageSize` convention: put them in `variables` (declaring them in the
  query document is not required).
- The response is the GraphQL-spec `{data, errors}`: field-level SQL failures land in `errors` instead of failing
  the transport. Setting the response format to "data only" emits pure GraphQL JSON (the system format wraps it
  as `{"code":200,"message":"success","data":{...}}`).
- The SQL text is an XML fragment: `<` and `&` outside tags must be escaped (same as the SQL engine).

**Execution settings (executor side, `datapoly.executor.graphql.*`)**

| Key | Default | Description |
| --- | --- | --- |
| `timeout-seconds` | 60 | Overall timeout per query execution |
| `max-depth` | 10 | Maximum selection-set depth |
| `introspection-enabled` | true | Whether introspection (`__schema`/`__type`) is allowed |

**Current limitations (v1)**: no nested/relational fields (e.g. `user.orders` parent-child arguments); no
cross-field transaction (each root field runs on its own connection); no selection-set column pushdown.
For complex logic keep using the SCRIPT (Groovy) engine.

---


## Async Data Tasks (DataTask)

Run a configured SQL query plus output reshaping as an **asynchronous job**: after
submission an executor-side background worker claims it, streams the result through the
declared column aliases / order / naming strategy / type formats, and hands batches to a
**delivery provider implemented as an external extension** — e.g. converting to xlsx and
uploading to object storage, or writing into a message queue. The framework owns
definition, scheduling, progress and state machines only; **no delivery provider ships
with the repository**, every concrete destination plugs in through the SPI below.
Frontends poll the job record endpoint for terminal status and the artifact reference.

> The full guide (prerequisites, an end-to-end curl walkthrough, sink authoring and
> registration, troubleshooting) lives in [data-task.md](data-task.md); this chapter is
> the quick reference.

> Push-style completion notification (WebSocket/SSE/Webhook) can be added by listening to
> the Spring event `com.cs.core.datatask.DataTaskEvent` in the host application; polling
> is the default interaction.

### Concepts

| Concept | Description |
| --- | --- |
| Definition | one SQL statement (MyBatis dynamic tags + `#{}` placeholders), input parameter declarations (`ItemParam`, same model as API assignments), output rules (naming strategy / column alias / column order / type formats / stringify cells), delivery target (`sinkType` + opaque `sinkConfig`) |
| Job | one row per submission; the definition content is **snapshotted** at submit time so later edits never mutate queued work; carries status, row counter, cancel flag and the artifact URI |
| Worker | switchable role inside executor: claims PENDING rows by flipping them to RUNNING inside a transaction (only the rows actually flipped; no `FOR UPDATE SKIP LOCKED` needed), refreshes the row count while scanning, renews the lease and cancels a blocked statement from a background task; RUNNING jobs of lost workers are reaped via `lease_expire_at` |
| Sink | external extension implementing `com.cs.common.datatask.DataTaskSink`, registered either as Spring bean or via `META-INF/services`; definitions select one by `sinkType` |

State machine: `PENDING → RUNNING → SUCCESS | FAILED | CANCELED`. Queued jobs cancel
directly (the manager publishes the `CANCELED` event); running ones are cancelled cooperatively
(the worker honours `cancel_requested` at its progress ticks, and the background lease task
calls `Statement.cancel()` on a statement blocked in `execute()`/`next()` every `lease-seconds/3`;
a driver that cannot cancel falls back to the batch boundary).

### REST surface

Prefix `/datapoly/manager/api/v1/data-task` behind the gateway with the standard
manager login token:

| Method | Path | Purpose |
| --- | --- | --- |
| POST | `/parse?sql=...` | list SQL parameters (reuses the API-assignment capability) |
| POST | `/create` `/update` · GET `/detail/{id}` · DELETE `/delete/{id}` | definition CRUD |
| POST | `/list` | paged definition search (`page/size/searchText`; defaults `{1, 1000}` when `page/size` and `enabled` are omitted) |
| POST | `/preview` | **dry-run**: executes synchronously and returns shaped headers plus up to N rows (default 50, max 200); no job row is created and sinks are untouched; **read-only** — a single `SELECT`/`WITH` query only, writes and multi-statement text are refused |
| POST | `/submit` | `{defId, params}` → `jobId`; required checks & converters match API assignments |
| GET | `/job/{id}` | job detail — frontends poll this for status and `artifactUri` |
| POST | `/jobs/search` | paged records `{defId?, status?}`: `{1, 1000}` when `page/size` are omitted, size capped at 1000, `total` is the real count; loop over pages to fetch every record |
| POST | `/job/{id}/cancel` | cancellation |

### Worker configuration (executor side, `datapoly.data-task.*`)

| Key | Default | Meaning |
| --- | --- | --- |
| `enabled` | `true`(executor) | when false the node serves only the API data plane |
| `workers` | `2` | per-node concurrency cap on a dedicated bounded pool |
| `poll-interval-ms` / `reap-interval-ms` | 5000 / 30000 | claim cadence / lost-worker reap cadence |
| `lease-seconds` | 600 | run lease length, renewed via heartbeats |
| `flush-interval-ms` | 5000 | minimum interval between progress/cancel/heartbeat ticks |
| `fetch-size` | 1000 | JDBC fetchSize for non-MySQL dialects (MySQL switches to streaming `Integer.MIN_VALUE`) |
| `query-timeout-seconds` | 1800 | statement-level timeout backstop |
| `max-rows-default` | 1000000 | global cap when a definition does not set `maxRows` |

### Authoring a delivery provider (e.g. "xlsx to OSS")

Implement two interfaces in a jar dropped onto the **executor classpath**:

```java
public class ExcelOssSink implements com.cs.common.datatask.DataTaskSink {
    public String type() { return "excel-oss"; }   // matches sinkType in definitions

    public SinkSession openSession(SinkRequest req) {
        // req.sinkConfig(): opaque JSON from the definition (passed through verbatim)
        // req.columns()/outputFormats()/submittedBy(): shaped headers, patterns, user
        return new ExcelOssSession(req);
    }
}
```

`SinkSession` semantics: consume positional cell values batch-by-batch in
`writeRows(Iterable<List<Object>>)` (returning false stops reading early); `complete()`
finishes and returns `SinkOutcome{artifactUri, info}` written back onto the job record;
on any failure path the engine calls `abort(cause)` for resource cleanup. Register
either as a host Spring bean or via
`META-INF/services/com.cs.common.datatask.DataTaskSink` (recommended — zero Spring
coupling). For per-cell tweaks (masking, unit conversion) implement
`com.cs.common.datatask.CellDecorator` as a bean; it runs right before delivery.

Security notes:
- `sink_config` is stored **in plain text** in the meta store and passed through
  verbatim — extensions should reference server-hosted credentials/environment settings
  instead of embedding access keys in definitions.
- Anyone able to author definitions effectively gains arbitrary query power over the
  target datasource; scope platform accounts accordingly.
- `${}` raw substitution stays disabled unless a definition explicitly opts in via
  `dollarAllowed=true`; prefer `#{}` parameterization.
- Keep the row cap and statement timeout backstops in place; filter/archival SQL is the
  better lever for very large result sets.

## API assignment extension points (postDebug / postUpdate)

The management-plane **debug execution** (`/assignment/debug`) and **configuration
update** (`/assignment/update`) operations end with a post-extension hook: after the
update transaction has committed, and after a debug run reaches a terminal state
(success or failure both count), every registered processor is invoked in order and the
outcome is broadcast through standard Spring events — audit trails, debug-result
archival or external sync can be added without touching repository code.

Implement `com.cs.core.extension.ApiAssignmentPostProcessor` (datapoly-core; both
methods are empty defaults, override what you need):

```java
public class AuditPostProcessor implements com.cs.core.extension.ApiAssignmentPostProcessor {
    @Override
    public void postDebug(ApiDebugPostContext ctx) {
        // ctx.request()/success()/answer()/logs()/types()/errorMessage()/elapsedMs()
        // both success and failure outcomes fire; answer is the full query result
    }

    @Override
    public void postUpdate(ApiUpdatePostContext ctx) {
        // ctx.request(): the validated update request; ctx.entity(): the saved entity snapshot
    }
}
```

Register either as a host Spring bean (multiple beans execute in `@Order` order) or via
`META-INF/services/com.cs.core.extension.ApiAssignmentPostProcessor` (recommended —
zero Spring coupling); a class registered through both channels fires only once, with
the Spring bean taking precedence.

Alternatively skip the interface and listen to the Spring events
`com.cs.core.extension.ApiAssignmentDebugEvent` / `ApiAssignmentUpdateEvent` with a
plain `@EventListener` (`getContext()` exposes the outcome).

Semantics and boundaries:
- Hooks run **synchronously** on the manager request thread — keep them lightweight and
  offload heavy work yourself.
- A throwing processor is logged (warn) and skipped; the management API response, the
  remaining processors and the event publication are unaffected. The update is already
  committed when the hook fires, so an extension failure never rolls it back.
- The debug context carries the full query result and execution logs; extension jars
  belong to the host trust domain (same model as DataTaskSink) — do not forward results
  to untrusted destinations.

## Application-client authentication algorithms

An application client (management page `/#/setting/client`) selects its authentication
algorithm through `DATAPOLY_APP_CLIENT.auth_type`. The built-in `token` scheme (exchange
`appKey`/`appSecret` at `/token/generate` for a bearer token) is the default and is reserved
for the host implementation; other values are registered by extensions and appear in the
algorithm dropdown when a client is created. Existing clients are backfilled with `token`
and keep their current behavior.

An extension implements `com.cs.common.auth.ClientAuthenticator` (datapoly-common):

```java
public class HmacSha256Authenticator implements ClientAuthenticator {
    public String type() { return "hmac-sha256"; }          // stored value, at most 64 chars
    public String displayName() { return "HMAC-SHA256"; }   // dropdown label
    public boolean requiresRequestBody() { return true; }   // when the body is signed
    public boolean supports(ClientAuthenticationContext ctx) {
        // credential shape only (e.g. X-App-Key/X-Signature/X-Timestamp present);
        // must be cheap and must not read the body
    }
    public String authenticate(ClientAuthenticationContext ctx) {
        // ctx.request() (replay-safe body), ctx.apiPath(), ctx.body(), ctx.client(appKey)
        // throw UnAuthorizedException on failure
    }
}
```

Registration, either way (or both):

1. `META-INF/services/com.cs.common.auth.ClientAuthenticator` (recommended, no Spring coupling);
2. a Spring bean (Boot auto-configuration inside the extension jar, or a host-scanned `@Bean`).

Providers are matched in ascending `order()`; Spring beans sharing an `order()` keep their `@Order`.

Semantics and boundaries:

- an unrecognized credential shape, two providers claiming the same request, a missing
  implementation for a stored `auth_type`, or a mismatch between the configured algorithm and
  the credentials actually used all answer 401 (fail-closed);
- the `token` type is reserved and cannot be overridden; non-`token` clients cannot call
  `/token/generate`;
- client expiry is judged by the executor's `AuthenticationFilter` for **every** algorithm
  (`ClientAccount.isExpired`, the rule the tokens follow): a request past `expire_at` answers
  401, so an implementation neither has to nor should decide it itself. One-shot expiry is
  delivered by the built-in token being consumed, which makes it a `token`-only choice — the
  server rejects the combination and the page greys the option out under another algorithm;
- extension jars go through `lib-extra/` into `lib/common/` and are loaded by both the manager
  (configuration/validation) and the executor (enforcement); the gateway forwards custom
  request headers, so no gateway change is needed;
- with `requiresRequestBody() == true` the framework buffers and replays the body bounded by
  `datapoly.auth.max-body-bytes` (1 MiB by default) and answers 400 when exceeded;
  `ClientAccount` exposes `appSecret` to implementations (required for signature verification);
  implementations must not log or forward it;
- a client row is cached locally for 10s (`datapoly.executor.metadata-cache.*`), so deletions
  and edits become visible on the same window as API deployments and auth groups.

## MCP services (data tools + entity CRUD for agents)

The manager hosts **two independent MCP servers**, both authenticated through the
`?token=` query parameter or an `Authorization: Bearer <token>` request header (a failed
check returns 401; tokens are created on the management UI "MCP tokens" page; address
prefixes are served by `/datapoly/manager/api/v1/mcp/client/endpoint`):

| Server | Endpoint (Streamable HTTP / SSE) | Token required | Purpose |
| --- | --- | --- | --- |
| Data MCP server `datapoly-mcp-server` | `/mcp` · `/mcp/sse` | any MCP token | Call registered data-API tools (business queries) |
| Admin MCP server `datapoly-mcp-admin-server` | `/mcp/admin` · `/mcp/admin/sse` | token with **manage** scope | Full CRUD over DataPoly entities and lifecycle ops |

`/mcp` and `/mcp/admin` are **dual-era Streamable HTTP** endpoints on a single URL
(sessionless — no `Mcp-Session-Id` is issued, and every response is `application/json`):

- **Modern clients (protocol `2026-07-28`)**: no initialize handshake; `server/discover`
  optionally reveals versions and capabilities. Every request carries its version in
  `_meta["io.modelcontextprotocol/protocolVersion"]` plus the `MCP-Protocol-Version` and
  `Mcp-Method` headers (`Mcp-Name` additionally on `tools/call`); a header/body mismatch
  returns 400 + `HeaderMismatch`, an unsupported version returns 400 +
  `UnsupportedProtocolVersionError` (`data.supported` lists the usable versions), and an
  unknown method returns 404 + JSON-RPC `-32601`.
- **Legacy clients (protocols `2025-03-26` – `2025-11-25`)**: the `initialize` handshake
  echoes the requested version (unknown versions are answered with `2025-11-25`);
  notifications always return 202 with no body; method-level errors come back as
  HTTP 200 + a JSON-RPC error (unknown tool `-32602`, unknown method `-32601`).
- `/mcp/sse` and `/mcp/admin/sse` are the old HTTP+SSE transport (protocol `2024-11-05`,
  deprecated by the spec) kept only for existing clients; new integrations should always
  use the single endpoint above. A missing or invalid token is refused with 401 at connect
  as well, and once a session is open **every message re-validates the token that opened
  it**: a token that was deleted (or, on the admin endpoint, lost its manage scope) gets
  401 on its next message and the session is closed, so nothing more is delivered on
  that stream.

### Admin MCP server (letting agents operate DataPoly)

The admin server wraps the manager's entity REST capabilities as tools named
`dp_{entity}_{action}`, covering the whole lifecycle: datasources (list/detail/create/
update/delete/connectivity test/schema/table/column metadata), modules, authorization
groups, API assignments (list/detail/create/update/delete/SQL placeholder parsing/
publish/deploy/retire/batch group change/version list/version detail/revert),
app clients (create/delete/secret/group grants) and MCP configuration (data-tool
registry, MCP token management).

Creating a manage-scoped token (equivalent to an administrator — grant with care):

```bash
# 1. log in to obtain a session token
curl -X POST http://<manager>:8090/datapoly/manager/api/v1/user/login \
  -H 'Content-Type: application/json' -d '{"username":"admin","password":"***"}'
# 2. create the manage token and reveal its plaintext
curl -X POST 'http://<manager>:8090/datapoly/manager/api/v1/mcp/client/create?name=agent-admin&manage=true' \
  -H 'Authorization: Bearer <session-token>'
curl 'http://<manager>:8090/datapoly/manager/api/v1/mcp/client/token/<id>' -H 'Authorization: Bearer <session-token>'
```

Connecting an agent client (Claude Desktop / Cline style config):

```json
{
  "mcpServers": {
    "datapoly-admin": {
      "url": "http://<manager>:8090/mcp/admin?token=<manage-token-plaintext>"
    }
  }
}
```

SSE clients use `http://<manager>:8090/mcp/admin/sse?token=<manage-token-plaintext>`.
Typical agent workflow: `dp_datasource_types` → `dp_datasource_create/test` →
`dp_api_parse_sql` → `dp_api_create` → `dp_api_publish` → `dp_api_deploy` (once online,
`dp_mcp_tool_create` registers the API on the data MCP server for LLM consumption).
SCRIPT-engine APIs are compiled under the sandbox when created, updated, imported or published:
`dp_api_create` / `dp_api_update` / `dp_api_publish` answer an invalid-argument error carrying the
line, column and reason of the first error. `dp_api_validate_script`, like
`POST {V1}/assignment/script/validate`, runs that check without saving: it answers `ok` and the
diagnostics, and never runs the script. Script functions (round 3, C2) have five admin tools: `dp_script_function_list` (paged, keyword), `dp_script_function_get` (the body and parameter declaration by id), `dp_script_function_create` / `dp_script_function_update` (the page's own checks — name, parameters, the compiled body; no rename after creation; the audit column reads `mcp-admin`) and `dp_script_function_delete` (a function some API script calls is reported, `{deleted:false, usages:N}`, not deleted; call again with `force=true` once sure). The module reference, the sandbox boundary and how to read
errors are in the [Groovy script API guide](script.md). A SCRIPT API can set its own script timeout in seconds
(Interface Config tab, 1–86400; empty = the global `DATAPOLY_SCRIPT_TIMEOUT_SECONDS`); it is the
`DATAPOLY_API_ASSIGNMENT.script_timeout_seconds` column (Liquibase `V1_13_0`, additive). Compiled
scripts are cached (`DATAPOLY_SCRIPT_CACHE_SIZE`, 256 entries, 0 disables), and the script pool is sized
by `DATAPOLY_SCRIPT_POOL_CORE_SIZE` / `DATAPOLY_SCRIPT_POOL_MAX_SIZE` / `DATAPOLY_SCRIPT_QUEUE_CAPACITY`
(defaults: processors / twice that / 256). A script may be at most `DATAPOLY_SCRIPT_MAX_LENGTH` UTF-8 bytes
(65,535 by default, the width of the `sql_text` column); a longer one is refused as an argument error at save, publish
and validation (one diagnostic in the editor's lint). The executor's management port exposes
`/actuator/metrics`: `datapoly.script.compile{result}`, `datapoly.script.execute`, `datapoly.script.rejected`, `datapoly.script.timeout`.

The script module surface (`db` / `req` / `resp`): `db` gains `selectValue` / `selectInt` (one row, one column), manual paging `page(sql, bindings, page, size)`, the transaction template `db.transaction { … }`, the single-table chain `db.table(name)` (table and column names must be plain identifiers, every value a bound `?`; `update` / `delete` without a condition are refused) and stored procedures `db.call(sql[, bindings][, options])` (OUT parameters declared in `options.registerOut` with a `java.sql.Types` constant name; the spelling is the driver's, nothing is translated). `req` reads the request headers (`getHeader` / `getHeaderValues` / `hasHeader` / `getHeaderNames`; `Authorization` / `Cookie` / `X-DATAPOLY-*` are on the denylist, `DATAPOLY_SCRIPT_REQ_BLOCKED_HEADERS` adds to it, and the list cannot be probed), the raw body `getBody()`, the method `getHttpMethod()`, the content type and the client address `getClientIp()` (display and audit only, never access control). The new `resp` module lets a script shape its own response: `resp.exit(code, message[, data])` ends the answer with a business code of its choosing (HTTP 200, nothing thrown, no ERROR line, no failure alarm; script codes should start at 4000), `resp.text` / `resp.redirect` write a raw body or a redirect (never cached), `resp.status` / `resp.header` set the status and headers (a non-2xx the script sets itself does not alarm).

**The debug drawer**: a SCRIPT API gains a **Trace** tab — while the run goes, the line of every statement appears in order (consecutive steps on one line folded into "line N ×M"), SQL / print / log entries sit between them and are filterable, a click marks the line in the editor, and a running script can be **stopped** (interrupted at its next loop); events never reach the server log and carry no script text. The drawer remembers an API's last ten runs (parameters, duration, ok/failed and the failing line, refillable from a dropdown; kept per API in the browser's localStorage — not login state, a logout keeps it), has a **Copy as cURL** button above the parameters (the gateway prefix, the method, the path and the JSON body of the declared parameters, the application token as a placeholder), and Cmd/Ctrl-Enter runs the debug while the drawer is open. The editor completes a module's methods after `db.`, the allowed packages and their classes after `import `, a class's members after `Math.`/`BigDecimal.`, the input parameters after `#{` in a SQL string, and for a bare word the script's own local variables before the modules and the keywords; the hover on a module method, a `db.table` chain method or an allowed class name shows the signature and the doc. After the run it gains a **Response** tab (what the script decided: kind, status, headers, code, the first 4 KB of a raw body); when a script fails at run time the editor marks the failing line (`errorLine`: the line of the script class's or its closure's first frame; a failure inside a module lands on the calling line), and the debug answer also replays the records written before the failure. **Content search**: the interface list's search bar gains a "search script / SQL content" input and an engine select — `POST {V1}/assignment/search-content {keyword, engine?}` matches `sql_text` literally (`%` and `_` literal) and lists, per API, the first matching line; a row opens the detail. See the [Groovy script API guide](script.md).

**Script functions** ("Script functions" under the Interface menu, `/interface/function`): register reusable Groovy fragments as parameterized shared functions that API scripts call as `fn.name(…)` (the editor completes the functions and their signatures after `fn.`, the hover shows the doc, and the link in the info opens the function's page). The list page searches by name and pages; the editor takes the name (locked once saved — callers know a function by name), a description, the documentation-only return type, the parameter table (name / type / required / default / remark) and the body in the same Groovy editor as an API's script; its **Debug** drawer runs the body as a script (the declared parameters are the inputs, an optional datasource serves `db`), the **Usages** panel lists the APIs whose script calls it with the first matching line (a row opens the API), and a delete asks first and names the usage count. Permissions follow the matrix's `SCRIPT_FUNCTION` module: a USER reads by default (sees, completes, checks usages) and needs C/U/D granted explicitly to change anything. **With the API import/export** (round 3, C1): exporting an API carries the functions its script (post script included) calls as `fn.xxx(` (`functions[]`, absent when it calls none); the import creates the functions the database lacks (the page's own checks) and **never overwrites an existing one** — an identical one is simply there, a different one is skipped and named in the import answer; the APIs import as before, and a script calling a function neither in the file nor in the database imports all the same with the function listed as missing. The success toast summarizes created, skipped and missing functions.

**Script templates** ("Script Templates" under the Interface menu, `/interface/template`, round 3, D): a template is a whole API recipe — the engine, the body (SQL / SDL / Groovy), the parameter declaration and the post script — to start an API from. Built-in templates ship with the release (a paged query, a transactional multi-table write, an HTTP aggregate, a masking post script, an upload-to-table script); the manager refreshes them by name at every start and they are **neither editable nor deletable** — Copy makes one yours; your own templates can be created, edited and deleted. The new-API page has a "Start from a template" select at the top (fills the engine, body, parameter table and post script; **nothing is saved**); the SCRIPT engine's script tab gains a "Fill from a template" select (asking first when the editor is not empty) and "Save as template" (carries the page's engine, body, parameters and post script to the template page to be named and saved). Permissions follow `SCRIPT_FUNCTION`: R reads and uses, C creates and copies, U/D changes and deletes your own.

**Post script**: a SQL / GraphQL API's Interface Config tab gains a "Post script" editor (those two engines only; the same validation, completion and snippets as the script editor): it runs after the engine answered, `result` is the engine's answer, a non-null return replaces it and no return keeps it, `resp.exit` answers a business check, and the response cache holds the replaced value; the debug drawer runs it too, and a failure on its line is marked in its own editor. Semantics and pitfalls: "Post script" in the script guide.

**Parameter validation**: the parameter table gains two columns, "Validation regex" and "Validation expression" (round 3, B). The regex is a Java regex matched in full, for STRING and STRING arrays (every element); the expression is SpEL over `#value`, the converted value, and must answer `true` — scalars only (disabled on array rows), operators and comparisons only (the cache key expressions' read-only context: no method calls, no `T()`, no `new`; `T(` and `new ` are refused at save); each at most 2,000 characters. Save, update and import check the declaration itself (a regex that compiles, an expression that parses, a default that passes its own validation) and refuse with the parameter's name and the reason; the gateway and the debug drawer answer a value that fails with 400 "Parameter validation failed" naming the parameters (a type mismatch keeps its own 400, reported first). The declarations live in the interface's JSON and travel with import/export and the admin MCP's `dp_api_create/update`.

**File uploads**: the interface's Content-Type dropdown gains `multipart/form-data` (form fields + files): fields join the parameter table as before, files are read into memory through `req.getFile(name)` / `req.getFiles(name)` (limits in the script guide). The debug drawer has no upload; verify through the gateway: `curl -X POST "$GATEWAY/api/demo" -H "Authorization: Bearer <APP_TOKEN>" -F 'name=alice' -F 'f=@a.csv'`.

Security notes:
- A manage token is administrator-equivalent: it can read and write every entity and
  reveal appSecrets and MCP token plaintext — store it like the admin password.
- `/mcp/**` (including the admin endpoints) bypasses the management-UI session auth;
  the exposure surface matches the existing data MCP endpoints and only tokens
  separate privileges. In production, reach the manager through an internal
  network/gateway path only.
- **Creating or modifying a data tool is Admin-only** (`POST /mcp/tool/create` and
  `/mcp/tool/update` are deliberately outside the permission matrix): once registered,
  a tool is callable through `/mcp` with **any** MCP token (bypassing the gateway's
  client-group authorization and the API's `open` flag), so a USER holding the
  create/update cells of the MCP tools module cannot register one. Listing and deleting
  tools stay matrix cells (R/D).
- A server-side failure during a tool call answers the caller with the generic
  internal-error text only; the exception detail stays in the manager's server log.

## Permission Control (Role x Module x Action)

Since v1.8.0 the manager runs authentication and authorization on Spring Security, and `user_role`
is an enforced control rather than a display label:

- **Roles**: ADMIN passes everything; a USER is governed by the permission matrix. The role is read
  from the database row on every request, so role/lock changes apply immediately.
- **Permission matrix**: admins configure a USER's grants per **module x action** on the User
  Management page. Modules mirror the console areas (data sources, API assignments, auth groups,
  API modules, client apps, data tasks, firewall, MCP tokens, MCP tools, nodes & external URLs,
  dashboard stats, system params, alarm config, version snapshots, script functions); actions are **R** (read) /
  **C** (create) / **U** (update, incl. publish/retire/revert) / **D** (delete) / **X** (execute,
  incl. debug/preview/parse/connection test).
- **Decision semantics** (the manager's `PermissionService` is the single judge; rows live in
  `DATAPOLY_USER_PERMISSION`): a module **without a row falls back to read-only**; a **row is
  exact** (no R in the row revokes even the read); C/U/D/X always need an explicit grant. Changes
  take effect on the next request. On save, a module **absent from the request goes back to the
  default**, while an item **present with an empty `actions` list is an explicit "nothing at all, read
  included"**. The console dialog shows the **effective matrix**
  (`GET {V1}/user/permission/effective?username=`: the actions that really apply per module, marked
  as default or customized): unticking everything and saving revokes the module entirely, switching it
  back to "default" restores read-only.
- **Hard rules outside the matrix**: user & permission management, secret plaintexts (appSecret,
  MCP token) and creating/modifying MCP tools are Admin-only, so a granted USER can never elevate
  themselves. The alarm page hides the query string of the webhook address from non-admins.
- **User management** (Admin-only page): create accounts, change roles, lock/unlock, reset
  passwords (revokes every session of the account) and edit the matrix. Guards: you cannot change
  your own role/lock state, and the system must keep at least one usable (unlocked) ADMIN.
- **Console experience**: menus and write buttons trim by permission (single front-side judge in
  `src/utils/permissions.js`); a 403 answers with a "no permission: module/action" toast and stays
  on the page instead of mistaking it for an expired session.
- **Direct REST callers**: denied endpoints answer HTTP 403 + `ResultEntity{code:403}`; a missing
  or dead session answers 401.
