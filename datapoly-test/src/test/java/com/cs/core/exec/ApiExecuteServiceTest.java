// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec;

import cn.hutool.crypto.digest.DigestUtil;
import cn.hutool.json.JSONUtil;
import com.cs.cache.CacheFactory;
import com.cs.cache.DistributedCache;
import com.cs.common.consts.Constants;
import com.cs.common.dto.ItemParam;
import com.cs.common.dto.ResultEntity;
import com.cs.common.enums.*;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.driver.DriverLoadService;
import com.cs.core.exec.engine.ApiExecutorEngine;
import com.cs.core.exec.engine.ApiExecutorEngineFactory;
import com.cs.core.exec.extractor.FormHttpRequestBodyExtractor;
import com.cs.core.exec.extractor.JsonHttpRequestBodyExtractor;
import com.cs.core.exec.extractor.MultipartRequestBody;
import com.cs.core.exec.logger.RequestParamLogger;
import com.cs.core.util.DataSourceUtils;
import com.cs.persistence.dao.DataSourceDao;
import com.cs.persistence.entity.ApiAssignmentEntity;
import com.cs.persistence.entity.ApiContextEntity;
import com.cs.persistence.entity.DataSourceEntity;
import com.cs.persistence.util.JsonUtils;
import com.cs.testing.fixtures.DataSources;
import com.cs.testing.fixtures.H2TestDatabase;
import com.cs.testing.fixtures.ItemParams;
import com.cs.testing.HutoolSpringStub;
import com.cs.testing.HutoolSpringStub.Registration;
import com.cs.testing.ServletTestSupport;
import com.cs.testing.StubMappers;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockPart;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.*;

import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.Part;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

import static com.cs.testing.ReflectionTestSupport.setField;
import static com.cs.testing.ReflectionTestSupport.setStatic;
import static com.cs.testing.ReflectionTestSupport.staticValue;

/**
 * Main request execution flow of {@link ApiExecuteService} without a Spring container:
 * request parameter merging (header/query/body locations, arrays, objects, defaults,
 * required-missing rejection), the response cache (AUTO/SpEL keys, hit/miss, commitId
 * versioning, hit skips the datasource), datasource resolution errors, ${} policy
 * propagation to the engine, body extraction dispatch by content type, bodies that cannot be
 * parsed (never served, and how they escape today), the single-row unwrap of an HTTP-type
 * data source, and an engine that answers nothing. Collaborators
 * are hand-written fakes; the engine is swapped through the factory's engine map and the
 * H2 driver directory stands in for a JDBC driver directory (same style as the other
 * centralized tests in this module).
 */
public class ApiExecuteServiceTest {

    // ------------------------------------------------------------------ fakes

    /**
     * In-memory distributed cache that does what the Redis one does: it stores the JSON text of a value
     * ({@code JSONUtil.toJsonStr}) and reads it back through {@code JSONUtil.toBean}. A cached response
     * therefore reaches the caller as a deserialized copy — generic containers in {@code data} included —
     * never as the very object of the request that missed. (The fake used to hand that object straight
     * back, so a response that could not survive JSON never showed here.)
     */
    static class FakeDistributedCache implements DistributedCache {
        /** key -> the JSON text the value was stored as */
        final Map<String, String> store = new LinkedHashMap<>();
        final Map<String, Long> expires = new LinkedHashMap<>();
        final Map<String, TimeUnit> units = new LinkedHashMap<>();
        final AtomicInteger hits = new AtomicInteger();

        @Override
        public String getName() {
            return "fake";
        }

        @Override
        public <T> T get(String key, Class<T> type) {
            String stored = store.get(key);
            if (null == stored) {
                return null;
            }
            hits.incrementAndGet();
            if (String.class.equals(type)) {
                return type.cast(stored);
            }
            return JSONUtil.toBean(stored, type, true);
        }

        @Override
        public void put(String key, Object value, long expire, TimeUnit unit) {
            if (null == value) {
                // nothing to store: the Redis backend drops the key instead
                evict(key);
                return;
            }
            store.put(key, JSONUtil.toJsonStr(value));
            expires.put(key, expire);
            units.put(key, unit);
        }

        @Override
        public void evict(String key) {
            store.remove(key);
            expires.remove(key);
            units.remove(key);
        }
    }

    static class FakeCacheFactory implements CacheFactory {
        final Map<String, FakeDistributedCache> caches = new LinkedHashMap<>();

        @Override
        public <T> Map<String, T> getCacheMap(String key, Class<T> clazz) {
            throw new UnsupportedOperationException();
        }

        @Override
        public DistributedCache getDistributedCache(String name) {
            return caches.computeIfAbsent(name, n -> new FakeDistributedCache());
        }
    }

    /** Counts getById calls and serves a configurable entity (null = not found). */
    static class RecordingDataSourceDao extends DataSourceDao {
        final AtomicInteger getByIdCalls = new AtomicInteger();
        volatile DataSourceEntity entity;

        RecordingDataSourceDao(DataSourceEntity entity) {
            this.entity = entity;
        }

        @Override
        public DataSourceEntity getById(Long id) {
            getByIdCalls.incrementAndGet();
            return entity;
        }
    }

    /** Replaces the SQL engine in the factory's engine map; records what doExecute passed down. */
    static class RecordingEngine implements ApiExecutorEngine {
        final List<Map<String, Object>> paramCalls = new ArrayList<>();
        volatile NamingStrategyEnum strategy;
        volatile Boolean dollarAllowed;
        volatile Long scriptTimeoutSeconds;
        volatile String scriptApiRef;
        volatile List<Object> response = Collections.singletonList("from-engine");

        @Override
        public void setPrintSqlLog(boolean printSqlLog) {
            // not asserted
        }

        @Override
        public void setScriptTimeoutSeconds(Long scriptTimeoutSeconds) {
            this.scriptTimeoutSeconds = scriptTimeoutSeconds;
        }

        @Override
        public void setScriptApiRef(String scriptApiRef) {
            this.scriptApiRef = scriptApiRef;
        }

        @Override
        public List<Object> execute(List<ApiContextEntity> scripts, Map<String, Object> params,
                                    NamingStrategyEnum strategy, boolean dollarSubstitutionAllowed) {
            paramCalls.add(new LinkedHashMap<>(params));
            this.strategy = strategy;
            this.dollarAllowed = dollarSubstitutionAllowed;
            return response;
        }
    }

    // ------------------------------------------------------------------ fixtures

    private static final long DS_ID = 91002L;
    private static final List<Long> USED_DS_IDS = new ArrayList<>();

    private ApiExecuteService service;
    private FakeCacheFactory cacheFactory;
    private RecordingDataSourceDao dao;
    private ExecutorMetadataCache metadataCache;
    private RecordingEngine recordingEngine;
    /** Non-null while the factory's engine map holds the recording engine; closing it puts the original back. */
    private AutoCloseable engineSwap;
    /** What {@link #installStubEnvironment()} registered; closed after every test so the registry holds what it held before. */
    private Registration spring;

    @Before
    public void setUp() throws Exception {
        service = new ApiExecuteService();
        cacheFactory = new FakeCacheFactory();
        dao = new RecordingDataSourceDao(dataSourceEntity());
        metadataCache = new ExecutorMetadataCache();
        metadataCache.init();

        DriverLoadService driverLoadService = new DriverLoadService();
        Map<ProductTypeEnum, Map<String, File>> drivers = new HashMap<>();
        drivers.put(ProductTypeEnum.MYSQL, Collections.singletonMap("test", h2DriverDir()));
        setField(driverLoadService, "drivers", drivers);

        setField(service, "cacheFactory", cacheFactory);
        setField(service, "dataSourceDao", dao);
        setField(service, "executorMetadataCache", metadataCache);
        setField(service, "driverLoadService", driverLoadService);
        setField(service, "requestBodyExtractors", Arrays.asList(
                new JsonHttpRequestBodyExtractor(), new FormHttpRequestBodyExtractor()));
        // DataSourceUtils.decrypt asks the Spring Environment whether credentials are AES-encrypted:
        // stub it (returns no properties, so encryption stays off) — no Spring container in this module's tests
        installStubEnvironment();
    }

    @After
    public void tearDown() throws Exception {
        RequestParamLogger.getAndClear();
        spring.close();
        if (engineSwap != null) {
            engineSwap.close();
            engineSwap = null;
        }
        for (Long id : USED_DS_IDS) {
            DataSourceUtils.dropHikariDataSource(id);
        }
        USED_DS_IDS.clear();
    }

    private void installStubEnvironment() {
        spring = HutoolSpringStub.install(HutoolSpringStub.environment(Collections.emptyMap()));
    }

    private static DataSourceEntity dataSourceEntity() {
        USED_DS_IDS.add(DS_ID);
        return DataSources.h2(DS_ID, "h2", H2TestDatabase.scratchDb("apiExecuteDb"));
    }

    private static File h2DriverDir() throws Exception {
        File jar = new File(org.h2.Driver.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Assert.assertTrue("h2 must be on the test classpath as a jar: " + jar, jar.isFile());
        return jar.getParentFile();
    }

    private void useRecordingEngine() throws Exception {
        recordingEngine = new RecordingEngine();
        Map<ExecuteEngineEnum, BiFunction<HikariDataSource, ProductTypeEnum, ApiExecutorEngine>> replacement =
                new HashMap<>(staticValue(ApiExecutorEngineFactory.class, "engineMap"));
        replacement.put(ExecuteEngineEnum.SQL, (ds, type) -> recordingEngine);
        engineSwap = setStatic(ApiExecutorEngineFactory.class, "engineMap", replacement);
    }

    private static ItemParam param(String name, ParamTypeEnum type, ParamLocationEnum location,
                                   boolean isArray, boolean required, String defaultValue) {
        return ItemParams.withDefault(ItemParams.of(name, type, location, isArray, required), defaultValue);
    }

    private ApiAssignmentEntity config(CacheKeyTypeEnum cacheKeyType) {
        return ApiAssignmentEntity.builder()
                .id(1L)
                .datasourceId(DS_ID)
                .method(HttpMethodEnum.POST)
                .path("x")
                .engine(ExecuteEngineEnum.SQL)
                .cacheKeyType(cacheKeyType)
                .cacheExpireSeconds(120L)
                .open(false)
                .commitId(5L)
                .namingStrategy(NamingStrategyEnum.CAMEL_CASE)
                .contextList(Collections.singletonList(new ApiContextEntity("select 1")))
                .build();
    }

    /**
     * A {@code method} request of {@code contentType} whose body is {@code body}, carrying the given
     * query parameters and headers; with {@code failBodyRead} the body stream fails to open at all.
     * The body is served through {@code getInputStream} alone: handed to the mock as content, a form
     * content type would make it parse the body into the parameters behind the service's back.
     */
    private static HttpServletRequest request(String method, String contentType, byte[] body,
                                              Map<String, String[]> queryParams, Map<String, String[]> headers,
                                              boolean failBodyRead) {
        if (failBodyRead) {
            // a proxy, because the mock's getInputStream declares no IOException to throw, and the
            // service's mapping of a stream that fails to open is what this case is about
            return (HttpServletRequest) Proxy.newProxyInstance(ApiExecuteServiceTest.class.getClassLoader(),
                    new Class[]{HttpServletRequest.class}, (proxy, proxyMethod, args) -> {
                        if ("getMethod".equals(proxyMethod.getName())) {
                            return method;
                        }
                        if ("getContentType".equals(proxyMethod.getName())) {
                            return contentType;
                        }
                        if ("getInputStream".equals(proxyMethod.getName())) {
                            throw new IOException("broken body stream");
                        }
                        return StubMappers.defaultValue(proxyMethod.getReturnType());
                    });
        }
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/x") {
            @Override
            public ServletInputStream getInputStream() {
                return ServletTestSupport.inputStream(null == body ? new byte[0] : body);
            }
        };
        request.setContentType(contentType);
        queryParams.forEach((name, values) -> request.addParameter(name, values));
        headers.forEach((name, values) -> Arrays.stream(values).forEach(value -> request.addHeader(name, value)));
        return request;
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ cache key (A5)

    @Test
    public void cacheKeyChangesWithCommitId() {
        String v11 = ApiExecuteService.buildCacheKey("GET:/api/user", 11L, "abc");
        String v12 = ApiExecuteService.buildCacheKey("GET:/api/user", 12L, "abc");
        Assert.assertEquals("GET:/api/user:11:abc", v11);
        Assert.assertNotEquals(v11, v12);
    }

    @Test
    public void cacheKeyStableForSameCommit() {
        Assert.assertEquals(
                ApiExecuteService.buildCacheKey("GET:/api/user", 11L, "abc"),
                ApiExecuteService.buildCacheKey("GET:/api/user", 11L, "abc"));
    }

    @Test
    public void cacheKeyDefensiveForNullCommitId() {
        // Falls back to 0 on non-online paths (no commitId overlay), without throwing
        Assert.assertEquals("GET:/api/user:0:abc", ApiExecuteService.buildCacheKey("GET:/api/user", null, "abc"));
    }

    // ------------------------------------------------------------------ execution flow

    // ------------------------------------------------------------------ the post script (F4)

    /** The engine answers, the post script sees it as `result` and its non-null answer replaces the result. */
    @Test
    public void aPostScriptTransformsTheEnginesAnswer() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.NONE);
        config.setPostScript("return [masked: result == 'from-engine' ? '***' : result, seen: req.hasParam('result')]");
        Map<String, Object> params = new HashMap<>();
        params.put("q", "v");
        ResultEntity<Object> result = service.execute(config, params, false);
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) result.getData();
        Assert.assertEquals("***", data.get("masked"));
        Assert.assertEquals("the engine's answer is bound as result, not as a request parameter", Boolean.FALSE, data.get("seen"));
        Assert.assertEquals("the request's own map is untouched", "v", params.get("q"));
        Assert.assertFalse(params.containsKey("result"));
        // the SQL engine ran once, with the request's parameters as before
        Assert.assertEquals(1, recordingEngine.paramCalls.size());
    }

    /** Forgetting the return keeps the result: a null answer (an empty body, a last statement without a value) never replaces it. */
    @Test
    public void aPostScriptWithoutAReturnValueKeepsTheEnginesAnswer() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.NONE);
        config.setPostScript("def ignored = String.valueOf(result).toUpperCase(); return null");
        Assert.assertEquals("from-engine", service.execute(config, Collections.emptyMap(), false).getData());
        config.setPostScript("");
        Assert.assertEquals("a blank post script does not run", "from-engine", service.execute(config, Collections.emptyMap(), false).getData());
        // the SCRIPT engine ignores the column: its own script already answers
        ApiAssignmentEntity script = config(CacheKeyTypeEnum.NONE);
        script.setEngine(ExecuteEngineEnum.SCRIPT);
        script.setContextList(Collections.singletonList(new ApiContextEntity("return 'own'")));
        script.setPostScript("return 'post-' + result");
        Assert.assertEquals("own", service.execute(script, Collections.emptyMap(), false).getData());
    }

    /** The response cache holds the transformed value: a hit answers what the post script made, and runs nothing. */
    @Test
    public void theCacheHoldsTheTransformedAnswerAndARawPostScriptStaysOutOfTheCache() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.AUTO);
        config.setPostScript("return 'masked:' + result");
        Map<String, Object> params = new HashMap<>();
        params.put("uid", 7L);
        Assert.assertEquals("masked:from-engine", service.execute(config, params, false).getData());
        FakeDistributedCache cache = cacheFactory.caches.get(Constants.CACHE_NAME_API_RESPONSE);
        Assert.assertEquals(1, cache.store.size());
        Assert.assertTrue(String.valueOf(cache.store.values().iterator().next()).contains("masked:from-engine"));
        recordingEngine.response = Collections.singletonList("second-engine-run");
        Assert.assertEquals("a hit answers the transformed value without running anything",
                "masked:from-engine", service.execute(config, params, false).getData());
        Assert.assertEquals(1, recordingEngine.paramCalls.size());

        // a post script that answers a raw body keeps the request out of the cache
        ApiAssignmentEntity raw = config(CacheKeyTypeEnum.AUTO);
        raw.setPath("raw");
        raw.setPostScript("resp.text('<xml>' + result + '</xml>', 'application/xml'); return result");
        ApiExecuteService.ExecutedResponse executed = service.executeWithResponse(raw, Collections.emptyMap(), false, null, null);
        Assert.assertTrue(executed.getOverride().isRaw());
        Assert.assertEquals("the raw body as the post script wrote it (of this run's engine answer)", "<xml>second-engine-run</xml>", executed.getOverride().getTextBody());
        Assert.assertEquals("still one cached entry: the raw answer was not cached", 1, cache.store.size());
    }

    /** resp in the post script: exit answers a business code of the script's own, headers and status apply on top. */
    @Test
    public void aPostScriptMayExitWithABusinessCodeOrSetHeadersAndStatus() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.NONE);
        config.setPostScript("resp.exit(4001, 'masked away', [was: result])");
        ResultEntity<Object> exited = service.execute(config, Collections.emptyMap(), false);
        Assert.assertEquals(Integer.valueOf(4001), exited.getCode());
        Assert.assertEquals("masked away", exited.getMessage());
        Assert.assertEquals(Collections.singletonMap("was", "from-engine"), exited.getData());

        config.setPostScript("resp.header('X-Masked', 'yes'); resp.status(202); return result + '!'");
        ApiExecuteService.ExecutedResponse executed = service.executeWithResponse(config, Collections.emptyMap(), false, null, null);
        Assert.assertEquals("from-engine!", executed.getEntity().getData());
        Assert.assertEquals("the post script's header and status ride along", "yes", executed.getOverride().getHeaders().get("X-Masked"));
        Assert.assertEquals(Integer.valueOf(202), executed.getOverride().getStatus());
    }

    /** A failing post script fails the request the way the script engine's own failures do, and the engine's answer is not cached. */
    @Test
    public void aFailingPostScriptFailsTheRequest() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.AUTO);
        config.setPostScript("throw new IllegalStateException('post boom')");
        try {
            service.execute(config, Collections.emptyMap(), false);
            Assert.fail("a failing post script must fail the request");
        } catch (IllegalStateException e) {
            Assert.assertEquals("post boom", e.getMessage());
        }
        FakeDistributedCache cache = cacheFactory.caches.get(Constants.CACHE_NAME_API_RESPONSE);
        Assert.assertTrue("nothing was cached", null == cache || cache.store.isEmpty());
    }

    @Test
    public void noCacheConfigDelegatesToEngineWithMergedParams() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity timed = config(CacheKeyTypeEnum.NONE);
        timed.setScriptTimeoutSeconds(7L);
        Map<String, Object> paramValues = new HashMap<>();
        paramValues.put("q", "v");
        ResultEntity<Object> result = service.execute(timed, paramValues, false);
        Assert.assertEquals(Integer.valueOf(ResponseErrorCode.SUCCESS.getCode()), result.getCode());
        Assert.assertEquals("from-engine", result.getData());
        Assert.assertEquals(1, recordingEngine.paramCalls.size());
        Assert.assertEquals("v", recordingEngine.paramCalls.get(0).get("q"));
        Assert.assertEquals(NamingStrategyEnum.CAMEL_CASE, recordingEngine.strategy);
        Assert.assertEquals("the API's own script timeout reaches the engine", Long.valueOf(7L),
                recordingEngine.scriptTimeoutSeconds);
        Assert.assertEquals("the API's identity reaches the engine for its log lines", timed.getId() + "/" + timed.getName(),
                recordingEngine.scriptApiRef);
    }

    @Test
    public void openApiForbidsDollarSubstitutionForEngine() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity openConfig = config(CacheKeyTypeEnum.NONE);
        openConfig.setOpen(true);
        openConfig.setDollarAllowed(true);
        service.execute(openConfig, Collections.emptyMap(), false);
        Assert.assertEquals("open=true public API must pass dollarAllowed=false even when opted in",
                Boolean.FALSE, recordingEngine.dollarAllowed);
        ApiAssignmentEntity closedConfig = config(CacheKeyTypeEnum.NONE);
        closedConfig.setOpen(false);
        closedConfig.setDollarAllowed(true);
        service.execute(closedConfig, Collections.emptyMap(), false);
        Assert.assertEquals("opted-in non-public API passes dollarAllowed=true",
                Boolean.TRUE, recordingEngine.dollarAllowed);
        ApiAssignmentEntity defaultConfig = config(CacheKeyTypeEnum.NONE);
        defaultConfig.setOpen(false);
        defaultConfig.setDollarAllowed(null);
        service.execute(defaultConfig, Collections.emptyMap(), false);
        Assert.assertEquals("non-public API without opt-in forbids ${}",
                Boolean.FALSE, recordingEngine.dollarAllowed);
    }

    @Test
    public void multipleEngineResultsAreReturnedAsListSingleUnwrapped() throws Exception {
        useRecordingEngine();
        recordingEngine.response = Arrays.asList("a", "b");
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.NONE);
        Assert.assertEquals(Arrays.asList("a", "b"), service.execute(config, Collections.emptyMap(), false).getData());
        recordingEngine.response = Collections.singletonList("only");
        Assert.assertEquals("only", service.execute(config, Collections.emptyMap(), false).getData());
    }

    @Test
    public void datasourceNotFoundRejectedWithoutEngineInvocation() throws Exception {
        useRecordingEngine();
        dao.entity = null;
        try {
            service.execute(config(CacheKeyTypeEnum.NONE), Collections.emptyMap(), false);
            Assert.fail("missing datasource must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, e.getCode());
        }
        Assert.assertEquals(0, recordingEngine.paramCalls.size());
    }

    @Test
    public void executeEndToEndWithRealSqlEngineOverH2() throws Exception {
        // real engine: the factory creates a genuine SqlExecutorService on the pooled H2 connection
        try (Connection connection = ((HikariDataSource) poolOf(dataSourceEntity())).getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS t_probe");
            statement.execute("CREATE TABLE t_probe (id INT PRIMARY KEY, name VARCHAR(64))");
            statement.execute("INSERT INTO t_probe(id, name) VALUES (1, 'alice')");
        }
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.NONE);
        config.setContextList(Collections.singletonList(
                new ApiContextEntity("SELECT name FROM t_probe WHERE id = #{pid}")));
        Map<String, Object> params = new HashMap<>();
        params.put("pid", 1);
        ResultEntity<Object> result = service.execute(config, params, true);
        Assert.assertEquals(Integer.valueOf(ResponseErrorCode.SUCCESS.getCode()), result.getCode());
        List<?> rows = (List<?>) result.getData();
        Assert.assertEquals(1, rows.size());
        Assert.assertEquals("alice", ((Map<?, ?>) rows.get(0)).get("name"));
    }

    private static HikariDataSource poolOf(DataSourceEntity entity) {
        try {
            File driverDir = h2DriverDir();
            return DataSourceUtils.getHikariDataSource(entity, driverDir.getAbsolutePath());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ response cache

    @Test
    public void autoCacheKeyMissesThenHits() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.AUTO);
        Map<String, Object> params = new HashMap<>();
        params.put("uid", 7L);
        ResultEntity<Object> first = service.execute(config, params, false);
        Assert.assertEquals("from-engine", first.getData());

        FakeDistributedCache cache = cacheFactory.caches.get(Constants.CACHE_NAME_API_RESPONSE);
        Assert.assertNotNull(cache);
        String rawKey = DigestUtil.sha256Hex(JsonUtils.toJsonString(new TreeMap<>(params)));
        String expectedKey = ApiExecuteService.buildCacheKey(
                Constants.getResourceName(config.getMethod().name(), config.getPath()),
                config.getCommitId(), rawKey);
        Assert.assertTrue("cache must be primed with the versioned key: " + cache.store.keySet(),
                cache.store.containsKey(expectedKey));
        Assert.assertEquals(Long.valueOf(120L), cache.expires.get(expectedKey));
        Assert.assertEquals(TimeUnit.SECONDS, cache.units.get(expectedKey));

        recordingEngine.response = Collections.singletonList("second-engine-run");
        ResultEntity<Object> second = service.execute(config, params, false);
        Assert.assertEquals("cached response must be returned, engine must not run again",
                "from-engine", second.getData());
        Assert.assertEquals(1, recordingEngine.paramCalls.size());
        Assert.assertEquals(1, cache.hits.get());
        // what is stored is the JSON of the envelope, and a hit answers with the copy read back from it
        Assert.assertEquals(JSONUtil.toJsonStr(first), cache.store.get(expectedKey));
        Assert.assertNotSame("a hit never hands out the in-memory object of the miss", first, second);
    }

    /**
     * The usual payload is a row list. Through the cache it has to come back as the deserialized copy
     * of its JSON — content intact, envelope fields included — which is what a caller behind a real
     * Redis sees as well.
     */
    @Test
    public void cacheHitAnswersWithTheDeserializedCopyOfARowPayload() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.AUTO);
        Map<String, Object> params = new HashMap<>();
        params.put("uid", 7L);
        // two rows: a single engine result would be unwrapped to the row map itself
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", 1L);
        row.put("name", "alice");
        Map<String, Object> other = new LinkedHashMap<>();
        other.put("id", 2L);
        other.put("name", "bob");
        recordingEngine.response = new ArrayList<>(Arrays.asList(row, other));

        ResultEntity<Object> first = service.execute(config, params, false);
        Assert.assertEquals(Arrays.asList(row, other), first.getData());
        recordingEngine.response = new ArrayList<>(Collections.singletonList(new LinkedHashMap<String, Object>()));
        ResultEntity<Object> second = service.execute(config, params, false);

        Assert.assertEquals(1, recordingEngine.paramCalls.size());
        Assert.assertEquals(Integer.valueOf(ResponseErrorCode.SUCCESS.getCode()), second.getCode());
        Assert.assertEquals("success", second.getMessage());
        Assert.assertNotSame(first, second);
        Assert.assertNotSame("the row list is a copy, not the list the engine returned", row,
                ((List<?>) second.getData()).get(0));
        Assert.assertEquals("the payload survives the JSON round trip with its content intact",
                JSONUtil.parse(JSONUtil.toJsonStr(first.getData())),
                JSONUtil.parse(JSONUtil.toJsonStr(second.getData())));
    }

    @Test
    public void spelCacheKeyUsesExpressionResult() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.SPEL);
        config.setCacheKeyExpr("#uid");
        Map<String, Object> params = new HashMap<>();
        params.put("uid", 42L);
        service.execute(config, params, false);
        FakeDistributedCache cache = cacheFactory.caches.get(Constants.CACHE_NAME_API_RESPONSE);
        Assert.assertEquals(1, cache.store.size());
        String key = cache.store.keySet().iterator().next();
        Assert.assertTrue("SpEL key must embed the evaluated value: " + key, key.endsWith(":42"));
    }

    /**
     * Regression: a SpEL key that cannot be evaluated fell back to the expression text — one key for
     * every such request whatever its parameters — so the second request was answered from the first
     * one's cached response.
     */
    @Test
    public void unevaluableSpelCacheKeyNeverSharesAnEntryBetweenRequests() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.SPEL);
        config.setCacheKeyExpr("#missing"); // no such parameter: the evaluation fails
        Map<String, Object> alice = new HashMap<>();
        alice.put("uid", 1L);
        Map<String, Object> bob = new HashMap<>();
        bob.put("uid", 2L);

        ResultEntity<Object> first = service.execute(config, alice, false);
        recordingEngine.response = Collections.singletonList("bobs-run");
        ResultEntity<Object> second = service.execute(config, bob, false);

        Assert.assertEquals("from-engine", first.getData());
        Assert.assertEquals("a request with other parameters must not be served from another request's entry",
                "bobs-run", second.getData());
        Assert.assertEquals("the engine must run for the second request", 2, recordingEngine.paramCalls.size());
    }

    @Test
    public void cacheHitSkipsDatasourceAndEngine() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.AUTO);
        Map<String, Object> params = new HashMap<>();
        params.put("uid", 1L);
        String rawKey = DigestUtil.sha256Hex(JsonUtils.toJsonString(new TreeMap<>(params)));
        String key = ApiExecuteService.buildCacheKey(
                Constants.getResourceName(config.getMethod().name(), config.getPath()),
                config.getCommitId(), rawKey);
        FakeDistributedCache cache = (FakeDistributedCache) cacheFactory.getDistributedCache(Constants.CACHE_NAME_API_RESPONSE);
        cache.put(key, ResultEntity.success("pre-cached"), 60L, TimeUnit.SECONDS);
        ResultEntity<Object> result = service.execute(config, params, false);
        Assert.assertEquals("pre-cached", result.getData());
        Assert.assertEquals("datasource must not be touched on a hit", 0, dao.getByIdCalls.get());
        Assert.assertEquals("engine must not run on a hit", 0, recordingEngine.paramCalls.size());
    }

    // ------------------------------------------------------------------ request parameter merging

    @Test
    public void mergedParametersCoverHeaderQueryAndBodyLocations() throws Exception {
        useRecordingEngine();
        List<ItemParam> params = new ArrayList<>();
        params.add(param("h1", ParamTypeEnum.LONG, ParamLocationEnum.REQUEST_HEADER, false, true, null));
        params.add(param("tags", ParamTypeEnum.STRING, ParamLocationEnum.REQUEST_HEADER, true, false, null));
        params.add(param("h3", ParamTypeEnum.STRING, ParamLocationEnum.REQUEST_HEADER, false, false, "dh3"));
        params.add(param("num", ParamTypeEnum.LONG, ParamLocationEnum.REQUEST_BODY, false, true, null));
        params.add(param("names", ParamTypeEnum.STRING, ParamLocationEnum.REQUEST_BODY, true, false, null));
        params.add(param("obj", ParamTypeEnum.OBJECT, ParamLocationEnum.REQUEST_BODY, false, true, null));
        params.add(param("obj2", ParamTypeEnum.OBJECT, ParamLocationEnum.REQUEST_BODY, false, false, null));
        params.add(param("objs", ParamTypeEnum.OBJECT, ParamLocationEnum.REQUEST_BODY, true, false, null));
        params.add(param("optArr", ParamTypeEnum.STRING, ParamLocationEnum.REQUEST_BODY, true, false, null));
        params.add(param("q1", ParamTypeEnum.STRING, ParamLocationEnum.REQUEST_FORM, false, true, null));
        params.add(param("qa", ParamTypeEnum.LONG, ParamLocationEnum.REQUEST_FORM, true, false, null));
        params.add(param("q2", ParamTypeEnum.LONG, ParamLocationEnum.REQUEST_FORM, false, false, "7"));
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.NONE);
        config.setParams(params);

        Map<String, String[]> headers = new HashMap<>();
        headers.put("h1", new String[]{"5"});
        headers.put("tags", new String[]{"a", "b"});
        Map<String, String[]> query = new HashMap<>();
        query.put("q1", new String[]{"v"});
        query.put("qa", new String[]{"1", "2"});
        String body = "{\"num\": 5, \"names\": [\"x\", \"y\"], \"obj\": {\"k\": \"v\"}, "
                + "\"obj2\": \"scalar\", \"objs\": [{\"a\": 1}, {\"b\": 2}]}";
        HttpServletRequest request = request("POST", "application/json", utf8(body), query, headers, false);

        ResultEntity<Object> result = service.execute(config, request, false);
        Assert.assertEquals(Integer.valueOf(ResponseErrorCode.SUCCESS.getCode()), result.getCode());
        Map<String, Object> merged = recordingEngine.paramCalls.get(0);

        Assert.assertEquals(Long.valueOf(5L), merged.get("h1"));                // header single, converted
        Assert.assertEquals(Arrays.asList("a", "b"), merged.get("tags"));       // header array
        Assert.assertEquals("dh3", merged.get("h3"));                           // header optional default
        Assert.assertEquals(Long.valueOf(5L), merged.get("num"));               // body single number
        Assert.assertEquals(Arrays.asList("x", "y"), merged.get("names"));      // body string array
        Map<?, ?> obj = (Map<?, ?>) merged.get("obj");                          // body object stays a map
        Assert.assertEquals("v", obj.get("k"));
        Assert.assertEquals(Collections.emptyMap(), merged.get("obj2"));        // object from scalar -> empty map
        List<?> objs = (List<?>) merged.get("objs");                            // object array passed as list
        Assert.assertEquals(2, objs.size());
        Assert.assertFalse("missing optional body array is simply absent", merged.containsKey("optArr"));
        Assert.assertEquals("v", merged.get("q1"));                             // query single
        Assert.assertEquals(Arrays.asList(1L, 2L), merged.get("qa"));           // query array converted
        Assert.assertEquals(Long.valueOf(7L), merged.get("q2"));                // query optional default
    }

    @Test
    public void bodyScalarForArrayParamBecomesSingleElementList() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.NONE);
        config.setParams(Collections.singletonList(
                param("names", ParamTypeEnum.STRING, ParamLocationEnum.REQUEST_BODY, true, false, null)));
        HttpServletRequest request = request("POST", "application/json", utf8("{\"names\": \"solo\"}"),
                Collections.emptyMap(), Collections.emptyMap(), false);
        service.execute(config, request, false);
        Assert.assertEquals(Collections.singletonList("solo"), recordingEngine.paramCalls.get(0).get("names"));
    }

    @Test
    public void bodyListForSingleParamTakesFirstElement() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.NONE);
        config.setParams(Collections.singletonList(
                param("num", ParamTypeEnum.LONG, ParamLocationEnum.REQUEST_BODY, false, true, null)));
        HttpServletRequest request = request("POST", "application/json", utf8("{\"num\": [9, 8]}"),
                Collections.emptyMap(), Collections.emptyMap(), false);
        service.execute(config, request, false);
        Assert.assertEquals(Long.valueOf(9L), recordingEngine.paramCalls.get(0).get("num"));
    }

    @Test
    public void missingRequiredParametersAreRejectedPerLocation() throws Exception {
        useRecordingEngine();
        assertRequiredRejected(param("rh", ParamTypeEnum.STRING, ParamLocationEnum.REQUEST_HEADER, false, true, null),
                "POST", "application/json", Collections.emptyMap(), Collections.emptyMap());
        assertRequiredRejected(param("rha", ParamTypeEnum.STRING, ParamLocationEnum.REQUEST_HEADER, true, true, null),
                "POST", "application/json", Collections.emptyMap(), Collections.emptyMap());
        assertRequiredRejected(param("rb", ParamTypeEnum.STRING, ParamLocationEnum.REQUEST_BODY, false, true, null),
                "POST", "application/json", Collections.emptyMap(), Collections.emptyMap());
        assertRequiredRejected(param("rq", ParamTypeEnum.STRING, ParamLocationEnum.REQUEST_FORM, false, true, null),
                "POST", null, Collections.emptyMap(), Collections.emptyMap());
        assertRequiredRejected(param("rqa", ParamTypeEnum.STRING, ParamLocationEnum.REQUEST_FORM, true, true, null),
                "POST", null, Collections.emptyMap(), Collections.emptyMap());
        // a GET request has no body: body params of GET APIs are declared as required and fail the same way
        assertRequiredRejected(param("rb", ParamTypeEnum.STRING, ParamLocationEnum.REQUEST_BODY, false, true, null),
                "GET", "application/json", Collections.emptyMap(), Collections.emptyMap());
        Assert.assertEquals("engine must never run for invalid arguments",
                0, recordingEngine.paramCalls.size());
    }

    @Test
    public void optionalMissingBodyScalarAppliesConverterOnDefault() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.NONE);
        config.setParams(Collections.singletonList(
                param("bd", ParamTypeEnum.LONG, ParamLocationEnum.REQUEST_BODY, false, false, "42")));
        HttpServletRequest request = request("POST", "application/json", utf8("{}"),
                Collections.emptyMap(), Collections.emptyMap(), false);
        service.execute(config, request, false);
        Assert.assertEquals(Long.valueOf(42L), recordingEngine.paramCalls.get(0).get("bd"));
    }

    private void assertRequiredRejected(ItemParam required, String method, String contentType,
                                        Map<String, String[]> query, Map<String, String[]> headers) {
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.NONE);
        config.setParams(Collections.singletonList(required));
        try {
            service.execute(config, request(method, contentType, utf8("{}"), query, headers, false), false);
            Assert.fail("missing required param " + required.getName() + " must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void noDeclaredParamsYieldEmptyMerge() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.NONE);
        config.setParams(Collections.emptyList());
        HttpServletRequest request = request("POST", "application/json", utf8("{\"ignored\": 1}"),
                Collections.emptyMap(), Collections.emptyMap(), false);
        service.execute(config, request, false);
        Assert.assertEquals(Collections.emptyMap(), recordingEngine.paramCalls.get(0));
    }

    @Test
    public void brokenBodyStreamMapsToInternalError() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.NONE);
        config.setParams(Collections.singletonList(
                param("b", ParamTypeEnum.STRING, ParamLocationEnum.REQUEST_BODY, false, true, null)));
        HttpServletRequest request = request("POST", "application/json", utf8("{}"),
                Collections.emptyMap(), Collections.emptyMap(), true);
        try {
            service.execute(config, request, false);
            Assert.fail("body read failure must surface as internal error");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INTERNAL_ERROR, e.getCode());
        }
    }

    // ------------------------------------------------------------------ body extraction

    @Test
    public void requestBodyMapDispatchesByContentType() throws Exception {
        // no body methods never read the stream
        Assert.assertEquals(Collections.emptyMap(),
                service.getRequestBodyMap(request("GET", "application/json", utf8("{\"a\":1}"),
                        Collections.emptyMap(), Collections.emptyMap(), false)));
        // null content type on a body method
        Assert.assertEquals(Collections.emptyMap(),
                service.getRequestBodyMap(request("POST", null, utf8("{\"a\":1}"),
                        Collections.emptyMap(), Collections.emptyMap(), false)));
        // json
        Map<String, Object> json = service.getRequestBodyMap(request("POST", "application/json",
                utf8("{\"a\": 1, \"s\": \"文\"}"), Collections.emptyMap(), Collections.emptyMap(), false));
        Assert.assertEquals(1L, json.get("a"));
        Assert.assertEquals("文", json.get("s"));
        // json with explicit charset
        Map<String, Object> jsonUtf8 = service.getRequestBodyMap(request("POST", "application/json;charset=UTF-8",
                utf8("{\"s\": \"文\"}"), Collections.emptyMap(), Collections.emptyMap(), false));
        Assert.assertEquals("文", jsonUtf8.get("s"));
        // form-urlencoded (comma-separated value becomes a list)
        Map<String, Object> form = service.getRequestBodyMap(request("POST",
                "application/x-www-form-urlencoded", utf8("a=1&tags=x,y"),
                Collections.emptyMap(), Collections.emptyMap(), false));
        Assert.assertEquals(Collections.singletonList("1"), form.get("a"));
        Assert.assertEquals(Arrays.asList("x", "y"), form.get("tags"));
        // unsupported content type: no extractor claims it
        Assert.assertEquals(Collections.emptyMap(),
                service.getRequestBodyMap(request("POST", "text/csv", utf8("a,b"),
                        Collections.emptyMap(), Collections.emptyMap(), false)));
    }

    @Test
    public void jsonScalarBodyYieldsEmptyMap() throws Exception {
        // the JSON extractor only expands container nodes
        Assert.assertEquals(Collections.emptyMap(),
                service.getRequestBodyMap(request("POST", "application/json", utf8("42"),
                        Collections.emptyMap(), Collections.emptyMap(), false)));
    }

    // ------------------------------------------------------------------ multipart (F3)

    /** A multipart request: a field part under "name", two file parts under "f", a text file under "note". */
    private static MockHttpServletRequest multipartRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/x");
        request.setContentType("multipart/form-data; boundary=xyz");
        request.addPart(new MockPart("name", utf8("alice")));
        request.addPart(new MockPart("f", "a.csv", utf8("x,y"), MediaType.TEXT_PLAIN));
        request.addPart(new MockPart("f", "b.csv", new byte[]{1, 2, 3}, MediaType.APPLICATION_OCTET_STREAM));
        request.addPart(new MockPart("note", "note.txt", utf8("héllo"),
                MediaType.parseMediaType("text/plain;charset=UTF-8")));
        return request;
    }

    @Test
    public void multipartFieldsJoinTheParametersAndTheFilesReachTheScriptThroughReq() throws Exception {
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.NONE);
        config.setEngine(ExecuteEngineEnum.SCRIPT);
        config.setParams(Collections.singletonList(
                param("name", ParamTypeEnum.STRING, ParamLocationEnum.REQUEST_BODY, false, true, null)));
        config.setContextList(Collections.singletonList(new ApiContextEntity(
                "return [name: name, size: req.getFile('f').bytes().length, count: req.getFiles('f').size(),\n"
              + "  first: req.getFile('f').filename, type: req.getFile('f').contentType, third: req.getFiles('f')[1].bytes()[2],\n"
              + "  note: req.getFile('note').text(), other: req.getFile('missing'), others: req.getFiles('missing').size(),\n"
              + "  body: req.body.keySet().sort(), fileIsParam: req.hasParam('f')]")));

        ApiExecuteService.ExecutedResponse executed = service.executeWithResponse(config, multipartRequest(), false);

        Map<?, ?> answer = (Map<?, ?>) executed.getEntity().getData();
        Assert.assertEquals("a field part is a parameter, the way a form field is", "alice", answer.get("name"));
        Assert.assertEquals(3, answer.get("size"));
        Assert.assertEquals(2, answer.get("count"));
        Assert.assertEquals("a.csv", answer.get("first"));
        Assert.assertEquals("text/plain", answer.get("type"));
        Assert.assertEquals(3, ((Number) answer.get("third")).intValue());
        Assert.assertEquals("héllo", answer.get("note"));
        Assert.assertNull("no file under that part name", answer.get("other"));
        Assert.assertEquals(0, answer.get("others"));
        Assert.assertEquals("the body the script sees holds the fields only, never the files",
                Collections.singletonList("name"), answer.get("body"));
        Assert.assertEquals("a file is not a parameter", Boolean.FALSE, answer.get("fileIsParam"));
    }

    @Test
    public void filesOverTheLimitAreRefusedBeforeTheEngineRuns() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.NONE);
        setField(service, "maxFileBytes", 5L);
        try {
            service.executeWithResponse(config, multipartRequest(), false);
            Assert.fail("the files come to 12 bytes, over a limit of 5");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("api.body.file.too_large"));
        }
        Assert.assertTrue("refused before anything ran", recordingEngine.paramCalls.isEmpty());
        // a limit of 0 or less is no limit of the script's own: the container's limits still apply
        setField(service, "maxFileBytes", 0L);
        Assert.assertEquals("from-engine", service.executeWithResponse(config, multipartRequest(), false).getEntity().getData());
        Assert.assertEquals(1, recordingEngine.paramCalls.size());
    }

    /** The message of the refusal the service answers for the request. */
    private String refusedBy(MockHttpServletRequest request) throws Exception {
        try {
            service.executeWithResponse(config(CacheKeyTypeEnum.NONE), request, false);
            return null;
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            return e.getMessage();
        }
    }

    @Test
    public void aMultipartRequestTheContainerRefusesIsAnArgumentError() throws Exception {
        useRecordingEngine();
        MockHttpServletRequest unconfigured = new MockHttpServletRequest("POST", "/x") {
            @Override
            public Collection<Part> getParts() throws IOException, ServletException {
                throw new ServletException("no MultipartConfigElement on the servlet");
            }
        };
        unconfigured.setContentType("multipart/form-data; boundary=xyz");
        MockHttpServletRequest oversized = new MockHttpServletRequest("POST", "/x") {
            @Override
            public Collection<Part> getParts() throws IOException {
                throw new IllegalStateException("Maximum upload size exceeded");
            }
        };
        oversized.setContentType("multipart/form-data; boundary=xyz");
        Assert.assertTrue(String.valueOf(refusedBy(unconfigured)), String.valueOf(refusedBy(unconfigured)).contains("api.body.multipart.unsupported"));
        Assert.assertTrue(String.valueOf(refusedBy(oversized)), String.valueOf(refusedBy(oversized)).contains("api.body.file.too_large"));
        Assert.assertTrue("nothing ran for either", recordingEngine.paramCalls.isEmpty());
    }

    /** A script hands an uploaded file back as a download: the override carries the bytes, and a raw answer stays out of the cache. */
    @Test
    public void aScriptHandsAnUploadedFileBackAsADownloadThatIsNeverCached() throws Exception {
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.AUTO);
        config.setEngine(ExecuteEngineEnum.SCRIPT);
        config.setContextList(Collections.singletonList(new ApiContextEntity(
                "resp.download(req.getFile('f').bytes(), 'copy.csv', 'text/csv'); return 'never written'")));
        ApiExecuteService.ExecutedResponse executed = service.executeWithResponse(config, multipartRequest(), false);
        Assert.assertTrue(executed.getOverride().isDownload());
        Assert.assertEquals("copy.csv", executed.getOverride().getDownloadFilename());
        Assert.assertEquals("text/csv", executed.getOverride().getContentType());
        Assert.assertArrayEquals("x,y".getBytes(StandardCharsets.UTF_8), executed.getOverride().getDownloadContent());
        Assert.assertEquals("never written", executed.getEntity().getData());
        FakeDistributedCache cache = cacheFactory.caches.get(Constants.CACHE_NAME_API_RESPONSE);
        Assert.assertTrue("a download never enters the response cache", cache == null || cache.store.isEmpty());
    }
    /** A value the declared validation refuses is a 400 naming the parameter; a type failure is still reported first (round 3, B). */
    @Test
    public void aValueTheDeclaredValidationRefusesIsA400NamingTheParameter() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.NONE);
        ItemParam name = param("name", ParamTypeEnum.STRING, ParamLocationEnum.REQUEST_FORM, false, true, null);
        name.setValidationRegex("[a-z]+");
        ItemParam amount = param("amount", ParamTypeEnum.LONG, ParamLocationEnum.REQUEST_FORM, false, true, null);
        amount.setValidationExpr("#value > 0 && #value < 100");
        config.setParams(Arrays.asList(name, amount));
        // passes: the converted values reach the engine
        service.executeWithResponse(config, request("POST", null, null,
                query("name", "abc", "amount", "5"), Collections.emptyMap(), false), false);
        Map<String, Object> bound = recordingEngine.paramCalls.get(0);
        Assert.assertEquals("abc", bound.get("name"));
        Assert.assertEquals(5L, bound.get("amount"));
        // the regex refuses
        try {
            service.executeWithResponse(config, request("POST", null, null,
                    query("name", "ABC", "amount", "5"), Collections.emptyMap(), false), false);
            Assert.fail("a value the regex refuses");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            Assert.assertTrue("in a test the message is the key: the names are its arguments", e.getMessage().contains("api.param.validation.failed"));
        }
        // the expression refuses
        try {
            service.executeWithResponse(config, request("POST", null, null,
                    query("name", "abc", "amount", "500"), Collections.emptyMap(), false), false);
            Assert.fail("a value the expression refuses");
        } catch (CommonException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("api.param.validation.failed"));
        }
        // a type failure is the type failure's message, even when a validation would refuse too
        try {
            service.executeWithResponse(config, request("POST", null, null,
                    query("name", "ABC", "amount", "abc"), Collections.emptyMap(), false), false);
            Assert.fail();
        } catch (CommonException e) {
            Assert.assertTrue("the type failure's own message, names and all", e.getMessage().contains("api.invalid.param"));
            Assert.assertFalse(e.getMessage(), e.getMessage().contains("api.param.validation.failed"));
        }
        Assert.assertEquals("nothing beyond the passing run reached the engine", 1, recordingEngine.paramCalls.size());
    }

    private static Map<String, String[]> query(String... namesAndValues) {
        Map<String, String[]> query = new HashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            query.put(namesAndValues[i], new String[]{namesAndValues[i + 1]});
        }
        return query;
    }
    @Test
    public void multipartIsRecognizedByTheMediaTypeAlone() throws Exception {
        Assert.assertTrue(MultipartRequestBody.isMultipart(
                request("POST", "multipart/form-data; boundary=xyz", new byte[0], Collections.emptyMap(), Collections.emptyMap(), false)));
        Assert.assertTrue(MultipartRequestBody.isMultipart(
                request("POST", "MULTIPART/FORM-DATA", new byte[0], Collections.emptyMap(), Collections.emptyMap(), false)));
        Assert.assertFalse("only form-data is parsed by the container", MultipartRequestBody.isMultipart(
                request("POST", "multipart/mixed; boundary=xyz", new byte[0], Collections.emptyMap(), Collections.emptyMap(), false)));
        Assert.assertFalse(MultipartRequestBody.isMultipart(
                request("POST", "application/json", new byte[0], Collections.emptyMap(), Collections.emptyMap(), false)));
        Assert.assertFalse("a malformed content type is the body reader's to refuse by name", MultipartRequestBody.isMultipart(
                request("POST", "not a media type", new byte[0], Collections.emptyMap(), Collections.emptyMap(), false)));
        Assert.assertFalse(MultipartRequestBody.isMultipart(
                request("POST", null, new byte[0], Collections.emptyMap(), Collections.emptyMap(), false)));
        // the body reader alone leaves a multipart body to the multipart branch: no extractor claims it
        Assert.assertEquals(Collections.emptyMap(), service.getRequestBodyMap(
                request("POST", "multipart/form-data; boundary=xyz", utf8("--xyz--"), Collections.emptyMap(), Collections.emptyMap(), false)));
    }

    // ---------------------------------------- values the declared type cannot hold

    /** One merge over the service; hands back what it reported as invalid. */
    private List<ItemParam> merge(HttpServletRequest request, List<ItemParam> params) throws IOException {
        List<ItemParam> invalidArgs = new ArrayList<>();
        service.mergeParameters(request, params, invalidArgs);
        return invalidArgs;
    }

    /**
     * Regression: {@code ?id=abc} for a LONG parameter threw NumberFormatException out of the
     * converter, which the servlet answered 500 with a failure alarm.
     */
    @Test
    public void longQueryParameterWithTextIsRejectedAsInvalidArgumentNotInternalError() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.NONE);
        config.setParams(Collections.singletonList(
                param("id", ParamTypeEnum.LONG, ParamLocationEnum.REQUEST_FORM, false, false, null)));
        Map<String, String[]> query = new HashMap<>();
        query.put("id", new String[]{"abc"});
        try {
            service.execute(config, request("POST", "application/json", utf8("{}"), query,
                    Collections.emptyMap(), false), false);
            Assert.fail("abc cannot be a LONG: the request must be rejected");
        } catch (CommonException e) {
            // 400 through the existing invalid-argument flow
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        Assert.assertEquals("the engine must never run for an unconvertible value",
                0, recordingEngine.paramCalls.size());
    }

    @Test
    public void unconvertibleValuesAreReportedPerLocationAndLeftOut() throws Exception {
        Map<String, String[]> query = new HashMap<>();
        query.put("n", new String[]{"abc"});
        query.put("ids", new String[]{"1", "x"});
        Map<String, String[]> headers = new HashMap<>();
        headers.put("X-N", new String[]{"abc"});
        List<ItemParam> params = Arrays.asList(
                param("n", ParamTypeEnum.LONG, ParamLocationEnum.REQUEST_FORM, false, false, null),
                param("ids", ParamTypeEnum.LONG, ParamLocationEnum.REQUEST_FORM, true, false, null),
                param("X-N", ParamTypeEnum.LONG, ParamLocationEnum.REQUEST_HEADER, false, true, null));

        // header, single query and array query: each lands in invalidArgs exactly once, no exception
        List<ItemParam> invalid = merge(request("POST", null, null, query, headers, false), params);
        Assert.assertEquals(params.size(), invalid.size());
        for (int i = 0; i < params.size(); i++) {
            // by identity: ItemParam.equals ignores name/type, so different parameters compare equal
            Assert.assertSame("reported once, in declaration order", params.get(i), invalid.get(i));
        }

        // an unparsable default of an optional parameter is a bad request as well
        List<ItemParam> badDefault = Collections.singletonList(
                param("n", ParamTypeEnum.LONG, ParamLocationEnum.REQUEST_FORM, false, false, "abc"));
        List<ItemParam> invalidDefault = merge(request("POST", null, null, Collections.emptyMap(),
                Collections.emptyMap(), false), badDefault);
        Assert.assertEquals(1, invalidDefault.size());
        Assert.assertSame(badDefault.get(0), invalidDefault.get(0));
    }

    @Test
    public void everyUnconvertibleScalarIsReportedNotJustTheFirst() throws Exception {
        // two parameters that compare equal under ItemParam.equals must both be named
        List<ItemParam> params = Arrays.asList(
                param("n", ParamTypeEnum.LONG, ParamLocationEnum.REQUEST_FORM, false, false, null),
                param("ok", ParamTypeEnum.STRING, ParamLocationEnum.REQUEST_FORM, false, false, null),
                param("m", ParamTypeEnum.LONG, ParamLocationEnum.REQUEST_FORM, false, false, null));
        Map<String, String[]> query = new HashMap<>();
        query.put("n", new String[]{"abc"});
        query.put("ok", new String[]{"fine"});
        query.put("m", new String[]{"xyz"});

        List<ItemParam> invalid = merge(request("POST", null, null, query, Collections.emptyMap(), false), params);

        Assert.assertEquals(2, invalid.size());
        Assert.assertSame(params.get(0), invalid.get(0));
        Assert.assertSame(params.get(2), invalid.get(1));
    }

    /** Regression: an empty body array reached {@code list.get(0)} and failed with a 500. */
    @Test
    public void bodyScalarRequiredWithAnEmptyArrayIsInvalid() throws Exception {
        ItemParam id = param("id", ParamTypeEnum.LONG, ParamLocationEnum.REQUEST_BODY, false, true, null);
        HttpServletRequest request = request("POST", "application/json", utf8("{\"id\": []}"),
                Collections.emptyMap(), Collections.emptyMap(), false);
        Assert.assertEquals(Collections.singletonList(id), merge(request, Collections.singletonList(id)));
    }

    /** Regression: a null first element reached {@code null.toString()} and failed with a 500. */
    @Test
    public void bodyScalarOptionalWithAnEmptyOrNullFirstElementTakesTheDefault() throws Exception {
        for (String body : new String[]{"{\"id\": []}", "{\"id\": [null]}"}) {
            List<ItemParam> params = Collections.singletonList(
                    param("id", ParamTypeEnum.LONG, ParamLocationEnum.REQUEST_BODY, false, false, "42"));
            HttpServletRequest request = request("POST", "application/json", utf8(body),
                    Collections.emptyMap(), Collections.emptyMap(), false);
            List<ItemParam> invalidArgs = new ArrayList<>();
            Map<String, Object> merged = service.mergeParameters(request, params, invalidArgs);
            Assert.assertTrue("nothing is invalid for " + body, invalidArgs.isEmpty());
            Assert.assertEquals(Long.valueOf(42L), merged.get("id"));
        }
    }

    /** Regression: a null element of a body array reached {@code v.toString()} and failed with a 500. */
    @Test
    public void bodyArrayWithNullElementsReadsThemLikeAnEmptyFormValue() throws Exception {
        List<ItemParam> params = Arrays.asList(
                param("names", ParamTypeEnum.STRING, ParamLocationEnum.REQUEST_BODY, true, false, null),
                param("nums", ParamTypeEnum.LONG, ParamLocationEnum.REQUEST_BODY, true, false, null));
        HttpServletRequest request = request("POST", "application/json",
                utf8("{\"names\": [\"a\", null, \"b\"], \"nums\": [1, null]}"),
                Collections.emptyMap(), Collections.emptyMap(), false);
        List<ItemParam> invalidArgs = new ArrayList<>();
        Map<String, Object> merged = service.mergeParameters(request, params, invalidArgs);
        Assert.assertTrue(invalidArgs.isEmpty());
        Assert.assertEquals(Arrays.asList("a", "", "b"), merged.get("names"));
        Assert.assertEquals(Arrays.asList(1L, null), merged.get("nums"));
    }

    @Test
    public void bodyArrayWithAnUnconvertibleElementIsInvalid() throws Exception {
        ItemParam ids = param("ids", ParamTypeEnum.LONG, ParamLocationEnum.REQUEST_BODY, true, false, null);
        HttpServletRequest request = request("POST", "application/json", utf8("{\"ids\": [1, \"x\"]}"),
                Collections.emptyMap(), Collections.emptyMap(), false);
        Assert.assertEquals(Collections.singletonList(ids), merge(request, Collections.singletonList(ids)));
    }

    // ------------------------------------------------------------------ a body that cannot be served

    /**
     * The ways a body declared as JSON is unusable while the request itself is well-formed. Each one
     * fails inside the parser, before any parameter is bound.
     */
    private static List<String> malformedJsonBodies() {
        return Arrays.asList(
                "{\"name\": \"a\"",     // truncated: the closing brace never arrives
                "[",                   // a bare array opener
                "{\"name\": \"a\",}",   // trailing comma
                "{\"name\": a}",        // an unquoted value
                // a secret in a truncated document: the parser's message may quote what it saw
                "{\"token\": \"s3cret-91ab\", ");
    }

    private ApiAssignmentEntity bodyParamConfig() {
        ApiAssignmentEntity config = config(CacheKeyTypeEnum.NONE);
        config.setParams(Collections.singletonList(
                param("name", ParamTypeEnum.STRING, ParamLocationEnum.REQUEST_BODY, false, true, null)));
        return config;
    }

    private HttpServletRequest jsonRequest(String body) {
        return request("POST", "application/json", utf8(body),
                Collections.emptyMap(), Collections.emptyMap(), false);
    }

    /**
     * Whatever a malformed body ends up as, it must not be served: neither the datasource nor the engine
     * may run for a document that could not be read, otherwise SQL executes with the parameters of half
     * a request bound — or with none at all. The body is read before anything else in
     * {@code execute(config, request, ..)}, which is what keeps the engine out of it.
     */
    @Test
    public void malformedJsonBodyNeverReachesTheDatasourceOrTheEngine() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity config = bodyParamConfig();
        int raised = 0;
        for (String body : malformedJsonBodies()) {
            try {
                service.execute(config, jsonRequest(body), false);
                Assert.fail("a body that does not parse must not be answered: " + body);
            } catch (RuntimeException e) {
                raised++;
            }
        }
        Assert.assertEquals("every malformed body is refused", malformedJsonBodies().size(), raised);
        Assert.assertEquals("the datasource is not even looked up", 0, dao.getByIdCalls.get());
        Assert.assertEquals("the engine must never run for a body that does not parse",
                0, recordingEngine.paramCalls.size());
    }

    /**
     * A broken JSON body is the caller's mistake and gets the answer this service owns for client
     * faults: {@code CommonException(ERROR_INVALID_ARGUMENT)}, which the executor's
     * AuthenticationFilter turns into HTTP 400. The JSON extractor wraps the parser's failure in a
     * RuntimeException; left alone that wrapper escaped as an anonymous 500, recorded and alarmed as
     * a server failure for a request the server should simply have refused.
     */
    @Test
    public void malformedJsonBodyIsRefusedAsAnInvalidArgumentAndNothingRuns() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity config = bodyParamConfig();
        for (String body : malformedJsonBodies()) {
            CommonException refused = null;
            try {
                service.execute(config, jsonRequest(body), false);
                Assert.fail("a body that does not parse must not be answered: " + body);
            } catch (CommonException e) {
                refused = e;
            }
            String of = "for body " + body;
            Assert.assertNotNull(of + " is refused as a client error", refused);
            Assert.assertEquals(of, ResponseErrorCode.ERROR_INVALID_ARGUMENT, refused.getCode());
            // the parser's message quotes the body: none of it may reach the answer
            Assert.assertFalse(of, String.valueOf(refused.getMessage()).contains("s3cret"));
        }
        Assert.assertEquals("the datasource is not even looked up", 0, dao.getByIdCalls.get());
        Assert.assertEquals("the engine must never run for a body that does not parse",
                0, recordingEngine.paramCalls.size());
    }

    /**
     * A Content-Type the parser refuses (no type, an empty charset, an unknown charset) is the caller's
     * mistake as well: it used to escape the JSON branch above as an IllegalArgumentException and end as a
     * 500, recorded and alarmed as a server failure. It is refused as an argument error, before any
     * extractor or the engine runs.
     */
    @Test
    public void malformedContentTypeIsRefusedAsAnInvalidArgumentAndNothingRuns() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity config = bodyParamConfig();
        for (String contentType : Arrays.asList("garbage", "text/plain; charset=", "application/json;charset=not-a-charset")) {
            CommonException refused = null;
            try {
                service.execute(config, request("POST", contentType, utf8("{}"),
                        Collections.emptyMap(), Collections.emptyMap(), false), false);
                Assert.fail("an unusable content type must be refused: " + contentType);
            } catch (CommonException e) {
                refused = e;
            }
            String of = "for content type " + contentType;
            Assert.assertNotNull(of, refused);
            Assert.assertEquals(of, ResponseErrorCode.ERROR_INVALID_ARGUMENT, refused.getCode());
        }
        Assert.assertEquals("the datasource is not even looked up", 0, dao.getByIdCalls.get());
        Assert.assertEquals("the engine must never run for an unusable content type",
                0, recordingEngine.paramCalls.size());
    }

    /**
     * {@code charset=UTF-8} in the content type is not policed: bytes that are not valid UTF-8 are
     * decoded leniently (U+FFFD per bad byte) and the request is served with that value. Pinned so
     * that a stricter decoder — which would turn such a request into an error — cannot slip in
     * unnoticed.
     */
    @Test
    public void nonUtf8BytesInAJsonBodyAreDecodedLenientlyNotRejected() throws Exception {
        useRecordingEngine();
        ApiAssignmentEntity config = bodyParamConfig();
        byte[] body = concat(utf8("{\"name\": \"a"), new byte[]{(byte) 0xFF, (byte) 0xFE}, utf8("\"}"));

        ResultEntity<Object> result = service.execute(config, request("POST", "application/json", body,
                Collections.emptyMap(), Collections.emptyMap(), false), false);

        Assert.assertEquals(Integer.valueOf(ResponseErrorCode.SUCCESS.getCode()), result.getCode());
        Assert.assertEquals("a\uFFFD\uFFFD", recordingEngine.paramCalls.get(0).get("name"));
    }

    private static byte[] concat(byte[]... parts) {
        int length = 0;
        for (byte[] part : parts) {
            length += part.length;
        }
        byte[] all = new byte[length];
        int at = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, all, at, part.length);
            at += part.length;
        }
        return all;
    }

    // ------------------------------------------------------------------ HTTP-type data source

    /**
     * Points the service at an HTTP-type data source. {@code DataSourceUtils.getHikariDataSource} probes
     * a new pool with the type's own statement ("GET /"), which H2 cannot answer, so the H2 pool is
     * created for the MySQL-typed twin first: {@code DataSourceEntity.isSame} does not compare the type,
     * and the HTTP-typed row with otherwise identical fields reuses that pool.
     */
    private void useHttpDatasource() throws Exception {
        poolOf(dataSourceEntity());
        DataSourceEntity http = dataSourceEntity();
        http.setType(ProductTypeEnum.HTTP);
        dao.entity = http;
        DriverLoadService driverLoadService = new DriverLoadService();
        Map<ProductTypeEnum, Map<String, File>> drivers = new HashMap<>();
        drivers.put(ProductTypeEnum.MYSQL, Collections.singletonMap("test", h2DriverDir()));
        drivers.put(ProductTypeEnum.HTTP, Collections.singletonMap("test", h2DriverDir()));
        setField(driverLoadService, "drivers", drivers);
        setField(service, "driverLoadService", driverLoadService);
    }

    private void assertSuccessData(Object expected) {
        ResultEntity<Object> result = service.execute(config(CacheKeyTypeEnum.NONE), Collections.emptyMap(), false);
        Assert.assertEquals(Integer.valueOf(ResponseErrorCode.SUCCESS.getCode()), result.getCode());
        Assert.assertEquals(expected, result.getData());
    }

    /**
     * An HTTP-type data source is read through the SQL engine like any other: the driver answers one
     * row whose columns carry the response, the engine hands back {@code [rows]}, and doExecute
     * unwraps it with {@code ((List) answer).get(0)} — one row is the assumption behind that code.
     */
    @Test
    public void httpDatasourceAnswerIsUnwrappedToItsSingleRow() throws Exception {
        useRecordingEngine();
        useHttpDatasource();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("body", "[{\"id\":1}]");
        recordingEngine.response = Collections.<Object>singletonList(new ArrayList<>(Collections.singletonList(row)));
        assertSuccessData(row);

        // more than one row: still only the first is answered (the HTTP driver is expected to produce one)
        Map<String, Object> other = new LinkedHashMap<>();
        other.put("body", "second");
        recordingEngine.response = Collections.<Object>singletonList(new ArrayList<>(Arrays.asList(row, other)));
        assertSuccessData(row);
    }

    /**
     * A response that carries no rows at all (an empty list) comes back from the engine as one empty
     * row list. That is an empty answer, not an IndexOutOfBoundsException turned 500 (the unwrap used
     * to read element 0 of it unconditionally).
     */
    @Test
    public void httpDatasourceAnswerWithoutRowsAnswersAnEmptyResult() throws Exception {
        useRecordingEngine();
        useHttpDatasource();
        recordingEngine.response = Collections.<Object>singletonList(new ArrayList<>());
        assertSuccessData(Collections.emptyList());
    }

    /**
     * The shapes next to the empty one that do get through: one null row, one empty row, and no
     * script result at all are answered as an empty result — nothing is dereferenced.
     */
    @Test
    public void httpDatasourceAnswerWithOneNullOrEmptyRowAnswersAnEmptyResult() throws Exception {
        useRecordingEngine();
        useHttpDatasource();

        // one null row
        recordingEngine.response = Collections.<Object>singletonList(new ArrayList<>(Collections.singletonList(null)));
        assertSuccessData(null);
        // one empty row
        recordingEngine.response = Collections.<Object>singletonList(
                new ArrayList<>(Collections.singletonList(new LinkedHashMap<>())));
        assertSuccessData(Collections.emptyMap());
        // no script produced a result
        recordingEngine.response = new ArrayList<>();
        assertSuccessData(null);
    }

    // ------------------------------------------------------------------ an engine that answers nothing

    /**
     * The one shape that used to be lost: a single null result. A one-element list was unwrapped with
     * Stream.findAny(), which throws a NullPointerException when the element it selects is null, so the
     * orElse(null) that showed what was meant (an empty answer) was never reached. The script engine
     * really produces this shape: a script whose last statement has no value evaluates to null, and
     * the engine returns exactly [null].
     */
    @Test
    public void aSingleNullEngineResultAnswersAnEmptyResult() throws Exception {
        useRecordingEngine();
        recordingEngine.response = Collections.<Object>singletonList(null);
        assertSuccessData(null);
        Assert.assertEquals("the engine did run: the answer is read from its (empty) result",
                1, recordingEngine.paramCalls.size());
    }
}
