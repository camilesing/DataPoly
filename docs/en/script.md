# Groovy script APIs (SCRIPT engine)

> For interface authors. The sandbox from the maintainer's point of view (how the compile-time allowlist and the runtime guards split the work) is in [agents-notes.md](agents-notes.md).

The SCRIPT engine implements an API as one Groovy script: read the request parameters, query the database, call an external HTTP service, touch the cache, and return the answer. The script runs on a dedicated bounded thread pool under a timeout, inside a sandbox that is an **explicit allowlist** — only the modules and the JDK/Groovy subset listed here, everything else is refused at compile time.

## Quick start

1. Create an API and pick **Groovy script** as the execution engine.
2. Write the script. The last expression (or the `return`ed value) is the API's response:

```groovy
// request parameters are bound by name: id and page come from the API's parameter definitions
def user = db.selectOne('select * from t_user where id = #{id}')
def orders = db.selectAll('select * from t_order where user_id = #{id} order by created_at desc')
return [user: user, orders: orders]
```

3. Completion and hover: `db.` lists the module's methods (the signature in the tooltip); after `import ` the allowed packages, then the public classes of one; after `Math.` / `BigDecimal.` a class's public members; after `#{` inside a SQL string the API's declared input parameters; a bare word proposes the script's own local variables first (`def`, assignments, loop variables, closure parameters), then the modules and Groovy's keywords. **No type inference** — the members of a `def x = …` variable are not proposed. The hover on a module method, a `db.table` chain method (`.eq(` and friends) or an allowed class name shows the signature, the return type and the doc.
3. Press **Validate** (or save): the script is **compiled under the sandbox without running**; a syntax error or something outside the allowlist is reported with its line, column and reason (the editor validates as you type and draws the answer as diagnostics 500 ms after a pause). The tag row above the editor has two groups that insert at the cursor — **SQL snippets** (the MyBatis tags, for the `db.*` SQL strings) and **Groovy snippets** (the transaction template, an http call, log/json usage, a paged query); **Zoom** covers the viewport with the editor, Escape or **Restore** gives it back.
4. Debug → save → publish → bring online, like a SQL API.

SQL text binds request parameters with `#{name}` (MyBatis dynamic tags work; comparison operators and `&` are written as they are). `selectOne` returns `null` when nothing is found.

## Module reference

Every object a script can use is a pre-bound variable. The tables follow the `@Comment` annotations of the source.

### `db` — SQL on this API's datasource

| Method | Parameters | Returns | Description |
|---|---|---|---|
| `db.selectAll(sqlOrXml)` | SQL or XML text with dynamic tags | `List<Map>` | all rows |
| `db.selectOne(sqlOrXml)` | same | `Map`, `null` if none | one row |
| `db.selectCount(sqlOrXml)` | same | `Integer` | count |
| `db.selectValue(sqlOrXml)` | same | the first column of the first row as the driver's object (`Integer` / `Long` / `BigDecimal` / `String` / a date …), `null` if no row | one value out of a statement — `count(*)`, `max(price)`; several rows: the first one wins |
| `db.selectInt(sqlOrXml)` | same | `Integer`, `null` if no row | `selectValue` as an integer: a column that is not an integer type (a decimal, text, a date) is an argument error, never a silent 0 |
| `db.page(sqlOrXml)` | same | `List<Map>` | paged query, page/size come from the request (apiPageNum/apiPageSize) |
| `db.page(sqlOrXml, bindings, page, size)` | bindings + page number + page size | `List<Map>` | **manual paging**: the page and size the script names (from 1; under 1 or an overflowing offset is an argument error), the request's paging parameters ignored; `bindings` may be `null` |
| `db.insert(sqlOrXml)` | same | `Map` of generated keys | insert |
| `db.update(sqlOrXml)` | same | `int` affected rows | update |
| `db.delete(sqlOrXml)` | same | `int` | delete |
| `db.batchUpdate(List<String>)` | list of statements | `int` | one statement after another, **not in one transaction, not atomic** |
| `db.batchUpdate(sqlOrXml, List<List> paramRows)` | one statement with rows of values | `int` | **true batch**: atomic in one transaction, a failing row rolls the whole batch back; inside a script transaction it joins it |
| `db.beginTx()` | — | `tx` | begin a transaction, see below |
| `db.beginTx(Map options)` | `isolation` / `propagation` / `readOnly`, each optional | `tx` | begin under the named options; an invalid value is an argument error |
| `db.transaction { … }` | a closure | the closure's answer | **transaction template**: begin, run the closure, commit; a `Throwable` out of the closure (an Error included) rolls back and is rethrown as is. The handwritten template below, without the chance of forgetting the commit |
| `db.transaction(Map options) { … }` | the `db.beginTx(options)` options + a closure | the closure's answer | same, under the named options |
| `db.table(table)` | the table (`schema.table` allowed) | `DbTable` | **the single-table chain**, see "Single-table DSL" below |
| `db.call(sql)` / `db.call(sql, bindings)` / `db.call(sql, bindings, options)` | a stored-procedure call | `Map`: `{out, updateCounts, results}` | **stored procedure**, see "Stored procedures" below |

`selectValue / selectInt / page (manual) / call` take the `bindings` overload too, with the same meaning: `#{name}` resolves from the bindings first and the request parameters second.

`selectAll / selectOne / selectCount / insert / update / delete` each have a second overload with a trailing `Map<String, Object> bindings` argument: `#{name}` resolves from the bindings first and the request parameters second. The bindings are a copy — `req` and the request parameters stay as they were, so a loop passes its computed values without `req.setParam`:

```groovy
for (id in [1, 2]) {
    def user = db.selectOne('select * from t_user where id = #{id}', [id: id])
}
// one statement, many rows: the batch is atomic — one failing row rolls all of them back
def inserted = db.batchUpdate('insert into t_order(user_id, amount) values(#{userId}, #{amount})',
        [[1, 10], [2, 20], [3, 30]])
```

### `tx` — transactions

| Method | Description |
|---|---|
| `tx.commit()` | commit |
| `tx.rollback()` | roll back |

Transaction template (a transaction left open when the script ends is rolled back for you, but be explicit):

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

Without options the isolation level is READ_COMMITTED and the propagation REQUIRED. `db.beginTx(options)` names them: `isolation` is `READ_UNCOMMITTED` / `READ_COMMITTED` / `REPEATABLE_READ` / `SERIALIZABLE` / `DEFAULT` (the datasource's own), `propagation` is `REQUIRED` / `SUPPORTS` / `MANDATORY` / `REQUIRES_NEW` / `NOT_SUPPORTED` / `NEVER` / `NESTED`, `readOnly` is `true` / `false` (the connection is set read-only and the database refuses writes). Names are case-insensitive and may carry the `ISOLATION_` / `PROPAGATION_` prefix of the Spring constants; another key or value is an argument error — a typo never opens a transaction at a level nobody asked for.

```groovy
def tx = db.beginTx([isolation: 'SERIALIZABLE', readOnly: true])
```

The handwritten begin → try → commit → catch → rollback → rethrow above is what `db.transaction { … }` does — use it:

```groovy
// every db.* call and db.batchUpdate(sql, rows) inside the closure joins the transaction; the closure's answer is the call's
def moved = db.transaction {
    db.update('update t_account set balance = balance - #{amount} where id = #{id}')
    db.update('insert into t_flow(account_id, amount) values (#{id}, #{amount})')
    return db.selectValue('select balance from t_account where id = #{id}')
}
// with options:
def n = db.transaction([isolation: 'SERIALIZABLE', readOnly: true]) {
    return db.selectInt('select count(*) from t_account')
}
```

A transaction the closure opens itself with `db.beginTx()` is still rolled back by the end-of-script cleanup.

### Single-table DSL: `db.table(name)`

When a single-table statement does not deserve hand-written SQL, chain it: `db.table('t_user')` answers a `DbTable`; `where()` starts a **fresh** condition chain (several `where()` calls on one `DbTable` never accumulate conditions), and every comparison has a `boolean condition` overload that appends nothing when false — the `<if test>` of the SQL template as a chain:

```groovy
// reads: one row / rows / count / exists / a page
def user = db.table('t_user').where().eq('id', id).selectOne()
def rows  = db.table('t_user').where().eq('status', 'active', status != null)
                            .like('name', "%${kw}%", kw != null)
                            .in('dept_id', deptIds, deptIds != null)
                            .orderByDesc('created_at').select('id', 'name', 'created_at')
def total = db.table('t_user').where().eq('status', 'active').count()
def any   = db.table('t_user').where().isNull('deleted_at').exists()
def page  = db.table('t_user').orderBy('id').page(2, 20)          // the page the script names; page() takes the request's

// connectors: AND by default; or() makes the next comparison an OR; and { … } / or { … } nest a group
// (a flat a OR b AND c follows the database's precedence, a OR (b AND c); a group spells the other reading)
def either = db.table('t_user').where().eq('dept', 'a').or().eq('dept', 'b')
def nested = db.table('t_user').where().gt('age', 20).and { eq('name', 'dan').or().eq('name', 'alice') }.select()

// writes
def keys    = db.table('t_user').insert([name: 'dan', age: 1])                 // the generated keys, like db.insert
def n       = db.table('t_user').batchInsert([[name: 'a', age: 1], [name: 'b', age: 2]]) // the true batch, atomic; every row names the same columns
def updated = db.table('t_user').where().eq('name', 'dan').update([age: 9])      // null and blank values skipped; update(row, true) writes them
def deleted = db.table('t_user').where().eq('name', 'dan').delete()
def saved   = db.table('t_user').save([id: id, name: 'dan', age: 2])      // insert or update by primary key: [action: insert|update, key: id, rows: n]
```

The key column of `save(row[, primary])` is the one named, else the database's own declaration of the table's primary key (read once per pool and table); a composite key, or a table without one when no column is named, is refused, and the row must carry the key's value (its spelling may differ in case from the database's). An existing row is updated in its other columns (blanks skipped as by `update`), a missing one inserted whole; a concurrent insert that hits the unique key turns into one update. The chain's conditions do not take part — a save looks the row up by its key — and a chain with conditions is refused.

Comparisons: `eq / ne / lt / lte / gt / gte / like / notLike / in / notIn / isNull / isNotNull` (`in` takes one value or a List; **an empty List matches nothing for `in` and everything for `notIn`**). Clauses: `orderBy(col)` / `orderBy(col, 'ASC'|'DESC')` / `orderByDesc(col)` / `groupBy(col)`.

**Safety**: the table and column names must be plain identifiers (letters, digits, underscores, one optional `.`) — `db.table('x').where().eq('id; drop table user', 1)` is an argument error before any SQL is assembled; every value is a bound `?`. `update` and `delete` **without a condition are refused** (a whole-table write has to say so with `where().eq(...)`, or use `db.update(sql)` on purpose). The debug records and `print-sql-log` behave as for every `db.*` method (under names like `db.table.select`).

### Stored procedures: `db.call(sql[, bindings][, options])`

```groovy
// IN parameters only: bound through #{} like every db method (a bare ? is left to the driver by the template)
def r = db.call('{call dp_double(#{n})}', [n: 21])
// r = [out: [:], updateCounts: [-1], results: [[[DP_DOUBLE: 42]]]]

// with OUT / INOUT: declare them in options.registerOut — index is the ?'s position in the text (from 1),
// sqlType a java.sql.Types constant name (VARCHAR / INTEGER / DECIMAL / DATE …, VARCHAR by default)
def r = db.call('{call dp_double(#{n}, ?)}', [n: 21], [registerOut: [[index: 2, sqlType: 'INTEGER']]])
// r.out[2] == 42; a declared ? is not bound, the other ?s take the #{} values in order
```

The answer is `{out, updateCounts, results}`: `out` the declared OUT parameters by position (the driver's object), `updateCounts` one count per statement the procedure ran (-1 where it answered a result set), `results` every result set it answered (rows like the select methods'). **The spelling is the driver's**: MySQL `{call proc(?, ?)}`, PostgreSQL `call proc(?, ?)` or `select func(?, ?)` — nothing is translated. A mismatch between the IN placeholders and the bound values is an argument error; a ? inside quotes is text and is not counted, a ? inside a comment counts (the drivers parse no comments, and neither does the `#{}` template). Any key in the options other than `registerOut` is an argument error.


### `fn` — shared functions

An API's script may call the shared Groovy functions the admin registers under **Script Functions** (calling needs R; creating or changing them needs C/U/D on `SCRIPT_FUNCTION` in the permission matrix):

```groovy
def doubled = fn.double(3)          // positional, in the declared order
def total   = fn.sum([a: 1, b: 2])  // or by name, as one Map
def names   = fn.names()           // what may be called
```

| Method | Description |
|---|---|
| `fn.<name>(args...)` | Calls a shared function; the arguments bind in the declared order, or by name as one Map. A required parameter left out — or null — is an argument error; an optional one without a value takes its declared default (converted by its declared type), or null; too many arguments, a name the declaration lacks, or a value the type cannot hold is an argument error naming the function |
| `fn.names()` | The callable functions (enabled and compiling) |
| `fn.all()` | Every function's declaration `{name, description, returns, parameters[]}` |

**A function runs inline in the calling thread** with **the caller's very module instances** (`db`/`tx`/`http`/`req`/`log`…): its `db.*` joins the caller's transaction and connection, and its SQL and `print` land in the same debug records and trace. A function sees **its own parameters + the modules + `fn`** only — never the caller's request parameters or locals (it reads the request through `req`). Recursion, mutual included, is bounded by a call depth of 8, past which the error names the chain. A body that does not compile (refused at save; a stored one gone bad) is refused by name and line when called and is not in `fn.names()`; a disabled function does not exist. Each service reloads every 10 seconds (`DATAPOLY_SCRIPT_FUNCTION_REFRESH_SECONDS`), so a change lands within that.

### `ds` — another datasource

| Method | Parameter | Returns | Description |
|---|---|---|---|
| `ds.getDB(id)` | datasource id | a `db` module | query another database with the same methods as `db` |
| `ds.getDB(name)` | datasource name (unique) | a `db` module | the same, by name |

### `req` — the request parameters and the request itself

| Method | Description |
|---|---|
| `req.setParam(name, value)` | add or overwrite a parameter; later `#{name}` bindings see the new value |
| `req.getParam(name)` | read a parameter, `null` when the request did not carry it |
| `req.hasParam(name)` | whether the request carried the parameter (a `null` value counts as carried) |
| `req.getHeader(name)` | the first value of a request header, `null` when not carried; a header on the **denylist** (`Authorization`, `Cookie`, every `X-DATAPOLY-` internal header, and whatever `datapoly.script.req.blocked-headers` adds) answers `null` too, with one WARN line per execution in the server log |
| `req.getHeaderValues(name)` | every value of a header in order; empty when not carried or denied |
| `req.hasHeader(name)` | whether the header was carried; always `false` for a denied one (the denylist cannot be probed) |
| `req.getHeaderNames()` | the names a script may read, in order; the denied ones are left out |
| `req.getBody()` | the raw Map / List the body was parsed into by its Content-Type, before the declared parameters picked their values; `null` for a GET or an unparsable body; **on a debug run** the parameter table; the **fields only** (no files) on a multipart request |
| `req.getFile(name)` | the **first file** a `multipart/form-data` request submitted under the part name (see "File uploads" below), `null` when there was none; always `null` on a request that is not multipart and on a debug run |
| `req.getFiles(name)` | every file submitted under the part name, in order; empty when there was none, on a request that is not multipart and on a debug run |
| `req.getHttpMethod()` | the HTTP method in upper case (`GET` / `POST` …); `null` on a debug run. Spelled `getHttpMethod` because `getMethod` is a reflection entry point the sandbox refuses by name |
| `req.getContentType()` | the request's Content-Type, `null` when not carried; `null` on a debug run |
| `req.getClientIp()` | the client address: the gateway's `X-DATAPOLY-Client-IP` behind the gateway, else the peer address; `null` on a debug run. **Display and audit only, never access control** (a request that reaches the executor directly can carry anything) |
| `req.getRemoteAddr()` | the peer address (the gateway itself behind the gateway); `null` on a debug run |

The default denylist: `Authorization`, `Cookie`, `X-DATAPOLY-*` (trace id, client address, gateway token). `DATAPOLY_SCRIPT_REQ_BLOCKED_HEADERS` (comma-separated) adds to it; a `name` is an exact match and a `prefix*` a prefix, case-insensitively. Credentials stay between the gateway and the filters — a script never reads them.

**File uploads**: with the API's Content-Type set to `multipart/form-data`, the form fields join the parameter table exactly as an `application/x-www-form-urlencoded` body's do (bound by the declared parameters), the file parts **never enter the parameter table**, and the script reads them through `req.getFile(name)` / `req.getFiles(name)`:

```groovy
def f = req.getFile('f')                       // the first file under that part name; null when none
if (f == null) { resp.exit(4000, 'file f is missing'); return }
def n = req.getFiles('f').size()                 // how many files came under the same name
return [name: f.name, filename: f.filename, type: f.contentType, size: f.size,
        n: f.bytes().length, text: f.text(), gbk: f.text('GBK')]
```

| Property / method | Description |
|---|---|
| `name` / `filename` / `contentType` / `size` | the part name, the file name the client submitted (display only, never a path), the type, the size in bytes |
| `bytes()` | the whole content (a copy; changing it does not change the file) |
| `text()` / `text(charset)` | the content as UTF-8 or as the named charset (an unknown charset is an argument error) |

A file is **read into memory whole** when the request is parsed: no stream, no `transferTo`, no file system, and `toString()` carries no content (it reaches the debug panel and the logs). **Two limits**: the container's from the executor's `spring.servlet.multipart.max-file-size` / `max-request-size` (defaults 10MB / 20MB, env `DATAPOLY_UPLOAD_MAX_FILE_SIZE` / `DATAPOLY_UPLOAD_MAX_REQUEST_SIZE`) — beyond them the container refuses and the API answers 400; the script's own is the total read into memory, `DATAPOLY_SCRIPT_REQ_MAX_FILE_BYTES` (default 10MB, 0 or less = no limit of the script's own) — beyond it 400 as well, **before the API's logic runs**. The debug drawer has no upload (verify through the gateway):

```bash
curl -X POST "$GATEWAY/api/demo" -H "Authorization: Bearer <APP_TOKEN>" -F 'name=alice' -F 'f=@a.csv'
```


### `resp` — the script decides the response

A script may shape its own response (one set of decisions per execution). Every method only **records**; the executor writes when the script is through:

| Method | Description |
|---|---|
| `resp.exit(code, message[, data])` | ends the answer with a **business code** of the script's choosing: the body is `{code, message, data}`, the HTTP status unchanged (200 unless `resp.status` set one). **Nothing is thrown** — no ERROR stack in the server log, no failure alarm. The system's own codes are 0 (success) and the 1xxx family of `ResponseErrorCode`; a script's codes should start at **4000**. The script keeps running; a `return` right after is the usual spelling |
| `resp.text(body[, contentType])` | a raw body in place of the serialized result (`text/plain; charset=UTF-8` by default). **Never enters the API's response cache** |
| `resp.redirect(url[, status=302])` | a redirect in place of the serialized result; the status must be 300–308. **Not cached** either |
| `resp.download(bytes \| text, filename[, contentType])` | a **file download** in place of the serialized result: `Content-Disposition: attachment`, the filename reduced to its last path segment without control characters or quotes (`download` when nothing is left) and, for a non-ASCII name, the RFC 5987 `filename*` beside the ASCII one; the content type defaults to `application/octet-stream` (the two-argument text spelling: `text/plain; charset=UTF-8`). The content lives in memory whole, at most `DATAPOLY_SCRIPT_RESP_MAX_DOWNLOAD_BYTES` per download (default 10MB, 0 or less = no limit) — more is an argument error. **Never cached**. The sources are what a script holds: `req.getFile('f').bytes()`, the `http…expectBytes()` binary body, a BLOB column, text or CSV it built |
| `resp.status(code)` | the HTTP status code (100–599, the last call wins). A non-2xx the script sets **is the script's own answer**: the access record keeps that status, the failure alarm stays quiet (only an exception escaping the script alarms) |
| `resp.header(name, value)` | a response header (a second value of the same name replaces the first); the container-owned `Content-Length` / `Transfer-Encoding` / `Host` / `Connection` are refused (`false`, one WARN) |

```groovy
// a business code: insufficient balance
def balance = db.selectValue('select balance from t_account where id = #{id}')
if (balance < amount) {
    resp.exit(4001, 'insufficient balance', [balance: balance, required: amount])
    return
}
return [ok: true]

// a raw body / a redirect / headers
resp.header('X-Trace-Id', 'abc')
resp.text('<xml><ok/></xml>', 'application/xml; charset=UTF-8')
// or
resp.redirect('/login?next=%2Fx', 307)
```

After a debug run the drawer gains a **Response** tab with what the script decided (kind, status, headers, code, the first 4 KB of a raw body). A `text` / `redirect` response runs the script again on every request (it is never cached), so do not rely on the cache to spare a side effect in such a script.

### `http` — calling external HTTP

A builder; a new instance per execution:

```groovy
def res = http.connect('https://api.example.com/users')
        .param('page', 1)
        .header('X-Token', env.get('example.token'))
        .get()
return res.body
```

| Method | Description |
|---|---|
| `http.connect(url)` | create the request |
| `http.param(key, values…)` / `http.param(Map)` | URL parameters |
| `http.data(key, values…)` / `http.data(Map)` | form parameters |
| `http.header(key, value)` / `http.header(Map)` | headers |
| `http.method(method)` | the method, GET by default |
| `http.body(obj)` | request body |
| `http.contentType(type)` | Content-Type |
| `http.timeout(connectMs, readMs)` | connect / read timeouts in milliseconds, for this request only; default 2 s / 60 s; 0 = no limit |
| `http.basicAuth(user, pass)` | HTTP Basic authorization header (replaces an `Authorization` set before) |
| `http.expectBytes()` / `http.expectString()` | answer as `byte[]` / `String`; by default the body is parsed as JSON |
| `http.get()` / `post()` / `put()` / `delete()` / `execute()` | send; answer a `ResponseEntity` |

Receive the answer as `def` and read `res.body`: `ResponseEntity` itself is not on the allowlist, so `ResponseEntity res = …` is refused.

### `json` — JSON

| Method | Description |
|---|---|
| `json.parse(text)` | parse JSON text into **plain JDK containers** (`HashMap` / `ArrayList` at every level, never `groovy.json.internal.LazyMap`); a decimal stays a `BigDecimal`, an integer is an `Integer` or `Long` by size (one past the Long range overflows instead of widening — pass very large numbers as strings); `null` text answers `null`, text that is not JSON is an argument error |
| `json.stringify(obj)` | serialize a Map / List / string / number / boolean / `null` to **compact** JSON text |

The `groovy.json` package itself is not on the allowlist (a script writing `new JsonSlurper()` is refused): JSON goes through this module and nothing else.

```groovy
def payload = json.parse('{"price": 1.25, "tags": ["a", "b"]}')
return json.stringify([price: payload.price, count: payload.tags.size()])
```

### `xml` — XML

`xml.parse(text)` reads XML into Map/List (`@attr`, repeated child -> List, `#text`); DTD/XXE refused; max 64 deep, 100,000 elements, 10 MB.

| `xml.parse(text)` | Map / List |

### `yaml` — YAML

`yaml.parse(text)` reads YAML into Maps / Lists in document order: integers as Integer / Long / BigInteger, decimals as BigDecimal from their text (never a Double), timestamps as Date, `yes/no/on/off` as booleans (YAML 1.1), quoted scalars as strings; several documents as a List; `null` text answers `null`. `yaml.stringify(obj)` writes one-line flow YAML (GStrings become strings, BigDecimal keeps its scale).

| Method | Description |
|---|---|
| `yaml.parse(text)` | YAML text → Map / List |
| `yaml.stringify(obj)` | Map / List / scalar → one-line YAML |

**Safety**: snakeyaml's `SafeConstructor` — duplicate keys, global tags (`!!com.x.Class`), more than 50 collection aliases (the anchor bomb), deeper than 50 levels and over 10 MB are argument errors; an alias is a copy, never a shared container. `org.yaml.snakeyaml` is not on the sandbox allowlist.

### `env` — configuration

| Method | Description |
|---|---|
| `env.get(key)` / `env.get(key, defaultValue)` | read a property under `datapoly.script.env.*`; a script sees no other configuration (Redis password, AES key, …) |

### `cache` — cache

| Method | Description |
|---|---|
| `cache.get(key)` | read a value: the type it was written with (String, number, Map, List…), `null` when there is none |
| `cache.put(key, value, ttlSeconds)` | write with a TTL; the value goes through the backend's class allowlist (Redis: `java.util` / `java.lang` / `java.math` / `java.sql` / `java.time` and this project's types, serializable) — a value the backend cannot keep (a GString, a `groovy.json` container, a non-serializable object, `null`) is an argument error on the spot, never a silent loss |
| `cache.getOrLoad(key, ttlSeconds) { … }` | the cached value, or the closure's answer stored under the key for the TTL; **no single-flight**: concurrent misses on one key may each run the closure; an answer of `null` is not stored |
| `cache.evict(key)` | remove |

```groovy
def user = cache.getOrLoad('user:' + id, 300) { -> db.selectOne('select * from t_user where id = #{id}') }
```

### `log` — debug output

| Method | Description |
|---|---|
| `log.print(message)` / `log.print(message, args…)` | a record in the **debug panel**; does nothing in an online request |
| `log.info(message, args…)` / `log.warn(…)` / `log.error(…)` | the **server log** (never the panel) with `{}` placeholders; the line starts with `[script <api id/name>]` and the request's trace id is in the log too. A trailing Throwable is attached as the exception, not formatted into the text. Do not write password-like parameters here in passing |

## Post script (SQL / GraphQL APIs)

An API on the SQL or GraphQL engine can carry a Groovy **post script** (Interface Config tab; shown for those two engines only, in the same editor as the SCRIPT engine's script: validation, completion, snippets). It runs after the engine answered and **before the response cache is written**, with every module at hand (`req`/`resp`/`db`/`fn`…) and the request parameters; the engine's answer is bound as the variable `result` — a script variable, not a request parameter: `req.hasParam('result')` is `false`, and a request parameter really named `result` keeps its own value.

```groovy
// masking: a non-null return replaces the answer
return result.collect { row -> row + [phone: String.valueOf(row.phone).replaceAll('(\\d{3})\\d{4}(\\d{4})', '$1****$2')] }
```

- **Replacement**: **a non-null return replaces the answer, `null` keeps it** — forgetting the `return` never turns the result into `null`. Mind Groovy's own rule: **a declaration's value is its initializer**, so a last line `def x = 1` replaces the answer with `1`; a loop, a bare `return` or an `if` not taken is what has no value.
- **`resp` decides the response**: `resp.exit(code, message[, data])` ends with a business code (an "insufficient balance" kind of check), `resp.text` / `resp.redirect` replace the answer with a raw body or a redirect, `resp.status` / `resp.header` layer onto the engine's answer — the same meanings as on the SCRIPT engine; the SQL and GraphQL engines make no such decisions of their own, so nothing conflicts.
- **Cache**: the response cache holds the **replaced** value (a hit answers the masked one); an `exit`, a raw body or a redirect is never cached.
- **Validation**: save, update, import and publish compile the post script under the sandbox (the same check as the SCRIPT engine's script, refused with line and column); an API on the SCRIPT engine ignores the column (its script already answers: neither validated nor run).
- **Debug**: the debug drawer sends the editor's post script along (`postScript`), so the answer is the gateway's; a run-time failure on a post-script line answers `errorSource: post` and the page marks the line in the **post script editor**. The execution trace does not cover the post script (a candidate).
- **Carried**: with save, detail, export/import and the admin MCP's `dp_api_create/update` (`postScript`); an update replaces the whole row, so blank clears it.

## Execution trace (debug)

The debug drawer of a SCRIPT API has a **Trace** tab: while the script runs, every statement reports a `step{line}` just before it executes, and the SQL/`print`/`log` records sit between those steps — so the drawer shows which lines ran, how many times each, and what SQL each step ran. **The script does not pause** (no breakpoints, no variable snapshots — a later version's feature); it runs to the API's timeout as always.

- **How it starts**: opening the drawer opens a debug session (`POST {V1}/assignment/debug/session`) and the run request carries its `debugSessionId`. The events go over an **SSE stream first** (round 3, C3): the drawer fetches a one-shot ticket (`POST …/events/ticket`, 30 s, single use), opens an `EventSource` on `GET …/events/stream?ticket=…&after=<seq>` (an EventSource cannot carry the session token as a header — the ticket is its authentication; events arrive as they are added, `id` is the seq, a reconnect resumes by `Last-Event-ID` / `after`, a keep-alive line every 15 s, the server ends the stream on the terminal state); a stream that fails is reopened with a fresh ticket up to twice, then the 500 ms poll of `GET …/events?seq=N` takes over. A debug run without an id is exactly what it always was (no session, no hook). A session is for one run and answers to the user who opened it only. A reverse proxy in front of the manager must not buffer that path (build-deploy.md).
- **What you see**: the lines in execution order, **consecutive steps on one line folded into "line N ×M"** (a loop's iterations at a glance); a click marks the line in the editor (a tinted line mark that follows the text through edits); while the run goes the editor follows the last step, when it ends the mark stays on the last step (or the failing line); a Log view of the same events filterable by SQL / print / log / error, SQL with its parameters and cost. The ring holds 2000 events; beyond, the oldest are overwritten and the tab says so at the top.
- **Stop**: the Stop button cancels the run (the script thread is interrupted at its next loop or sleep), the answer is `Script execute stopped`, the state reads Stopped. Closing the drawer does the same.
- **What it is**: the hook lives in the **debug compilation** only — `ScriptCompiler.compile(text, true)` puts `__dp.step(line)` in front of every statement, and the classes go to their own cache (`DATAPOLY_SCRIPT_DEBUG_CACHE_SIZE`, 32, key prefix `D`), the production compilation and cache untouched; the sandbox refuses under the debug compilation exactly what it refuses in production (the same checks see the AST the step calls leave). The classes a script declares are not instrumented (they cannot see the script's binding; they run outside the trace like a module call). **Scope**: only SCRIPT APIs open a debug session; the post script of a SQL / GraphQL API is not traced (a candidate). The trace shows the text the debug run executes (the editor's), events carry no script text, SQL parameters and `print` text carry the same sensitivity as the debug log, and **none of it reaches the server log**.
- **Metrics and logs**: `datapoly.script.debug.session{result=done|stopped|failed}` and `datapoly.script.debug.steps` (the hook's calls); one DEBUG line when a session starts and one when it ends (the session id, the state, the event count, the elapsed time — no user, no content).


## The sandbox boundary

The sandbox is an **allowlist**: a type, method or property not listed here is refused at compile time whatever it comes from — JDK, Spring or a third-party library — and a new library on the classpath does not widen it.

**Allowed packages**: `java.lang`, `java.util`, `java.util.regex`, `java.util.stream`, `java.util.function`, `java.math`, `java.text`, `java.time` (with chrono/format/temporal/zone), `groovy.lang`, `groovy.transform`. Static star imports of `java.lang.Math` and of `java.util.`, `java.math.`, `java.text.`, `java.time.`.

**Allowed annotations**: the JDK's (`@Override`, `@Deprecated`, `@SuppressWarnings`, …) and Groovy's `@Field`, `@ToString`, `@EqualsAndHashCode`, `@Canonical`, `@TupleConstructor`, `@MapConstructor`, `@Immutable`, `@Lazy`, `@Singleton`, `@Memoized`, `@Synchronized`, `@Delegate`, …

**What is refused**, by vector:

| Goal | Refused spelling | Allowed spelling |
|---|---|---|
| a type handle | `x.class`, `x.getClass()` | `x instanceof String` for an allowed type; a map's `class` key as `map['class']` |
| reflection / class loading | `Class.forName`, `x.classLoader`, `getMethod`, `newInstance` | none — scripts do not reflect |
| run a command / read a file / open a socket | `'ls'.execute()`, `new File(…)`, `'url'.toURL()`, `java.nio.file.Files` | outbound calls go through the `http` module only |
| threads / processes | `new Thread(…)`, `System.exit`, `Runtime`, `ProcessBuilder`, `Thread.sleep` | none — a script lives under its timeout |
| nested scripts / metaprogramming | `'1+1'.evaluate()`, `new GroovyShell()`, `Eval.me`, `x.metaClass`, `x.&method`, `x.@field`, a dynamic method name `x."$n"()` | none |
| compile-time transforms | `@ASTTest`, `@TypeChecked`, `@CompileStatic`, `@Grab` | not needed |
| the container / third parties | `org.springframework.*`, `cn.hutool.*`, `java.util.concurrent.*`, `java.sql.*`, `java.io.*`, `java.net.*` | the modules: `db`, `http`, `cache`, `env` |

Script authors are trusted: the sandbox is not an isolation boundary for untrusted users, so do not hand out script authoring to untrusted people.

## Validation, saving and reading errors

- **Saving validates**: save, update, import and publish compile the script under the sandbox (the **post script** of a SQL / GraphQL API too, by the same check); one that does not compile or that the sandbox refuses is rejected as an invalid argument with **line, column and reason**. An update replaces the whole row, so an API whose stored script no longer compiles has to be fixed in the script before anything else about it can be edited.
- **Validate button / `POST {V1}/assignment/script/validate`**: compiles without running and answers `ok` plus the diagnostics (line, column, reason, sandbox flag). The admin MCP tool `dp_api_validate_script` is the same check.
- **A refusal reads** `Script sandbox rejected method ['ls'.execute()]: only the script modules and the allowed JDK/Groovy types are available to scripts` — the brackets hold the refused expression, the word before them the rule (type / method / property / receiver type … / annotation / import).
- **Length limit**: a script may be at most `DATAPOLY_SCRIPT_MAX_LENGTH` UTF-8 bytes (default 65,535 — the width of the `DATAPOLY_API_CONTEXT.sql_text` MySQL `text` column, so a longer script could not be stored anyway). A longer script is refused at the compile entry (an argument error naming its size and the limit; one diagnostic in the editor's lint) and is never parsed — megabytes of text compiled on every save, debug and call is the denial of service the limit rules out. 0 = no limit.
- **The line a run-time failure came from**: when a script throws while it runs (or a module call fails), the debug answer carries `errorLine` — the line of the first stack frame of the script's own class (a closure's frames count: the compiler makes them inner classes of the script); a failure inside a module (a SQL syntax error, say) lands on **the line that called it**. The editor marks that line as an error (the same rendering chain as the compile diagnostics, `source: runtime`, replaced by the next validation); the answer's `errorSource` (`script` / `post`) says whether the API's own script or its post script failed, and the line is marked in that editor. The server log gets one WARN line `Script failed at run time (api=…, line=N): exception class`, never the script text. The online response message stays the generic one.
- **Content search**: the interface list's search bar gains a "search script / SQL content" input and an engine select; `POST {V1}/assignment/search-content {keyword, engine?}` runs a literal `LIKE` over `DATAPOLY_API_CONTEXT.sql_text` (`%` and `_` literal; the escape is `!`, which MySQL and PostgreSQL read the same way) and lists, per API, the first matching line and its first 80 characters; a row opens the API's detail.
- **Timeout**: `Script execute timeout after [N] seconds`; the script is interrupted.
- **Pool full**: HTTP 429 `Script execute rejected: too many concurrent scripts` — more concurrent scripts than the pool and its queue take; retry later or size the pool.

## How it runs and how it is configured

| Setting | Default | Configuration |
|---|---|---|
| sandbox | on | `DATAPOLY_SCRIPT_SANDBOX_ENABLED` (escape hatch; off means no allowlist at all — never in production) |
| global timeout | 60 s | `DATAPOLY_SCRIPT_TIMEOUT_SECONDS` |
| per-API timeout | empty = global | "Script timeout (s)" in the Interface Config tab, 1–86400 |
| thread pool | processors / 2×processors / queue 256 | `DATAPOLY_SCRIPT_POOL_CORE_SIZE` / `DATAPOLY_SCRIPT_POOL_MAX_SIZE` / `DATAPOLY_SCRIPT_QUEUE_CAPACITY` |
| compile cache | 256 entries | `DATAPOLY_SCRIPT_CACHE_SIZE`, 0 = compile on every execution |
| debug compile cache | 32 entries | `DATAPOLY_SCRIPT_DEBUG_CACHE_SIZE`: the scripts a debug session compiles (every statement preceded by `__dp.step(line)`) live in their own cache, key prefix `D`, never served from or to the production cache |
| script length limit | 65,535 bytes | `DATAPOLY_SCRIPT_MAX_LENGTH` (UTF-8 bytes), 0 = no limit |
| function reload interval | 10 s | `DATAPOLY_SCRIPT_FUNCTION_REFRESH_SECONDS`: how long the manager's and the executor's function registries (`fn`) stand before reloading |
| `req` denylist | `Authorization`, `Cookie`, `X-DATAPOLY-*` | `DATAPOLY_SCRIPT_REQ_BLOCKED_HEADERS` (comma-separated, `name` or `prefix*`), added to the default |
| upload limits (container) | 10MB / 20MB | executor `spring.servlet.multipart.max-file-size` / `max-request-size` (env `DATAPOLY_UPLOAD_MAX_FILE_SIZE` / `DATAPOLY_UPLOAD_MAX_REQUEST_SIZE`); beyond them the container refuses and the API answers 400 |
| upload limits (script) | 10MB altogether | `DATAPOLY_SCRIPT_REQ_MAX_FILE_BYTES`: the files of one request read into memory altogether; beyond it 400, refused before the API's logic runs; 0 or less = no limit of the script's own |
| post script | none | "Post script" in the Interface Config tab of a SQL / GraphQL API: runs after the engine answered and before the cache is written; a non-null return replaces the result |
| download limit | 10MB | `DATAPOLY_SCRIPT_RESP_MAX_DOWNLOAD_BYTES`: the bytes one `resp.download` may hold in memory, more is an argument error; 0 or less = no limit (executor default 10MB, env `DATAPOLY_SCRIPT_RESP_MAX_DOWNLOAD_BYTES`) |
| metrics | — | executor management port `/actuator/metrics`: `datapoly.script.compile{result=hit\|miss\|rejected}`, `datapoly.script.execute` (timer), `datapoly.script.rejected` (pool full, 429), `datapoly.script.timeout`, `datapoly.script.debug.session{result=done\|stopped\|failed}`, `datapoly.script.debug.steps`; no script text, parameter value, API name or session id in a tag |

A script is compiled once per text and served from the cache afterwards; an edited script is another entry, and rolling back to an older version needs no invalidation. Scripts run on a dedicated pool where the timeout cancels and transactions are cleaned up, with the request's trace id in the logs.
