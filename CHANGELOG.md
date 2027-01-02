# Changelog

All notable changes to this project are documented in this file.
The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

### Notes

- Known limitations and operational conventions are documented in
  `AGENTS.md`.

## [Unreleased]

### Added

- Script `db` module, second round: `selectValue(sql[, bindings])` (the first column of the first row as the driver's object, `null` for no row) and `selectInt` (its Integer twin; a non-integer column is an argument error, never a silent 0), `page(sql, bindings, page, size)` (manual paging by a page and size the script computed), `transaction { … }` / `transaction(options) { … }` (the transaction template: begin, run, commit; a Throwable rolls back and is rethrown; answers the closure's result), `table(name)` — the single-table chain: `where()` starts a fresh condition chain, `eq/ne/lt/lte/gt/gte/like/notLike/in/notIn/isNull/isNotNull` each with a boolean overload that appends nothing when false, `or()/and()` connectors, `and { … }/or { … }` nesting, `orderBy/orderByDesc/groupBy`, and `select/selectOne/count/exists/page/insert/batchInsert/update/delete` — table and column names must be plain identifiers (everything else is an argument error before any SQL is assembled), every value a bound `?`, an empty `in` matches nothing and an empty `notIn` everything, `update`/`delete` without a condition are refused; `call(sql[, bindings][, options])` runs a stored procedure in the driver's spelling with its IN parameters bound through `#{}` and its OUT parameters declared in `options.registerOut` (`{index, sqlType}`, a `java.sql.Types` constant name), answering `{out, updateCounts, results}`.
- Script `req` module reads the request: `getHeader/getHeaderValues/hasHeader/getHeaderNames` (a denylist hides `Authorization`, `Cookie` and every `X-DATAPOLY-*` header from every read including the names list — the list cannot be probed; `DATAPOLY_SCRIPT_REQ_BLOCKED_HEADERS` adds to it, `name` or `prefix*`), `getBody()` (the raw parsed body), `getHttpMethod()` (spelled so because `getMethod` is a reflection entry point the sandbox refuses by name), `getContentType()`, `getClientIp()` (the gateway's `X-DATAPOLY-Client-IP`, else the peer address; display and audit only) and `getRemoteAddr()`; a debug run has no request and every request read answers `null`.
- Script `resp` module lets a script shape its own response: `exit(code, message[, data])` answers `{code, message, data}` with a business code of the script's choosing (HTTP status unchanged; nothing thrown, no ERROR line, no failure alarm — script codes should start at 4000), `text(body[, contentType])` / `redirect(url[, status])` replace the serialized result with a raw body or a Location (never cached), `status(code)` / `header(name, value)` apply on top (a non-2xx the script sets itself is its answer, recorded but never alarmed; the container-owned headers are refused).
- A script's run-time failure is placed at the line it came from: the debug answer carries `errorLine` (the first frame of the script's own class, a closure's frames included; a failure inside a module lands on the calling line) and replays the records written before the failure; the editor marks that line as an error through the lint facet; the server log gets one WARN naming the API and the line, never the text.
- `POST {V1}/assignment/search-content {keyword, engine?}` finds a keyword in the script / SQL / GraphQL texts of every API (a literal `LIKE`, `%` and `_` taken literally); the interface list's search bar gains a content keyword and an engine select, and the hits — the API, the first matching line and its head — are listed in a panel above the table, a row opening the API's detail.
- The debug drawer gains a **Response** tab after a SCRIPT run that shows what the script decided through `resp` (kind, status, headers, code, the first 4 KB of a raw body).
- The debug drawer of a SCRIPT API gains a **Trace** tab (the execution trace, M2): while the run goes, the line of every statement appears in order — consecutive steps on one line folded into "line N ×M" — with the SQL / print / log / error events between them (a Log view filterable by kind, SQL with its parameters and cost); a click marks the line in the editor, the editor follows the last step while the run goes and stays on the failing line when it ends; a Stop button cancels the run (the script thread is interrupted), closing the drawer does the same. The script never pauses (no breakpoints, no variable snapshots — decision ④). Behind it: a debug session (`POST {V1}/assignment/debug/session`, `GET …/{id}/events?seq=N` polled every 500 ms, `POST …/{id}/stop`, all `API:X`; a session is for one run and answers to its user only) fed by the **debug compilation** — `ScriptCompiler.compile(text, true)` puts `__dp.step(line)` in front of every statement under the same sandbox checks, the classes live in their own cache (`DATAPOLY_SCRIPT_DEBUG_CACHE_SIZE`, 32). `POST /assignment/debug` keeps its contract and takes an optional `debugSessionId`; a run without one is what it always was. Events carry no script text and never reach the server log; metrics `datapoly.script.debug.session{result=done|stopped|failed}` and `datapoly.script.debug.steps`.
- The Groovy editor completes more (M2, C1): after `import ` the allowed packages and then the public classes of one (`GET {V1}/assignment/script/classes?package=`), after `Math.` / `BigDecimal.` a class's public constructors, methods and fields with their signatures (`GET {V1}/assignment/script/class?name=`; both `API:R`, both reading the sandbox's own three lists and taking no script text; `datapoly.script.completion.extra-classes` lets a host add classes it vouches for), after `#{` inside a SQL string the API's declared input parameters, and for a bare word the script's own local variables before the modules and Groovy's keywords — no type inference. The hover (C2) shows a module method's, a `db.table` chain method's or an allowed class's signature and doc (the completions catalog gains `chains`). The debug drawer (C3) remembers an API's last parameter values and its last ten runs in its own localStorage keys (not login state; a logout keeps them), refills the rows from a picked run, and copies the run as a cURL with the application token as a placeholder; Cmd/Ctrl-Enter runs the debug while the drawer is open (C4).
- A shared function library (M3, D): `DATAPOLY_SCRIPT_FUNCTION` (Liquibase `V1_14_0`, MySQL and PostgreSQL) holds named, parameterized Groovy functions maintained under "Script functions" (`/interface/function`: a list, an editor with a parameter table, a debug drawer that runs the body with the declared parameters as the inputs and an optional datasource for `db`, and a usages panel naming the calling APIs with their first matching line; a function cannot be renamed once saved — callers know it by name — and a delete asks first and names the usage count). API scripts call them as `fn.name(args…)` or `fn.name([a: 1, b: 2])`: a function runs inline on the current thread with the caller's own module instances (the same transaction and connection) and sees only its parameters, the modules and `fn`; parameters bind by declaration order or by name, declared defaults apply, a missing required one is an argument error, and recursion is bounded by a depth of 8 that names the chain. `fn.names()` / `fn.all()` list the callable ones; a body that does not compile is refused at save and left out of the list. Each service reloads its own registry every 10 s (`DATAPOLY_SCRIPT_FUNCTION_REFRESH_SECONDS`; no manager→executor channel). Permissions: the matrix module `SCRIPT_FUNCTION` (R/C/U/D; a USER reads by default, so `fn.` completion and the usage check are everyone's while changing functions needs the matrix). The completions catalog answers `functions[]` — the editor completes them after `fn.` with the signature as the tooltip and a link to the function's page — and `GET {V1}/script-function/{id}/usages` lists the SCRIPT contexts that call a function.
- The post script of SQL / GraphQL APIs (F4): `DATAPOLY_API_ASSIGNMENT.post_script` (Liquibase `V1_15_0`, nullable; an update replaces the whole row, so blank clears it; carried by save, detail, export/import and the admin MCP's `dp_api_create/update`). After the engine answered and before the response cache is written, a Groovy body runs with every module at hand and the answer bound as `result` — a script variable, not a request parameter: a non-null return replaces the answer, null keeps it (in Groovy `def x = 1` has the value 1; only a loop, a bare `return` or an `if` not taken has none), `resp.exit` answers a business code, a raw body or redirect is never cached, headers and status layer onto the answer, and the cache holds the replaced value. Validated at save, update, import and publish by the same sandbox check as the SCRIPT engine's script; the SCRIPT engine ignores the column. The Interface Config tab offers the editor for those two engines (the typed text survives a switch to SCRIPT); the debug drawer runs the post script too and marks a failure on its line in its own editor (`errorSource: post`).
- File uploads through `req.getFile(name)` / `req.getFiles(name)` (F3): the API servlet parses `multipart/form-data` itself under Spring's limits (`spring.servlet.multipart.max-file-size / max-request-size`, executor defaults 10MB / 20MB via `DATAPOLY_UPLOAD_MAX_FILE_SIZE` / `DATAPOLY_UPLOAD_MAX_REQUEST_SIZE`); the form fields join the parameter table the way a form body's do, and the files are read into memory whole — name, filename (as submitted, display only), contentType, size, `bytes()` (a copy), `text([charset])` — never into the parameters, with no stream, no `transferTo` and no file system; altogether at most `DATAPOLY_SCRIPT_REQ_MAX_FILE_BYTES` (default 10MB, 0 or less = no limit of the script's own). A file over either limit, or a request the container refuses, is a 400 before the API's logic runs. The interface's content type dropdown offers `multipart/form-data`; the debug drawer has no upload (verify through the gateway).
- Script `resp` module: `download(bytes | text, filename[, contentType])` answers a **file download** in place of the serialized result (round 3, A1) — `Content-Disposition: attachment` with the filename reduced to its last path segment without control characters or quotes and, for a non-ASCII name, the RFC 5987 `filename*` beside the ASCII one; `application/octet-stream` unless a content type is given; the content in memory whole, at most `DATAPOLY_SCRIPT_RESP_MAX_DOWNLOAD_BYTES` (default 10MB, 0 or less = no limit); never cached. The sources are what a script holds: an uploaded file (`req.getFile('f').bytes()`), the `http` module's `expectBytes()` body, a BLOB column, text it built. The debug drawer's Response tab shows the file's name and size, never its content.
- Script single-table DSL: `db.table(name).save(row[, primary])` inserts the row or updates it when a row with the same primary key exists (round 3, A2). The key column is the one named, else the database's own declaration of the table's primary key (read once per pool and table through `DatabaseMetaData`, either case folding); a composite key, or a table without one when no column is named, is refused, and so is a chain with conditions (a save looks the row up by its key). The row must carry the key's value; the update writes the other columns (blanks skipped), the insert the whole row; a concurrent insert that wins the race turns the insert into one update. Answers `[action: insert|update, key, rows]`. The English documentation texts of the chain's methods, which read "undefined" in the editor, are written out.
- Script `xml` module: `xml.parse(text)` maps XML to Maps/Lists (`@attr`, repeated children as Lists, `#text`); DTD/XXE, depth >64, >100,000 elements or >10 MB refused (round 3, A3).
- Script `yaml` module: `yaml.parse(text)` reads YAML into ordered Maps / Lists (decimals as BigDecimal from their text, integers as Integer / Long / BigInteger, timestamps as Date, several documents as a List) and `yaml.stringify(obj)` writes one-line flow YAML; duplicate keys, global tags, more than 50 collection aliases, 50 levels of nesting, 10 MB and malformed text are argument errors; `org.yaml.snakeyaml` stays off the sandbox allowlist (round 3, A4).
- Interface parameters can declare a validation (round 3, B): `validationRegex` (a Java regex matched in full, on STRING and on every element of a STRING array) and `validationExpr` (SpEL over `#value`, the converted value, answering true — scalars only, in the cache key expressions' read-only context: operators and comparisons, no methods, types or constructors, which are refused at save). Save, update and import check the declaration (a compiling regex, a parsing expression, a default that passes its own validation); the executor and the debug drawer answer a failing value with 400 `api.param.validation.failed` naming the parameters, a type mismatch keeping its own 400 first. The two columns live in the interface's parameter table and travel with JSON, import/export and the admin MCP.
- An API export carries the shared functions its script (post script included) calls (round 3, C1): the import creates the ones the database lacks through the function service's own checks and never overwrites an existing one — identical ones are already there, different ones are skipped and named — imports the APIs as before, and the answer (`ExpImpReport`: assignments, functionsImported, functionsSkipped, functionsMissing) names what a script calls that nobody provides; the import toast summarizes it. Older files carry no functions and import as they did.
- The admin MCP gains five script-function tools (round 3, C2): `dp_script_function_list`, `dp_script_function_get`, `dp_script_function_create` / `dp_script_function_update` (the function page's own checks; the audit column names `mcp-admin`) and `dp_script_function_delete`, which answers the number of calling API scripts instead of deleting until called with `force=true`.
- The debug trace is pushed over an SSE stream (round 3, C3): the drawer fetches a one-shot ticket (`POST …/debug/session/{id}/events/ticket`, API:X, 30 s, single use, bound to the session and its user) and opens an `EventSource` on `GET …/events/stream?ticket=…&after=<seq>` — a path outside the session token's reach because an EventSource sends no headers, with the ticket as its authentication; events arrive as they are added (`id` the seq, `Last-Event-ID` / `after` resume, a keep-alive every 15 s, the stream ends on the terminal state, `X-Accel-Buffering: no`). A stream that fails is reopened with a fresh ticket up to twice, then the 500 ms poll takes over; sessions gain followers and the registry the tickets. Reverse proxies in front of the manager must not buffer the path (build-deploy.md).
- Script templates (round 3, D): `DATAPOLY_SCRIPT_TEMPLATE` (Liquibase `V1_16_0`, MySQL and PostgreSQL) holds whole API recipes — engine, body, parameter declaration, post script — maintained under "Script Templates" (`/interface/template`, governed by the `SCRIPT_FUNCTION` matrix). Five built-in templates ship in the manager's `script-templates.json` and are upserted by name at every start, neither editable nor deletable (Copy makes one yours). The new-API page starts from a template (fills engine, body, parameters and post script, saving nothing); the SCRIPT editor fills from a template and saves the page's recipe as one.
- A SCRIPT API can set its own script timeout in seconds (Interface Config tab, 1–86400; empty = the global `DATAPOLY_SCRIPT_TIMEOUT_SECONDS`): the column `DATAPOLY_API_ASSIGNMENT.script_timeout_seconds` (Liquibase `V1_13_0`, additive; existing rows use the global one), carried by save, detail, export/import, the admin MCP tools and debug.
- `POST {V1}/assignment/script/validate` and the admin MCP tool `dp_api_validate_script` compile a script under the sandbox without running it and answer `ok` plus the diagnostics (line, column, reason, sandbox flag) — the check the editor's lint and the save path share.
- The script engine reports through Micrometer, on the executor's management port (`/actuator/metrics`): `datapoly.script.compile{result=hit|miss|rejected}`, `datapoly.script.execute` (timer), `datapoly.script.rejected` (pool full, 429) and `datapoly.script.timeout`; no script text, parameter value or API name reaches a tag. A pool rejection and a timeout are a WARN line each; a script that fails to compile at run time gets one WARN naming the API and the line (never the text); with the sandbox switched off the executor warns once at startup and once more on the first execution.
- A script longer than `DATAPOLY_SCRIPT_MAX_LENGTH` UTF-8 bytes (default 65,535 — the width of the `DATAPOLY_API_CONTEXT.sql_text` MySQL `text` column, so a longer script could not be stored anyway; 0 disables the limit) is refused at the compile entry before it is parsed: save, update, import, publish and the editor's validation answer an argument error naming its size and the limit, and the executor refuses it the same way — the compile-time denial of service a megabyte script would otherwise be.
- Scripts are compiled once and served from a bounded cache (`DATAPOLY_SCRIPT_CACHE_SIZE`, 256 entries, 0 disables); the script thread pool is configurable (`DATAPOLY_SCRIPT_POOL_CORE_SIZE` / `DATAPOLY_SCRIPT_POOL_MAX_SIZE` / `DATAPOLY_SCRIPT_QUEUE_CAPACITY`, defaulting to the processor count, twice that and 256).

- The Groovy editor validates while you type: 500 ms after a pause (and at once on the Validate button or Cmd/Ctrl-S) the script is compiled under the sandbox through `POST {V1}/assignment/script/validate` and the answer is drawn as lint diagnostics — a sandbox refusal is a warning at the refused expression with the allowed spelling (instanceof instead of `.class`, `def` for an http answer, `map['class']` for a map key), a syntax error an error.
- Script `db` module: `selectAll / selectOne / selectCount / insert / update / delete` take a trailing `Map<String, Object> bindings` argument (`#{name}` resolves from the bindings first and the request parameters second; the request itself is never changed, so a loop passes its computed values without `req.setParam`); `db.batchUpdate(sql, List<List> paramRows)` is the true JDBC batch, atomic in one transaction — a failing row rolls the whole batch back, inside a script transaction it joins it — unlike the non-atomic `batchUpdate(List<String>)`; `db.beginTx([isolation:, propagation:, readOnly:])` opens the transaction under the named options (constant names, case-insensitive; an unknown option or value is an argument error).
- Script `http` module: `timeout(connectMs, readMs)` names the connect and read timeouts of one request (default 2 s / 60 s; 0 = no limit; a client per timeout pair is kept and bounded) and `basicAuth(user, pass)` sets the HTTP Basic `Authorization` header — both per request, like the rest of the builder; `connect(url)` hands out a module without them.
- Script `json` module: `json.parse(text)` answers plain JDK containers (`HashMap` / `ArrayList` at every level, decimals as `BigDecimal`, integers as `Integer` or `Long` by size) and `json.stringify(obj)` writes compact JSON; text that is not JSON is an argument error. The `groovy.json` package stays off the sandbox allowlist — scripts handle JSON through the module only (`groovy-json` 4.0.33 joins `datapoly-core`).
- Script `cache` module takes values of any type the backend keeps (`get` answers the type `put` wrote) and gains `getOrLoad(key, ttlSeconds) { … }` — the cached value, or the closure's answer stored for the TTL, without a single-flight guarantee. A value the backend cannot keep (not serializable, or a class the Redis codec's filter does not admit — a GString, a `groovy.json` container) used to vanish silently and read back as a miss; `cache.put` now reads the entry back and answers an argument error naming the class.
- Script modules: `log.info/warn/error(message, args…)` write the server log (never the debug panel; `print` keeps its meaning) with the API's identity in front of the line; `req.getParam(name)` / `req.hasParam(name)` read the request parameters; `ds.getDB(name)` resolves a datasource by its unique name.
- `GET {V1}/assignment/completions` answers a catalog: `items` (the flat list as before), `modules` (each module's methods with parameters, return type and documentation) and `snippets`. The editor completes a module's methods after its dot (`db.`) with the return type as detail and the signature in the tooltip, applies a method with the cursor inside its parentheses, and ranks the common methods first.

### Changed

- The three editors — SQL windows, the Groovy script, the GraphQL SDL — run on CodeMirror 6 through one Vue 2 wrapper; CodeMirror 5, vue-codemirror, Ace (brace, vue2-ace-editor) leave the bundle. The SQL editor keeps its windows, its height setting and table/column completion (now `@codemirror/lang-sql`: MySQL dialect by default, the schema from the datasource); the GraphQL editor keeps its highlighting including the `"""` blocks of `@sql`; the Groovy editor proposes a module's methods after `db.` (the Ace completer split the prefix without the dot). Tab accepts an open completion and indents otherwise — it used to open the completion list and take the keyboard focus with it.

- The editors' tag rows are grouped: the MyBatis tags (foreach / if / choose / where / trim) sit under a "SQL snippets" label — in the SQL windows and in the Groovy editor, where they go into the `db.*` SQL strings — and the Groovy editor gains a "Groovy snippets" row (the transaction template, an http call with its timeouts, `log`/`json` usage, a paged query) that inserts at the cursor.

- Every editor has a Zoom button: the editor covers most of the viewport with a quarter larger font (a Compartment of the CodeMirror wrapper, so the document and the extensions stay), Restore floats above it and Escape gives it back; the editors' font size is the theme's new `--dp-font-code` token (13px) instead of a number of their own; a long Groovy or GraphQL script folds by indentation through a fold service the stream languages lacked (the fold gutter was already there).

Upgrade notes:

- `GET {V1}/assignment/completions` used to answer the flat list as a JSON array; it now answers an object (`{ items, modules, snippets }`). An extension that read the array reads `items`.
- SCRIPT-engine APIs are compiled, under the sandbox, when saved, updated, imported or published, and a script that does not compile or that the sandbox refuses is rejected with its line, column and reason; until now such a script was only refused at its first debug or online call. Because an update replaces the whole row, an API whose stored script no longer compiles (one that relies on a construct the sandbox allowlist has since stopped admitting, for example) cannot be renamed or otherwise edited until its script is fixed.
- A script that wrote a value the cache backend cannot keep with `cache.put` — a GString, a `groovy.json` container, anything not serializable — used to see it vanish silently and read back as a miss; `cache.put` now answers an argument error for such a value, so a script that relied on the silent drop fails loudly instead. Call `toString()` on a GString before caching it (`json.parse` already answers plain JDK maps and lists).

## [1.11.1] - 2027-01-01

### Added

- Per-API "Allow ${} substitution" switch in the Interface Config tab, off by default: while it is off, save, publish, deploy and revert refuse `${}` in an API's SQL or GraphQL, and an `open=true` public API forbids it regardless; `#{}` parameterization is unaffected. The switch is the new `DATAPOLY_API_ASSIGNMENT.dollar_allowed` column (Liquibase `V1_12_0`, additive; existing rows are off).
- The interface list gains a clearable tri-state "Allow ${} substitution" filter (all / yes / no; clearing it shows every API).

### Changed

Upgrade notes:

- An existing API whose SQL template contains `${}` starts with the switch off: turn on "Allow ${} substitution" in its Interface Config tab before its next save, publish, deploy or revert, otherwise that call is refused.
- The license changes from BSD 3-Clause to the MIT + No Capture License 1.1 (MITNC-1.1): a source-available license (not OSI Open Source) that grants MIT-style rights — including commercial use — to everyone except the Excluded Parties the license text defines. Per-file headers now carry the two-line `SPDX-License-Identifier: LicenseRef-MITNC-1.1` / `Rights-Reserved` pair; vendored third-party code keeps its own notices, and earlier releases remain available under BSD 3-Clause.

### Fixed

- The Groovy script sandbox is an explicit allowlist, not a denylist: Hutool, `ProcessGroovyMethods`, `GroovySystem`, casts/`as` to a class outside the allowlist and `@ASTTest` compile-time closures are refused at compile time, so a script that relied on them no longer compiles; the allowed surface (`java.lang`, `java.util`, `java.math`, `java.text`, `java.time`, `groovy.lang`, `groovy.transform`) still compiles and runs.

## [1.11.0] - 2026-12-20

### Added

- The manager adopts Spring Security: a per-user module × action permission matrix (ADMIN passes everything; a USER's unconfigured module is read-only by default, and a module saved with an empty action set loses even read), every endpoint annotated `@RequirePermission` / `@RequireAdmin`, administrator user management, and `GET {V1}/user/permission/effective?username=` answering an account's effective matrix.
- Client authentication algorithms are chosen per client (`DATAPOLY_APP_CLIENT.auth_type`, default `token`); extensions register through the `ClientAuthenticator` SPI, and a missing, duplicated or mismatched implementation answers 401.
- Data-task enum parameters: parameters marked `params[].isEnum` keep stored candidate values, resolved only through the `DataTaskEnumValueProvider` SPI (a built-in SQL provider); exactly one non-default provider must match. Saving enum content and refreshing enums are administrator-only.
- Interface list: quick online (publish, then deploy the latest version) is the primary action of an offline API and going online with a chosen version moves into the More menu; the toolbar keeps only New Interface, and export, import and the online-doc entry with its switch move into the More menu. The client app list shows the Token Life column again.
- Management UI: a router guard sends an unauthenticated deep link to `/login?redirect=…` and returns there after login, and a 401 clears the local login state. Going offline and the edit page's quick-online ask for confirmation. Dropdowns page through the data (50 rows per page) instead of asking for everything. Management MCP tokens can be created and recognized on the token page (administrators only). The permission dialog shows the effective matrix and tells default grants from explicit ones. The login failure box is no longer swallowed by the popup gate.
- Every request carries a trace id (`X-DATAPOLY-Trace-Id`): the gateway settles it at the entry — the caller's own value when it is shaped like an id, a minted UUID otherwise — stamps it on the routed request and on the answer, and logs two lines per request under it (the access line and a completion line with the status and the seconds it took); manager and executor bind it to their logs (the script pool threads included), so one id ties `gateway_server.log`, `executor_server.log` and `manager_server.log` together. Correlation only: nothing decides on it, and a malformed value is replaced, never logged.
- Real meta-store integration contract (`MetaStoreMySqlTest` / `MetaStorePostgresTest`, Testcontainers: MySQL 8.0 and PostgreSQL 14): every Liquibase changelog is applied on both engines, every hand-written mapper statement is executed on them, and the behavior the two engines must share is pinned (update_time, full-replacement updates, the bounded access-record sweep, the version-create retry). The contract is skipped as a whole when no Docker daemon answers; CI has Docker and runs it.
- Regression tests for what was only faked before: the real security filter chain (permit list, `/error`, headers, CORS, the `@RequirePermission`/`@RequireAdmin` advisor), the gateway source check against forged forwarding headers, the data-task engine (cancel of a blocked statement, resource recovery, preview guard, terminal events, lease statements on real databases), the enum value provider, malformed JSON bodies, an HTTP data source answering an empty list, the firewall fail-closed cases, the method-level 403 mapping, the apidoc switch cache, `I18nUtils` placeholders and the Jedis pool returning its connection.
- CI gains a front-end job (Node 24: `npm ci`, vitest, production build) next to the Maven job.

### Changed

Upgrade notes:

- CORS is off by default (`DATAPOLY_CORS_ALLOWED_ORIGINS` is empty): a cross-origin browser integration, including a local `npm run dev` that talks to the manager directly, must configure its origins on the manager and on the gateway.
- Security headers are at their Spring Security defaults (`X-Frame-Options: DENY`, nosniff, no-store, HSTS on HTTPS): the built-in UI can no longer be framed and its static assets are re-fetched on every page load.
- The update of an interface or a data-task definition is a full replacement: `description`, `cache_key_expr`, `sink_config` and `enum_config` are written on every update, null included, so a caller must send the whole row.
- A BigDecimal in an API response keeps the database precision unless the API configures a scale; the number of decimals now follows the data.
- `apiPageSize` is capped at 1000, the bound the console lists already had.
- Data-task preview is read-only: a definition that is not a single `SELECT`/`WITH` is refused at preview instead of being executed and committed. A definition may no longer declare an OBJECT + array parameter. Two enum value providers supporting one request is an error instead of a silent first-wins.
- Cancelling a data task also cancels a statement blocked in `execute()`/`next()` (the lease task checks the cancel flag), and a reaped job publishes its FAILED event like any other terminal state.
- Datasource credentials that cannot be encrypted are no longer stored in plaintext: the save is refused.
- The Redis cache stores values with Java serialization, so numbers and times keep their types exactly as on Hazelcast; entries written by the previous version are cache misses. The pool's `max-wait` defaults to 2 seconds instead of waiting forever, and `connect-timeout` follows `timeout` when it is not set.
- The metadata-store JDBC URL drops `allowMultiQueries`; `useSSL` and `serverTimezone` follow `MYSQLDB_USE_SSL` / `MYSQLDB_SERVER_TIMEZONE` (defaults unchanged).
- The actuator moves to a dedicated management port (manager 18090 / gateway 18091 / executor 18092, overridable with `DATAPOLY_MANAGEMENT_PORT`) and exposes `metrics`, so the topology page shows CPU, memory and disk again; `/actuator/**` is gone from the service ports and probes must target the management port.
- The launchers honour `JAVA_OPTS` as a full replacement of the built-in 4G heap flags; the gateway access log is written asynchronously; dead configuration is removed (the gateway `/dashboard/**` route, `datapoly.datasource.encrypt`, `datapoly.cache.*`, the manager's `spring.mvc.static-path-pattern`).
- The root `Dockerfile` builds the host extension inside the image when `datapoly-extension/` is in the build context.
- Template expressions read a property only by a literal name (`x.name`, `x['name']`, `x[0]`); `x[someVar]` is refused at save time as a security restriction.
- MCP tools can be created and modified by administrators only.
- Lockout keys (login, token generation) use the client address a trusted gateway or proxy passes through (`X-DATAPOLY-Client-IP`), so one client behind the gateway can no longer be locked out by anyone who knows its id. Access control still judges the peer address alone.
- On PostgreSQL, `update_time` is refreshed by a trigger (V1_11_0) the way MySQL's `ON UPDATE CURRENT_TIMESTAMP` does.
- Inlined `#{}` values use portable quote doubling on every engine; MaxCompute keeps its backslash escaping.
- The access-record sweep deletes in bounded batches (`access.log.clean.batch-size`, default 5000).
- Failure alarms are throttled per API path: one webhook per 60-second window.
- The deprecated SSE transport answers 401 on a bad token and re-validates the token on every message of a session; a tool failure returns a generic message.
- A multipart upload sent to an API whose authentication scheme must read the body is refused with 400 instead of reaching the API without its parts.
- `views/service/interface.vue` and `views/interface/swagger.vue` are marked deprecated (they were never routed).

### Fixed

- `/error/…` sub-paths were behind the login gate: the `/error**` pattern only covered siblings inside the same segment.
- The interface address on the edit page no longer falls back to `http://127.0.0.1:8081/api/` when the gateway address is unknown; the page says the gateway is not configured.
- Viewing a version snapshot from the drawer keeps `commitId` on the route, so a refresh stays on the snapshot; switching the live version updates it.
- The alarm page no longer hands the webhook URL with its credential to ordinary users: non-administrators see the address with the query string cut, and saving that masked value keeps the stored address.
- A public hostname resolving to loopback, an intranet or a cloud metadata address is refused when the alarm webhook connects.
- Deleting the last row of the last page steps back one page on every list page.
- A data API answered HTTP 500 for a JSON body that does not parse; it is refused with 400 (`ERROR_INVALID_ARGUMENT`) and nothing is executed.
- A data API over an HTTP-type data source answered HTTP 500 when the response carried no rows (an `IndexOutOfBoundsException` in the unwrap); it answers 200 with an empty result.
- An engine answering a single `null` (a script whose last statement has no value) answered HTTP 500 (a `NullPointerException`); it answers an empty result.
- A failing command on a pooled Redis connection is no longer hidden behind a failing return of that connection: the command's failure propagates and the cleanup's is kept as a suppressed exception.
## [1.10.0] - 2026-11-22

### Added

- GraphQL engine: one SDL document per API, `Query` fields bound to SQL templates via `@sql` — third engine beside SQL/SCRIPT.
- Admin MCP server `/mcp/admin` (entity CRUD, manage tokens); `/mcp` is dual-era Streamable HTTP (legacy + 2026-07-28 stateless).
- Login sessions persist in `DATAPOLY_LOGIN_TOKEN` (7-day absolute TTL): restarts no longer log everyone out.
- External gateway/manager URLs editable in the UI without restart.
- Interface list: drafts and online in one table (status filter), with version history and quick online.
- DataTask statement sinks: source-side exports (MaxCompute `UNLOAD`) run in the source engine.
- User roles, login-page extension hook; dark UI re-theme, regrouped sidebar, burst error-popups deduplicated.

### Changed

- Baseline: Boot 3.5.16, Cloud 2025.0.3, JDK 25; tests centralized in `datapoly-test` (coverage 26% → 47%).
- Template SQL is plain text: bare `<`/`&` need no escaping; parse failures answer 400 with the reason.
- Executed statements and parameters log at INFO.

### Fixed

- Security: datasource passwords export as ciphertext (stripped if unencrypted), page size capped at 1000, script `env` whitelisted, SSRF/apidoc/sandbox bypasses closed.
- Correctness: Sentinel limiting, Redis/Hazelcast ops, `Instant` JSON, Beijing-time timestamps, driver errors, graceful shutdown, UI clipping.

## [1.9.0] - 2026-09-19

### Added

- DataTask sink contract (net-neutral extension): `SinkRequest` now carries
  `columnMetadata` (per-column JDBC type hints, shaped through the same
  projection as the columns) and the terminal `DataTaskEvent` includes the
  `sinkType`, so typed renderers (spreadsheet-style targets) can format columns
  whose sampled values are null and push notifiers can filter per provider.
- Documentation: `docs/{zh,en}/data-task.md` documents the extended sink
  contract (`columnMetadata`, `DataTaskEvent.sinkType`).
- New data source type ODPS (Alibaba Cloud MaxCompute): `ProductTypeEnum`
  registers `ODPS` (driver `com.aliyun.odps.jdbc.OdpsDriver`, URL template
  `jdbc:odps:http(s)://{host}/api?project=...`, the project name serving as the
  schema). Connections carry the MaxCompute 2.0 data type setting
  (`odps.sql.type.system.odps2=true`) via connection properties, and the
  connection pre-test issues a real `SELECT 1 FROM dual` so AccessKey
  authentication is verified eagerly. No SQL-level pagination rewrite is
  applied: MaxCompute supports `LIMIT m OFFSET n` only together with
  `ORDER BY`, so `apiPageNum`/`apiPageSize` fall through to the driver-side
  result cap (10k rows by default). Driver artifacts live under
  `drivers/odps/odps-3/`; the UI gains an ODPS type icon and About entry.

### Fixed

- Data task streaming memory and completeness: the single statement now executes
  in an explicit transaction (auto-commit restored when handing the connection
  back, DML committed first) so PostgreSQL-family drivers — including Hologres —
  honor `fetch-size` and pull rows in bounded batches instead of buffering the
  whole result set in heap, which caused `Java heap space` / repeated
  `GC overhead limit exceeded` failures on large exports. Also fixed a dropped
  trailing partial batch (fewer than 1000 rows) whenever a result set ended
  normally; both are locked by `DataTaskJobEngineStreamQueryTest`.
- Deployment timezone alignment: the compose MySQL now starts with
  `--default-time-zone=+08:00` (`build-docker/install`, `.devcontainer`) and the devcontainer
  PostgreSQL sets `timezone=Asia/Shanghai`, matching the JDBC `serverTimezone=Asia/Shanghai`
  and the container `TZ=Asia/Shanghai`. Previously the MySQL session timezone defaulted to UTC,
  so `TIMESTAMP` columns (e.g. `DATAPOLY_DATA_TASK_DEF.create_time`/`update_time`) read back
  with an 8-hour shift.
- Asynchronous data task framework (DataTask): manager endpoints under
  `/datapoly/manager/api/v1/data-task/**` for task definitions (SQL + input parameter
  declarations + output reshaping: naming strategy / column aliases / column order /
  type formats) and execution records (submit / status polling / cooperative cancel).
  Executors run jobs through a claiming worker over `DATAPOLY_DATA_TASK_JOB`
  (`FOR UPDATE SKIP LOCKED`, lease + reaper), so no new direct connection between
  manager and executor is introduced. Delivery targets are provided exclusively by
  external `com.cs.common.datatask.DataTaskSink` extensions (Spring bean or
  `META-INF/services`); completion is observable via the standard Spring
  `DataTaskEvent` and via polling the job record endpoint. Liquibase migration
  `log-v1.1.0` adds the two meta-store tables (MySQL & PostgreSQL).
- Documentation: new "异步数据任务 / Async Data Tasks" chapter in docs (zh & en)
  covering the REST surface, lifecycle, worker configuration keys
  (`datapoly.data-task.*`) and the sink extension guide.
- Documentation: full standalone DataTask guide `docs/{zh,en}/data-task.md`
  (prerequisites, end-to-end curl walkthrough, sink authoring/registration,
  worker configuration, security constraints and troubleshooting FAQ).
- API assignment post-extension points: the management-plane `debug` and `update`
  operations now fan out to registered `com.cs.core.extension.ApiAssignmentPostProcessor`
  providers (host Spring bean ordered by `@Order`, or `META-INF/services` with bean
  precedence on duplicate registration; per-hook exception isolation so a throwing
  extension never breaks the API flow) and publish the Spring events
  `ApiAssignmentDebugEvent` / `ApiAssignmentUpdateEvent` carrying the full outcome
  (debug answer/logs/types/error/elapsed, update request + saved entity snapshot).
  Documented in the docs (zh & en) usage chapters.

### Fixed

- `DataTaskSinkRegistry` was missing its Spring stereotype, so manager/executor
  failed to boot with an unresolvable bean; it is now a `@Component` with an
  optional sink list, and Spring-bean sinks take precedence over
  ServiceLoader-discovered ones on duplicate `type()` (as documented).
