// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine.impl;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.cs.common.consts.Constants;
import com.cs.common.enums.NamingStrategyEnum;
import com.cs.common.enums.ProductTypeEnum;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.common.service.DisplayRecord;
import com.cs.common.util.TraceIdUtils;
import com.cs.core.driver.DriverLoadService;
import com.cs.core.exec.ExecutorMetadataCache;
import com.cs.core.exec.logger.DebugExecuteLogger;
import com.cs.core.exec.module.DbVarModule;
import com.cs.core.exec.module.HttpModule;
import com.cs.core.exec.module.LogVarModule;
import com.cs.core.util.DataSourceUtils;
import com.cs.persistence.dao.DataSourceDao;
import com.cs.persistence.entity.ApiContextEntity;
import com.cs.persistence.entity.DataSourceEntity;
import com.cs.testing.HutoolSpringStub;
import com.cs.testing.HutoolSpringStub.Registration;
import com.cs.testing.fixtures.DataSources;
import com.cs.testing.fixtures.H2Fixtures;
import com.cs.testing.fixtures.H2TestDatabase;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.*;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.io.File;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static com.cs.testing.ReflectionTestSupport.setField;
import static com.cs.testing.ReflectionTestSupport.setStatic;

/**
 * SCRIPT engine end-to-end over an in-memory H2 database: request parameters and var
 * modules (req/env/db/ds) bound into the sandboxed Groovy shell, transaction handling via
 * {@code db.beginTx()} incl. the leftover-rollback hook, error/timeout/interruption
 * propagation from the dedicated bounded thread pool, and the static completion tables.
 * hutool SpringUtil gets a stub container (HutoolSpringStub) because the module wiring of the
 * engine resolves its collaborators through it.
 */
public class ScriptExecutorServiceTest {

    private HikariDataSource dataSource;
    private ScriptExecutorService engine;
    /** What {@link #installStubBeanFactory()} registered; closed after every test so the registry holds what it held before. */
    private Registration spring;
    /** Pools registered in the JVM-wide DataSourceUtils registry before the test: none may outlive it. */
    private Set<Long> pooledBefore;

    @Before
    public void setUp() throws Exception {
        dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(H2TestDatabase.scratchDb("scriptEngineDb"));
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        H2Fixtures.t_user(dataSource);
        engine = new ScriptExecutorService(dataSource, ProductTypeEnum.MYSQL);
        installStubBeanFactory();
        pooledBefore = DataSourceUtils.getAllDataSourceIdSet();
    }

    @After
    public void tearDown() throws Exception {
        spring.close();
        // ds.getDB(SECONDARY_DS_ID) pools the secondary datasource in the static registry of DataSourceUtils;
        // without the drop its pool and housekeeper thread outlive this class (they used to be closed only
        // when some later test class cleaned the registry up in passing)
        DataSourceUtils.dropHikariDataSource(SECONDARY_DS_ID);
        Assert.assertEquals("a pool registered by a test must not outlive it",
                pooledBefore, DataSourceUtils.getAllDataSourceIdSet());
        if (null != dataSource) {
            dataSource.close();
        }
    }

    // ------------------------------------------------------------------ fixtures

    private static final long SECONDARY_DS_ID = 92077L;

    private int count() throws SQLException {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM t_user")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private static ApiContextEntity script(String text) {
        return new ApiContextEntity(text);
    }

    private Object run(String scriptText) {
        return run(scriptText, Collections.emptyMap());
    }

    private Object run(String scriptText, Map<String, Object> params) {
        List<Object> results = engine.execute(Collections.singletonList(script(scriptText)), params,
                NamingStrategyEnum.CAMEL_CASE, true);
        Assert.assertEquals(1, results.size());
        return results.get(0);
    }

    /** Directory that directly contains the h2 jar (local maven repo): stands in for a driver directory. */
    private static File h2DriverDir() throws Exception {
        File jar = new File(org.h2.Driver.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Assert.assertTrue("h2 must be on the test classpath as a jar: " + jar, jar.isFile());
        return jar.getParentFile();
    }

    /**
     * Installs the container the engine resolves its collaborators from: an Environment carrying the
     * one script-env property the tests read, the datasource DAO, the driver loader and the metadata
     * cache, plus one Spring-managed VarModuleInterface bean that exercises the bean-matching loop
     * (the per-execution instances are created by the engine itself). Closed after every test.
     */
    private void installStubBeanFactory() throws Exception {
        DriverLoadService driverLoadService = new DriverLoadService();
        Map<ProductTypeEnum, Map<String, File>> drivers = new HashMap<>();
        drivers.put(ProductTypeEnum.MYSQL, Collections.singletonMap("test", h2DriverDir()));
        setField(driverLoadService, "drivers", drivers);

        ExecutorMetadataCache metadataCache = new ExecutorMetadataCache();
        metadataCache.init();

        DataSourceEntity secondary = DataSources.h2(SECONDARY_DS_ID, "secondary",
                H2TestDatabase.scratchDb("scriptDsDb"));
        DataSourceDao dataSourceDao = new DataSourceDao() {
            @Override
            public DataSourceEntity getById(Long id) {
                return secondary.getId().equals(id) ? secondary : null;
            }

            @Override
            public DataSourceEntity getByName(String name) {
                return secondary.getName().equals(name) ? secondary : null;
            }
        };

        spring = HutoolSpringStub.install(
                HutoolSpringStub.environment(new java.util.HashMap<String, String>(java.util.Collections.singletonMap(
                        // a secret outside the allowlisted prefix: the env module must never fall back to it
                        "datapoly.script.env.greeting", "hello")) {{ put("spring.redis.password", "s3cret"); }}),
                dataSourceDao, driverLoadService, metadataCache,
                new com.cs.core.exec.module.LogVarModule(),
                new com.cs.core.exec.module.JsonVarModule());
    }

    // ------------------------------------------------------------------ tests

    @Test
    public void simpleExpressionReturnsValue() {
        Assert.assertEquals(42, run("return 6 * 7"));
    }

    /** A second run of the same text is served from the compile cache: one new entry the first time, none after. */
    @Test
    public void theSameScriptIsCompiledOnceAndServedFromTheCacheAfterwards() {
        long before = ScriptClassCache.shared().size();
        Assert.assertEquals("first run compiles", "cache-probe", run("return 'cache-probe'"));
        Assert.assertEquals("one entry for the new text", before + 1, ScriptClassCache.shared().size());
        Assert.assertEquals("second run is served from the cache", "cache-probe", run("return 'cache-probe'"));
        Assert.assertEquals("no second entry for a text the cache holds", before + 1, ScriptClassCache.shared().size());
    }

    @Test
    public void requestParametersAreBoundAsScriptVariables() {
        Map<String, Object> params = new HashMap<>();
        params.put("alpha", 4);
        params.put("beta", 5);
        Assert.assertEquals(20, run("return alpha * beta", params));
    }

    @Test
    public void multipleScriptsRunInOrder() {
        List<Object> results = engine.execute(
                Arrays.asList(script("return 'one'"), script("return 'two'")),
                Collections.emptyMap(), NamingStrategyEnum.CAMEL_CASE, true);
        Assert.assertEquals(Arrays.asList("one", "two"), results);
    }

    @Test
    public void reqModuleMutatesTheSharedParameterMap() {
        Map<String, Object> params = new HashMap<>();
        Assert.assertEquals("ok", run("req.setParam('derived', 'yes'); return 'ok'", params));
        Assert.assertEquals("yes", params.get("derived"));
    }

    @Test
    public void envModuleReadsOnlyAllowlistedProperties() {
        Assert.assertEquals("hello/fallback",
                run("return env.get('greeting') + '/' + env.get('missing', 'fallback')"));
        // "only": a real property outside datapoly.script.env.* is not readable, with or without a default
        Assert.assertEquals("fallback", run("return env.get('spring.redis.password', 'fallback')"));
        Assert.assertNull(run("return env.get('spring.redis.password')"));
    }

    @Test
    public void springManagedModuleBeanIsBoundIntoTheShell() {
        // the log module comes from SpringUtil.getBeansOfType (stubbed here), not from the
        // per-execution news; assert it is reachable and usable from the script
        Assert.assertEquals("logged", run("log.print('hello from script'); return 'logged'"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void dbModuleSelectsOverH2() {
        List<Map<String, Object>> rows = (List<Map<String, Object>>)
                run("return db.selectAll('select name from t_user order by id')");
        Assert.assertEquals(Arrays.asList("alice", "bob", "carol"),
                rows.stream().map(r -> r.get("name")).collect(java.util.stream.Collectors.toList()));
    }

    @Test
    public void dbModuleBindsRequestParameters() {
        Map<String, Object> params = new HashMap<>();
        params.put("who", 2L);
        Map<String, Object> row = (Map<String, Object>)
                run("return db.selectOne('select name from t_user where id = #{who}')", params);
        Assert.assertEquals("bob", row.get("name"));
    }

    @Test
    public void txCommitPersistsWrites() throws SQLException {
        Object result = run("def tx = db.beginTx(); "
                + "db.update(\"insert into t_user(name, age) values ('kept', 1)\"); "
                + "tx.commit(); "
                + "return db.selectCount('select id from t_user')");
        Assert.assertEquals(4, ((Number) result).intValue());
        Assert.assertEquals(4, count());
    }

    /** The bindings overloads and the row batch from a sandboxed script: the request map is never touched by a binding. */
    @Test
    @SuppressWarnings("unchecked")
    public void dbBindingsAndTheRowBatchWorkFromAScript() throws SQLException {
        Map<String, Object> params = new HashMap<>();
        params.put("min", 1L);
        Map<String, Object> result = (Map<String, Object>) run(""
                + "def names = db.selectAll('select name from t_user where id >= #{min}', [min: 2]).collect { it.name }; "
                + "def tx = db.beginTx([isolation: 'SERIALIZABLE']); "
                + "def inserted = db.batchUpdate('insert into t_user(name, age) values(#{name}, #{age})', [['dan', 1], ['eve', 2]]); "
                + "tx.commit(); "
                + "return [names: names, inserted: inserted, total: db.selectCount('select id from t_user'), min: req.getParam('min')]", params);
        Assert.assertEquals(Arrays.asList("bob", "carol"), result.get("names"));
        Assert.assertEquals(2, ((Number) result.get("inserted")).intValue());
        Assert.assertEquals(5, ((Number) result.get("total")).intValue());
        Assert.assertEquals("the binding did not change the request parameter", 1L, result.get("min"));
        Assert.assertEquals(1L, params.get("min"));
        Assert.assertEquals(5, count());
    }

    /** The json module from a sandboxed script: its answer is plain JDK containers, the text it writes is compact. */
    @Test
    @SuppressWarnings("unchecked")
    public void jsonModuleParsesAndSerializesFromAScript() {
        Map<String, Object> result = (Map<String, Object>) run(""
                + "def payload = json.parse('{\"price\": 1.25, \"tags\": [\"a\", \"b\"]}'); "
                + "return [price: payload.price, decimal: payload.price instanceof BigDecimal, plain: payload instanceof HashMap, "
                + "tags: payload.tags.size(), json: json.stringify([ok: payload.tags.size()])]");
        Assert.assertEquals(new java.math.BigDecimal("1.25"), result.get("price"));
        Assert.assertEquals(Boolean.TRUE, result.get("decimal"));
        Assert.assertEquals(Boolean.TRUE, result.get("plain"));
        Assert.assertEquals(2, result.get("tags"));
        Assert.assertEquals("{\"ok\":2}", result.get("json"));
    }

    /** A5: a run-time failure is placed at the script's line — the record, and the WARN line naming it. */
    @Test
    public void aRunTimeFailureIsPlacedOnTheScriptsLineInsideAClosureToo() {
        DebugExecuteLogger.init();
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(ScriptExecutorService.class);
        ch.qos.logback.classic.Level previous = logger.getLevel();
        ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> warns = new ListAppender<>();
        logger.addAppender(warns);
        warns.start();
        try {
            try {
                run("def rows = [1]\nlog.print('x')\nrows.each { n ->\n  throw new IllegalStateException('inside')\n}\n");
                Assert.fail("must fail");
            } catch (IllegalStateException expected) {
                Assert.assertEquals("inside", expected.getMessage());
            }
            com.cs.core.dto.ErrorRecord placed = DebugExecuteLogger.lastError();
            Assert.assertNotNull("the failure is recorded", placed);
            Assert.assertEquals("line 4, inside the closure", 4, placed.getLine());
            Assert.assertEquals(com.cs.core.dto.ErrorRecord.SOURCE_SCRIPT, placed.getSource());
            Assert.assertTrue(placed.getMessage(), placed.getMessage().contains("inside"));
            Assert.assertTrue(placed.getDisplayText(), placed.getDisplayText().contains("line 4"));
            // the WARN names the API and the line, never the script text
            Assert.assertTrue(warns.list.stream().anyMatch(w -> w.getFormattedMessage().contains("line=4")
                    && w.getFormattedMessage().contains("IllegalStateException")));
            // a failure out of a module the script called is placed at the call: the frame is the script's own
            DebugExecuteLogger.init();
            try {
                run("return db.selectAll('select no_such_column from t_user')");
                Assert.fail("must fail");
            } catch (RuntimeException expected) {
                // the translated driver failure
            }
            Assert.assertEquals("the line that called the module", 1, DebugExecuteLogger.lastError().getLine());
        } finally {
            logger.detachAppender(warns);
            logger.setLevel(previous);
            DebugExecuteLogger.clear();
        }
    }

    /** The line resolver on its own: the script class's frames, its closures' frames, the cause chain, nothing else. */
    @Test
    public void scriptLineOfWalksTheCauseChainAndMatchesTheScriptsInnerClassesOnly() {
        Class<?> scriptClass = ScriptExecutorServiceTest.class;
        RuntimeException deepCause = new RuntimeException("deep");
        deepCause.setStackTrace(new StackTraceElement[0]);
        IllegalStateException inner = new IllegalStateException("inner", deepCause);
        inner.setStackTrace(new StackTraceElement[0]);
        IllegalStateException wrapped = new IllegalStateException("outer", inner);
        // a stack with a foreign frame first and the script's class after it
        StackTraceElement[] frames = {
                new StackTraceElement("java.lang.Object", "x", "Object.java", 10),
                new StackTraceElement(scriptClass.getName(), "run", "Script.groovy", 7),
                new StackTraceElement(scriptClass.getName() + "$$_closure1", "doCall", "Script.groovy", 9)};
        wrapped.setStackTrace(frames);
        Assert.assertEquals("the first frame of the script class wins", 7, ScriptExecutorService.scriptLineOf(wrapped, scriptClass));
        // a frame of a class that merely starts with the script's name is not the script's
        wrapped.setStackTrace(new StackTraceElement[]{
                new StackTraceElement(scriptClass.getName() + "Other", "run", "Script.groovy", 3)});
        Assert.assertEquals(0, ScriptExecutorService.scriptLineOf(wrapped, scriptClass));
        // the cause chain is walked
        RuntimeException deep = new RuntimeException("deep");
        deep.setStackTrace(new StackTraceElement[]{
                new StackTraceElement(scriptClass.getName() + "$1", "call", "Script.groovy", 12)});
        RuntimeException outer = new RuntimeException("outer", deep);
        outer.setStackTrace(new StackTraceElement[0]);
        Assert.assertEquals(12, ScriptExecutorService.scriptLineOf(outer, scriptClass));
        // no class (never compiled): nothing to place
        Assert.assertEquals(0, ScriptExecutorService.scriptLineOf(outer, null));
    }

    /** F1: the single-table chain from a sandboxed script, with the closure groups and the boolean overloads. */
    @Test
    public void theTableChainRunsFromAScript() throws SQLException {
        Map<?, ?> result = (Map<?, ?>) run(""
                + "def t = db.table('t_user'); "
                + "def keys = t.insert([name: 'dan', age: 1]); "
                + "def one = t.where().eq('name', 'dan').selectOne(); "
                + "def n = t.where().gt('age', 20).and { eq('name', 'dan').or().eq('name', 'alice') }.select('name').size(); "
                + "def skipped = t.where().eq('name', 'dan', false).count(); "
                + "def batch = t.batchInsert([[name: 'eve', age: 2], [name: 'fax', age: 3]]); "
                + "def updated = t.where().eq('name', 'dan').update([age: 9]); "
                + "def deleted = t.where().eq('name', 'fax').delete(); "
                + "def paged = t.orderBy('id').page(2, 2).collect { it.name }; "
                + "return [one: one.name, n: n, skipped: skipped, batch: batch, updated: updated, deleted: deleted, paged: paged, "
                + "total: t.count(), exists: t.where().eq('name', 'eve').exists()]");
        Assert.assertEquals("dan", result.get("one"));
        // the nested group: age > 20 AND (dan OR alice) — alice alone (dan is 1, and the OR is what lets alice
        // through with dan's name in it at all); a broken OR would answer 0
        Assert.assertEquals(1, result.get("n"));
        Assert.assertEquals(4, result.get("skipped"));
        Assert.assertEquals(2, result.get("batch"));
        Assert.assertEquals(1, result.get("updated"));
        Assert.assertEquals(1, result.get("deleted"));
        // four rows by then (alice, bob, carol, dan; fax is deleted): the second page of two
        Assert.assertEquals(Arrays.asList("carol", "dan"), result.get("paged"));
        Assert.assertEquals(5, result.get("total"));
        Assert.assertEquals(Boolean.TRUE, result.get("exists"));
        Assert.assertEquals(5, count());
        // an identifier that is not a plain name is refused at run time, and nothing reached the table
        try {
            run("return db.table('t_user').where().eq('id; drop table t_user', 1).select()");
            Assert.fail("an injected column must be refused");
        } catch (RuntimeException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("not a valid column name"));
        }
        Assert.assertEquals(5, count());
        try {
            run("return db.table('t_user').delete()");
            Assert.fail("a whole-table delete must be refused");
        } catch (RuntimeException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("no condition"));
        }
        Assert.assertEquals(5, count());
    }

    /** B1: with a debug hook the engine compiles the text with the step calls and binds the hook; without one nothing changes. */
    @Test
    public void aDebugHookMakesTheEngineCompileWithStepsAndBindTheHook() {
        String text = "def n = 1\nreturn n + 1";
        List<Integer> steps = new ArrayList<>();
        engine.setDebugHook(steps::add);
        Assert.assertEquals("the script runs as it would without the hook", 2, run(text));
        Assert.assertEquals("one step per statement, at its line", Arrays.asList(1, 2), steps);
        Assert.assertTrue("the debug cache holds the text", ScriptClassCache.debug().size() > 0);
        long productionBefore = ScriptClassCache.shared().size();
        ScriptClassCache.debug().compile(text);
        Assert.assertEquals("and the production cache does not", productionBefore, ScriptClassCache.shared().size());

        // the same text without the hook: the production class, which has no step call, runs with no hook bound
        engine.setDebugHook(null);
        Assert.assertEquals(2, run(text));
        Assert.assertEquals("no step heard", Arrays.asList(1, 2), steps);
    }

    /** B2: a debug session stops the run — the cancellation reaches the script thread and the loop ends. */
    @Test
    public void aDebugSessionStopsTheRunningScript() throws Exception {
        com.cs.core.exec.debug.DebugSessionRegistry registry = com.cs.core.exec.debug.DebugSessionRegistry.getInstance();
        registry.clear();
        com.cs.core.exec.debug.DebugSession session = registry.open("alice");
        CountDownLatch stepping = new CountDownLatch(3);
        engine.setDebugHook(new com.cs.core.exec.engine.impl.DebugHook() {
            @Override
            public void step(int line) {
                session.step(line);
                stepping.countDown();
            }

            @Override
            public void bound(java.util.concurrent.Future<?> execution) {
                session.bound(execution);
            }
        });
        Thread stopper = new Thread(() -> {
            try {
                stepping.await(5, TimeUnit.SECONDS);
                Assert.assertTrue("the future is bound: the stop cancels it", session.stop());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (AssertionError e) {
                throw e;
            }
        }, "debug-stop-test-stopper");
        stopper.setDaemon(true);
        stopper.start();
        long startedAt = System.currentTimeMillis();
        try {
            // a loop with a statement in its body: the body's step is heard once per iteration
            engine.execute(Collections.singletonList(script("while (true) { def x = 1 }")), Collections.emptyMap(),
                    NamingStrategyEnum.CAMEL_CASE, true);
            Assert.fail("a stopped run must not answer");
        } catch (CommonException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("stopped"));
        }
        stopper.join(5000);
        Assert.assertTrue("far under the global timeout of 60 s", System.currentTimeMillis() - startedAt < 30_000);
        Assert.assertTrue("the steps were heard before the stop", session.lastSeq() >= 3);
    }

    /** D2: fn.name(args) from a sandboxed script — the body runs in the calling thread with the caller's db. */
    @Test
    public void aSharedFunctionRunsInTheCallingThreadWithTheCallersModules() throws SQLException {
        List<com.cs.persistence.entity.ScriptFunctionEntity> rows = new ArrayList<>();
        rows.add(com.cs.persistence.entity.ScriptFunctionEntity.builder().name("double").parameters(
                "[{\"name\":\"n\",\"type\":\"LONG\",\"required\":true}]").script("return n * 2").enabled(true).build());
        rows.add(com.cs.persistence.entity.ScriptFunctionEntity.builder().name("count_users").parameters("[]")
                .script("return db.selectInt('select count(*) from t_user')").enabled(true).build());
        rows.add(com.cs.persistence.entity.ScriptFunctionEntity.builder().name("add_user").parameters(
                "[{\"name\":\"name\",\"type\":\"STRING\",\"required\":true}]")
                .script("return db.update(\"insert into t_user(name, age) values (#{name}, 1)\")").enabled(true).build());
        rows.add(com.cs.persistence.entity.ScriptFunctionEntity.builder().name("broken").parameters("[]")
                .script("return System.exit(0)").enabled(true).build());
        com.cs.core.exec.module.ScriptFunctionRegistry registry = new com.cs.core.exec.module.ScriptFunctionRegistry(() -> rows);
        engine.setFunctionRegistry(registry);

        // the module is bound, the names are listed, a broken body is not among them
        Map<?, ?> listed = (Map<?, ?>) run("return [names: fn.names(), all: fn.all().collect { it.name }]");
        Assert.assertEquals(Arrays.asList("add_user", "count_users", "double"), listed.get("names"));
        Assert.assertEquals(Arrays.asList("double", "count_users", "add_user"), listed.get("all"));

        // positional and by-name calls; a Long argument as the script writes it
        Assert.assertEquals(6, ((Number) run("return fn.double(3)")).intValue());
        Assert.assertEquals(10, ((Number) run("return fn.double([n: 5])")).intValue());
        Assert.assertEquals(3, ((Number) run("return fn.count_users()")).intValue());

        // the function's db is the caller's: its SQL lands in the same debug records, and inside the caller's
        // transaction — rolled back with it
        DebugExecuteLogger.init();
        try {
            Object answer = run("def tx = db.beginTx(); def n = fn.add_user('ghost'); return [n: n, total: fn.count_users()]; tx.rollback()");
            Map<?, ?> result = (Map<?, ?>) answer;
            Assert.assertEquals(1, result.get("n"));
            Assert.assertEquals("seen inside the transaction", 4, ((Number) result.get("total")).intValue());
            List<String> texts = new ArrayList<>();
            for (DisplayRecord record : DebugExecuteLogger.get()) {
                texts.add(record.getDisplayText());
            }
            Assert.assertTrue("the function's insert is in the records: " + texts,
                    texts.stream().anyMatch(t -> t.contains("insert into t_user")));
        } finally {
            DebugExecuteLogger.clear();
        }
        Assert.assertEquals("rolled back with the caller's transaction", 3, count());

        // a broken function names itself; a missing one too; nothing runs
        try {
            run("return fn.broken()");
            Assert.fail("a broken body is refused");
        } catch (RuntimeException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("script.function.broken: broken"));
        }
        try {
            run("return fn.no_such(1)");
            Assert.fail("a missing function is refused");
        } catch (RuntimeException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("script.function.not.found: no_such"));
        }
        Assert.assertEquals(3, count());

        // without a registry the module is still there and simply has nothing: a script that never calls fn runs as before
        engine.setFunctionRegistry(null);
        Assert.assertEquals("plain", run("return 'plain'"));
        Assert.assertEquals(Arrays.asList(), run("return fn.names()"));
    }

    /** A3: the resp module records into the engine's response override; exit throws nothing. */
    @Test
    public void respRecordsIntoTheEnginesOverrideAndExitThrowsNothing() {
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(ScriptExecutorService.class);
        ch.qos.logback.classic.Level previous = logger.getLevel();
        ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> errors = new ListAppender<>();
        logger.addAppender(errors);
        errors.start();
        try {
            Assert.assertEquals("after", run("resp.exit(4001, 'insufficient balance', [due: 9]); return 'after'"));
            com.cs.core.exec.module.ScriptResponseOverride override = engine.getResponseOverride();
            Assert.assertTrue(override.isExit());
            Assert.assertEquals(Integer.valueOf(4001), override.getExitCode());
            Assert.assertEquals(9, ((Map<?, ?>) override.getExitData()).get("due"));
            Assert.assertTrue("exit is not a failure: no ERROR line", errors.list.isEmpty());

            // a fresh execution gets a fresh override: the previous run's decision does not leak
            Assert.assertEquals("ok", run("resp.header('X-A', '1'); resp.status(202); return 'ok'"));
            override = engine.getResponseOverride();
            Assert.assertFalse(override.isExit());
            Assert.assertEquals(Integer.valueOf(202), override.getStatus());
            Assert.assertEquals("1", override.getHeaders().get("X-A"));

            Assert.assertEquals("raw", run("resp.text('<xml/>', 'application/xml'); return 'raw'"));
            Assert.assertTrue(engine.getResponseOverride().isRaw());
            Assert.assertEquals("<xml/>", engine.getResponseOverride().getTextBody());

            Assert.assertEquals("bye", run("resp.redirect('/login', 301); return 'bye'"));
            Assert.assertEquals(301, engine.getResponseOverride().effectiveStatus());
            Assert.assertEquals("/login", engine.getResponseOverride().getRedirectLocation());
        } finally {
            logger.detachAppender(errors);
            logger.setLevel(previous);
        }
    }

    /** A2: the request reaches the script's req module through the engine's request context. */
    @Test
    public void theRequestViewReachesTheReqModuleAndTheDenylistHoldsFromAScript() {
        engine.setRequestContext(com.cs.core.exec.module.RequestView.of("POST", "application/json",
                Collections.singletonMap("Accept", Collections.singletonList("application/json")),
                "10.0.0.7", "203.0.113.9"), Collections.singletonMap("id", 1));
        Map<?, ?> result = (Map<?, ?>) run("return [accept: req.getHeader('Accept'), auth: req.getHeader('Authorization'), "
                + "method: req.getHttpMethod(), ip: req.getClientIp(), body: req.body]");
        Assert.assertEquals("application/json", result.get("accept"));
        Assert.assertNull("a denied header answers null from a script too", result.get("auth"));
        Assert.assertEquals("POST", result.get("method"));
        Assert.assertEquals("203.0.113.9", result.get("ip"));
        Assert.assertEquals(1, ((Map<?, ?>) result.get("body")).get("id"));
    }

    /** A1: the transaction template from a sandboxed script, with the row batch joining it. */
    @Test
    public void transactionTemplateCommitsAndRollsBackFromAScript() throws SQLException {
        Assert.assertEquals("two", run(""
                + "def n = db.transaction { "
                + "  db.batchUpdate('insert into t_user(name, age) values(#{name}, #{age})', [['dan', 1], ['eve', 2]]); "
                + "  return db.selectInt('select count(*) from t_user') == 5 ? 'two' : 'wrong' "
                + "}; return n"));
        Assert.assertEquals(5, count());
        Object caught = run(""
                + "def msg = ''; "
                + "try { "
                + "  db.transaction { "
                + "    db.update(\"insert into t_user(name, age) values ('ghost', 1)\"); "
                + "    throw new IllegalStateException('boom') "
                + "  } "
                + "} catch (IllegalStateException e) { msg = e.message }; "
                + "return [msg: msg, total: db.selectInt('select count(*) from t_user')]");
        Map<?, ?> result = (Map<?, ?>) caught;
        Assert.assertEquals("boom", result.get("msg"));
        Assert.assertEquals("rolled back with the template", 5, ((Number) result.get("total")).intValue());
        Assert.assertEquals(5, count());
        // the manual page and the single-value reads from a script
        Assert.assertEquals("carol", run("return db.page('select name from t_user order by id', null, 3, 1)[0].name"));
        Assert.assertEquals(5, ((Number) run("return db.selectInt('select count(*) from t_user', null)")).intValue());
        Assert.assertEquals("dan", run("return db.selectValue('select name from t_user where name = #{who}', [who: 'dan'])"));
    }
    @Test
    public void txLeftOpenIsRolledBackByExecutorCleanup() throws SQLException {
        // the script never commits: the executor's finally-hook must roll back on the script thread
        Assert.assertEquals("done", run("def tx = db.beginTx(); "
                + "db.update(\"insert into t_user(name, age) values ('ghost', 1)\"); "
                + "return 'done'"));
        Assert.assertEquals(3, count());
    }

    @Test
    public void dsModuleResolvesSecondaryDatasourceById() {
        Assert.assertEquals(1, ((Number) run(
                "return ds.getDB(" + SECONDARY_DS_ID + "L).selectCount('select 1')")).intValue());
        // the script pooled the secondary datasource in the JVM-wide registry: tearDown has to drop it again
        Assert.assertTrue(DataSourceUtils.getAllDataSourceIdSet().contains(SECONDARY_DS_ID));
    }

    @Test
    public void compileErrorPropagatesFromScriptThread() {
        try {
            run("def broken = (");
            Assert.fail("compile error must propagate");
        } catch (org.codehaus.groovy.control.CompilationFailedException expected) {
            // compile-time failure of the sandboxed shell
        }
    }

    @Test
    public void runtimeErrorPropagatesFromScriptThread() {
        try {
            run("throw new IllegalStateException('boom')");
            Assert.fail("runtime error must propagate");
        } catch (IllegalStateException e) {
            Assert.assertEquals("boom", e.getMessage());
        }
    }

    /** The pool is built once from datapoly.executor.script.pool-*: a second call hands back the same pool. */
    @Test
    public void thePoolIsBuiltFromTheConfigurationOnce() throws Exception {
        ThreadPoolExecutor previous = ScriptExecutorService.scriptExecutor();
        setStatic(ScriptExecutorService.class, "scriptExecutor", null);
        try {
            Map<String, String> properties = new HashMap<>();
            properties.put("datapoly.executor.script.pool-core-size", "1");
            properties.put("datapoly.executor.script.pool-max-size", "3");
            properties.put("datapoly.executor.script.queue-capacity", "2");
            ThreadPoolExecutor built;
            try (Registration ignored = HutoolSpringStub.install(HutoolSpringStub.environment(properties))) {
                built = ScriptExecutorService.scriptExecutor();
                Assert.assertSame("built once", built, ScriptExecutorService.scriptExecutor());
            }
            Assert.assertEquals(1, built.getCorePoolSize());
            Assert.assertEquals(3, built.getMaximumPoolSize());
            Assert.assertEquals(2, built.getQueue().remainingCapacity());
            built.shutdown();
        } finally {
            setStatic(ScriptExecutorService.class, "scriptExecutor", previous);
        }
    }

    /** A maximum under the core size is not a smaller pool but an invalid one: the core size wins. */
    @Test
    public void aMaximumBelowTheCoreSizeIsRaisedToIt() throws Exception {
        ThreadPoolExecutor previous = ScriptExecutorService.scriptExecutor();
        setStatic(ScriptExecutorService.class, "scriptExecutor", null);
        try {
            Map<String, String> properties = new HashMap<>();
            properties.put("datapoly.executor.script.pool-core-size", "4");
            properties.put("datapoly.executor.script.pool-max-size", "2");
            properties.put("datapoly.executor.script.queue-capacity", "not a number");
            ThreadPoolExecutor built;
            try (Registration ignored = HutoolSpringStub.install(HutoolSpringStub.environment(properties))) {
                built = ScriptExecutorService.scriptExecutor();
            }
            Assert.assertEquals(4, built.getMaximumPoolSize());
            Assert.assertEquals("a value that is not a number falls back to the default", 256, built.getQueue().remainingCapacity());
            built.shutdown();
        } finally {
            setStatic(ScriptExecutorService.class, "scriptExecutor", previous);
        }
    }

    /** A per-API timeout replaces the global one: one second here against the global sixty. */
    @Test
    public void aPerApiTimeoutReplacesTheGlobalOne() throws Exception {
        ScriptExecutorService timed = new ScriptExecutorService(dataSource, ProductTypeEnum.MYSQL);
        timed.setScriptTimeoutSeconds(1L);
        try {
            timed.execute(Collections.singletonList(script("while (true) { }")), Collections.emptyMap(),
                    NamingStrategyEnum.CAMEL_CASE, true);
            Assert.fail("the API's own timeout must cut the loop");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INTERNAL_ERROR, e.getCode());
            Assert.assertTrue("message names the API's timeout: " + e.getMessage(), e.getMessage().contains("[1]"));
        }
    }

    /** req reads what the request carried; a parameter set by the script itself is one of them from then on. */
    @Test
    public void reqModuleReadsParametersAndDsResolvesADatasourceByName() {
        Map<String, Object> params = new HashMap<>();
        params.put("id", 5);
        params.put("note", null);
        Map<?, ?> result = (Map<?, ?>) run("return [id: req.getParam('id'), has: req.hasParam('id'), nullCarried: req.hasParam('note'), "
                + "missing: req.hasParam('nope'), missingValue: req.getParam('nope'), "
                + "byName: ds.getDB('secondary').selectCount('select 1')]", params);

        Assert.assertEquals(5, result.get("id"));
        Assert.assertEquals(Boolean.TRUE, result.get("has"));
        Assert.assertEquals("a parameter sent with a null value is carried", Boolean.TRUE, result.get("nullCarried"));
        Assert.assertEquals(Boolean.FALSE, result.get("missing"));
        Assert.assertNull(result.get("missingValue"));
        Assert.assertEquals(Integer.valueOf(1), result.get("byName"));
    }

    @Test
    public void anUnknownDatasourceNameIsNamedInTheError() {
        try {
            run("return ds.getDB('no-such-datasource').selectCount('select 1')");
            Assert.fail("an unknown name must be refused");
        } catch (RuntimeException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("no-such-datasource"));
        }
    }

    /** The executor names the API in the MDC, and the script's own log lines carry it. */
    @Test
    public void scriptLogLinesNameTheApiTheExecutorSet() {
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(LogVarModule.class);
        ch.qos.logback.classic.Level previous = logger.getLevel();
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> lines = new ch.qos.logback.core.read.ListAppender<>();
        logger.setLevel(ch.qos.logback.classic.Level.INFO);
        logger.addAppender(lines);
        lines.start();
        try {
            engine.setScriptApiRef("7/demo");
            run("log.info('rows: {}', 3)");
            Assert.assertTrue("the pool thread's MDC must not leak into the next task", null == MDC.get(Constants.SCRIPT_API_MDC_KEY));
            Assert.assertEquals(1, lines.list.size());
            Assert.assertEquals("[script 7/demo] rows: 3", lines.list.get(0).getFormattedMessage());
        } finally {
            logger.detachAppender(lines);
            logger.setLevel(previous);
        }
    }

    @Test
    public void scriptTimeoutCancelsInfiniteLoop() throws Exception {
        // the handle puts the configured timeout back however the test exits
        try (AutoCloseable ignored = setStatic(ScriptSandboxConfiguration.class, "timeoutSeconds", 1L)) {
            run("while (true) { }");
            Assert.fail("infinite loop must hit the timeout");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INTERNAL_ERROR, e.getCode());
            Assert.assertTrue("message must mention the timeout: " + e.getMessage(),
                    e.getMessage().contains("timeout"));
        }
    }

    /** Micrometer: the execution timer, the timeout and the pool rejection counters, through the real paths. */
    @Test
    public void theMetricsCountAnExecutionATimeoutAndAPoolRejection() throws Exception {
        io.micrometer.core.instrument.simple.SimpleMeterRegistry registry = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        setStatic(ScriptMetrics.class, "registry", registry);
        ThreadPoolExecutor previousPool = ScriptExecutorService.scriptExecutor();
        try {
            // a text no other test compiled: the shared cache has never seen it
            Assert.assertEquals("metrics-probe", run("return 'metrics-probe'"));
            Assert.assertEquals(1D, registry.timer("datapoly.script.execute").count(), 0D);
            Assert.assertEquals(1D, registry.counter("datapoly.script.compile", "result", "miss").count(), 0D);
            Assert.assertEquals("metrics-probe", run("return 'metrics-probe'"));
            Assert.assertEquals(1D, registry.counter("datapoly.script.compile", "result", "hit").count(), 0D);
            Assert.assertEquals(2D, registry.timer("datapoly.script.execute").count(), 0D);

            try (AutoCloseable ignored = setStatic(ScriptSandboxConfiguration.class, "timeoutSeconds", 1L)) {
                try {
                    run("while (true) { }");
                    Assert.fail("infinite loop must hit the timeout");
                } catch (CommonException expected) {
                    // the 429/timeout family of answers
                }
            }
            Assert.assertEquals(1D, registry.counter("datapoly.script.timeout").count(), 0D);
            // a timeout is not an execution in the timer: it never completed
            Assert.assertEquals(2D, registry.timer("datapoly.script.execute").count(), 0D);

            // a pool of one thread and one queued task: the third concurrent script is refused
            ThreadPoolExecutor tiny = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(1), new ThreadPoolExecutor.AbortPolicy());
            setStatic(ScriptExecutorService.class, "scriptExecutor", tiny);
            try (AutoCloseable ignored = setStatic(ScriptSandboxConfiguration.class, "timeoutSeconds", 1L)) {
                List<Thread> callers = new ArrayList<>();
                for (int i = 0; i < 2; i++) {
                    Thread caller = new Thread(() -> {
                        try {
                            engine.execute(Collections.singletonList(script("while (true) { }")), Collections.emptyMap(),
                                    NamingStrategyEnum.CAMEL_CASE, true);
                        } catch (RuntimeException expected) {
                            // cut by the timeout
                        }
                    });
                    callers.add(caller);
                    caller.start();
                }
                // both callers hold the pool's one thread and its one queue slot
                long deadline = System.currentTimeMillis() + 5000;
                while (tiny.getActiveCount() + tiny.getQueue().size() < 2 && System.currentTimeMillis() < deadline) {
                    Thread.yield();
                }
                Assert.assertEquals(2, tiny.getActiveCount() + tiny.getQueue().size());
                try {
                    engine.execute(Collections.singletonList(script("return 'never'")), Collections.emptyMap(),
                            NamingStrategyEnum.CAMEL_CASE, true);
                    Assert.fail("a full pool must refuse the third script");
                } catch (CommonException e) {
                    Assert.assertEquals(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS, e.getCode());
                }
                Assert.assertEquals(1D, registry.counter("datapoly.script.rejected").count(), 0D);
                for (Thread caller : callers) {
                    caller.join(10000);
                }
            }
        } finally {
            setStatic(ScriptExecutorService.class, "scriptExecutor", previousPool);
            setStatic(ScriptMetrics.class, "registry", null);
            registry.close();
        }
    }

    /** With the sandbox off the executor warns once, on the first execution, and never again. */
    @Test
    public void withTheSandboxOffTheFirstExecutionWarnsOnce() throws Exception {
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(ScriptExecutorService.class);
        ch.qos.logback.classic.Level previous = logger.getLevel();
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> lines = new ch.qos.logback.core.read.ListAppender<>();
        logger.setLevel(ch.qos.logback.classic.Level.WARN);
        logger.addAppender(lines);
        lines.start();
        try (AutoCloseable restored = setStatic(ScriptSandboxConfiguration.class, "sandboxEnabled", false);
             AutoCloseable unwarned = setStatic(ScriptExecutorService.class, "sandboxOffWarned", false)) {
            Assert.assertEquals("unsandboxed", run("return 'unsandboxed'"));
            Assert.assertEquals("unsandboxed", run("return 'unsandboxed'"));
            Assert.assertEquals("one warning, not one per execution", 1, lines.list.size());
            Assert.assertTrue(lines.list.get(0).getFormattedMessage(),
                    lines.list.get(0).getFormattedMessage().contains("sandbox is disabled"));
        } finally {
            logger.detachAppender(lines);
            logger.setLevel(previous);
        }
    }

    @Test
    public void interruptWhileWaitingPropagates() throws Exception {
        CountDownLatch interruptSent = new CountDownLatch(1);
        AtomicReference<CommonException> caught = new AtomicReference<>();
        Thread main = Thread.currentThread();
        Thread interrupter = new Thread(() -> {
            try {
                Thread.sleep(300);
            } catch (InterruptedException ignored) {
                // never happens: this is the interrupter
            }
            main.interrupt();
            interruptSent.countDown();
        }, "script-test-interrupter");
        interrupter.setDaemon(true);
        interrupter.start();
        try {
            run("while (true) { }");
            Assert.fail("interrupted wait must fail");
        } catch (CommonException e) {
            caught.set(e);
        } finally {
            // the engine re-sets the interrupt flag on the caller thread: clear it before blocking again
            Thread.interrupted();
            Assert.assertTrue(interruptSent.await(5, java.util.concurrent.TimeUnit.SECONDS));
            Thread.interrupted();
        }
        Assert.assertEquals(ResponseErrorCode.ERROR_INTERNAL_ERROR, caught.get().getCode());
    }

    /**
     * Regression: the debug records live in a ThreadLocal that only the request thread
     * initialised, while the script was evaluated on a pool thread — every log/db record was
     * dropped there, so the SCRIPT engine's debug panel never showed any log.
     */
    @Test
    public void debugRecordsWrittenOnTheScriptThreadReachTheRequestThread() {
        DebugExecuteLogger.init();
        try {
            Object count = run("log.print('hello-from-script'); "
                    + "return db.selectCount('select id from t_user')");
            Assert.assertEquals(3, ((Number) count).intValue());

            int recorded = DebugExecuteLogger.get().size();
            Assert.assertTrue("log and sql records are both expected: recorded=" + recorded, recorded >= 2);
            List<String> texts = new ArrayList<>();
            for (DisplayRecord record : DebugExecuteLogger.get()) {
                texts.add(record.getDisplayText());
            }
            Assert.assertTrue("the script log must be recorded: " + texts,
                    texts.contains("hello-from-script"));
            Assert.assertTrue("the db module's sql must be recorded: " + texts,
                    texts.stream().anyMatch(text -> text.contains("select id from t_user")));

            // the request thread's own binding survived the script thread's cleanup
            DebugExecuteLogger.add("written after the execution");
            Assert.assertEquals("a direct add on the request thread still lands in the list",
                    recorded + 1, DebugExecuteLogger.get().size());
        } finally {
            DebugExecuteLogger.clear();
        }
    }

    /**
     * The script runs on a pool thread; the trace id lives in the MDC of the request thread. It is
     * handed over with the debug records, so the db module's {@code ExecuteSQL} lines of this
     * request carry the request's id — and the id does not linger on the pool thread afterwards.
     */
    @Test
    public void theRequestTraceIdReachesTheScriptThreadAndLeavesItAgain() {
        String traceId = TraceIdUtils.generate();
        Logger dbLogger = (Logger) LoggerFactory.getLogger(DbVarModule.class);
        Level previousLevel = dbLogger.getLevel();
        ListAppender<ILoggingEvent> lines = new ListAppender<>();
        dbLogger.setLevel(Level.INFO); // the suite may have left the root logger above INFO
        lines.start();
        dbLogger.addAppender(lines);
        MDC.put(Constants.TRACE_ID_MDC_KEY, traceId);
        try {
            Assert.assertEquals(3, ((Number) run("return db.selectCount('select id from t_user')")).intValue());
            Assert.assertFalse(lines.list.isEmpty());
            for (ILoggingEvent event : lines.list) {
                Assert.assertTrue(event.getFormattedMessage(), event.getFormattedMessage().startsWith("ExecuteSQL [db.selectCount]"));
                Assert.assertEquals("the ExecuteSQL line is filed under the request",
                        traceId, event.getMDCPropertyMap().get(Constants.TRACE_ID_MDC_KEY));
            }

            // a script outside any request: no id on the pool threads that just carried one
            MDC.clear();
            lines.list.clear();
            for (int i = 0; i < Runtime.getRuntime().availableProcessors() + 2; i++) {
                run("return db.selectCount('select id from t_user')");
            }
            Assert.assertFalse(lines.list.isEmpty());
            for (ILoggingEvent event : lines.list) {
                Assert.assertNull("no id may linger on a pool thread: " + event.getMDCPropertyMap(),
                        event.getMDCPropertyMap().get(Constants.TRACE_ID_MDC_KEY));
            }
        } finally {
            MDC.clear();
            dbLogger.detachAppender(lines);
            lines.stop();
            dbLogger.setLevel(previousLevel);
        }
    }

    @Test
    public void debugRecordsStayEmptyWithoutInitOnTheRequestThread() {
        // normal (non-debug) execution binds nothing: a script thread finds no list to adopt
        DebugExecuteLogger.clear();
        Assert.assertNull(DebugExecuteLogger.current());
        Assert.assertEquals("done", run("log.print('not recorded'); return 'done'"));
        Assert.assertTrue(DebugExecuteLogger.get().isEmpty());
    }

    /**
     * Regression: an Error thrown on the script thread (StackOverflowError of a runaway
     * recursion) was cast to RuntimeException, so the caller saw a ClassCastException instead of
     * the real failure.
     */
    @Test
    public void errorFromTheScriptThreadIsRethrownAsItself() {
        try {
            run("def dive() { return dive() }; return dive()");
            Assert.fail("a runaway recursion must fail");
        } catch (StackOverflowError expected) {
            // the Error itself, not a ClassCastException masking it
        }
    }

    @Test
    public void getModuleVarNameReadsAnnotationAndFallsBackToUnknown() {
        Assert.assertEquals("http", ScriptExecutorService.getModuleVarName(HttpModule.class));
        Assert.assertEquals("db", ScriptExecutorService.getModuleVarName(DbVarModule.class));
        Assert.assertEquals("unknown", ScriptExecutorService.getModuleVarName(String.class));
    }

    @Test
    public void staticCompletionTablesArePopulated() {
        Assert.assertFalse(ScriptExecutorService.syntax.isEmpty());
        Assert.assertTrue(ScriptExecutorService.syntax.stream().anyMatch(s -> "foreach".equals(s.getMeta())));
        Assert.assertTrue(ScriptExecutorService.modules.containsAll(Arrays.asList(
                com.cs.core.exec.module.EnvVarModule.class,
                com.cs.core.exec.module.LogVarModule.class,
                com.cs.core.exec.module.TxVarModule.class,
                com.cs.core.exec.module.ReqVarModule.class,
                com.cs.core.exec.module.CacheVarModule.class,
                com.cs.core.exec.module.DsVarModule.class)));
    }
}
