// Use of this source code is governed by a BSD-style license
package com.cs.core.servlet;

import cn.hutool.extra.spring.SpringUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.cs.common.dto.ItemParam;
import com.cs.common.enums.*;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.driver.DriverLoadService;
import com.cs.core.exec.ApiExecuteService;
import com.cs.core.exec.ExecutorMetadataCache;
import com.cs.core.exec.engine.ApiExecutorEngine;
import com.cs.core.exec.engine.ApiExecutorEngineFactory;
import com.cs.core.exec.extractor.FormHttpRequestBodyExtractor;
import com.cs.core.exec.extractor.JsonHttpRequestBodyExtractor;
import com.cs.core.executor.UnifyAlarmOpsService;
import com.cs.core.util.DataSourceUtils;
import com.cs.executor.model.HttpApiServlet;
import com.cs.persistence.dao.ApiOnlineDao;
import com.cs.persistence.dao.DataSourceDao;
import com.cs.persistence.entity.AccessRecordEntity;
import com.cs.persistence.entity.ApiAssignmentEntity;
import com.cs.persistence.entity.ApiContextEntity;
import com.cs.persistence.entity.DataSourceEntity;
import com.cs.persistence.mapper.AccessRecordMapper;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.*;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.env.Environment;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

/**
 * How the executor answers a data API call whose body cannot be used, on the real path a request
 * takes: {@code AuthenticationFilter} → {@code HttpApiServlet} → {@code ApiExecuteService}. The SQL
 * engine and the metadata tables are replaced by fakes, and the H2 driver directory stands in for a
 * JDBC driver directory (the same arrangement as ApiExecuteServiceTest).
 *
 * <p>Three answers are put next to each other on purpose. A missing required parameter is refused the
 * way every client fault should be (HTTP 400, ERROR_INVALID_ARGUMENT, nothing executed). A JSON body
 * that does not parse is refused the same way, and an HTTP-type answer that carries no rows is a
 * legitimate empty answer (HTTP 200).
 */
public class DataApiBodyFaultAnswerTest {

    /** Ids far from the ones ApiExecuteServiceTest uses: the pools behind them are static state. */
    private static final long H2_DS_ID = 91021L;
    private static final long HTTP_DS_ID = 91022L;

    // ------------------------------------------------------------------ fakes

    /** Replaces the SQL engine in the factory's engine map; records what doExecute passed down. */
    private static class RecordingEngine implements ApiExecutorEngine {
        final List<Map<String, Object>> paramCalls = new ArrayList<>();
        volatile List<Object> response = Collections.<Object>singletonList("from-engine");

        @Override
        public void setPrintSqlLog(boolean printSqlLog) {
            // not asserted
        }

        @Override
        public List<Object> execute(List<ApiContextEntity> scripts, Map<String, Object> params,
                                    NamingStrategyEnum strategy, boolean dollarSubstitutionAllowed) {
            paramCalls.add(new LinkedHashMap<>(params));
            return response;
        }
    }

    /** Serves the datasource rows by id. */
    private static class StubDataSourceDao extends DataSourceDao {
        final Map<Long, DataSourceEntity> rows = new HashMap<>();

        @Override
        public DataSourceEntity getById(Long id) {
            return rows.get(id);
        }
    }

    /** Answers HTTP like AuthenticationFilter expects it and remembers status and body. */
    private final Integer[] status = {200};
    private StringWriter responseBody;
    private HttpServletResponse response;

    // ------------------------------------------------------------------ fixtures

    private ApiExecuteService service;
    private RecordingEngine engine;
    private AuthenticationFilter filter;
    private final Map<String, ApiAssignmentEntity> onlineApis = new HashMap<>();
    private final List<Object[]> accessRecords = new CopyOnWriteArrayList<>();
    private final List<Map<String, String>> alarms = new CopyOnWriteArrayList<>();
    private Map<ExecuteEngineEnum, BiFunction<HikariDataSource, ProductTypeEnum, ApiExecutorEngine>> originalEngineMap;
    private Object originalBeanFactory;

    @Before
    public void setUp() throws Exception {
        engine = new RecordingEngine();
        swapEngine();
        // DataSourceUtils.decrypt and JacksonUtils.getTimezone ask the Spring Environment: stub it
        installStubEnvironment();

        File driverDir = h2DriverDir();
        DriverLoadService driverLoadService = new DriverLoadService();
        Map<ProductTypeEnum, Map<String, File>> drivers = new HashMap<>();
        drivers.put(ProductTypeEnum.MYSQL, Collections.singletonMap("test", driverDir));
        drivers.put(ProductTypeEnum.HTTP, Collections.singletonMap("test", driverDir));
        inject(driverLoadService, "drivers", drivers);

        ExecutorMetadataCache metadataCache = new ExecutorMetadataCache();
        metadataCache.init();

        service = new ApiExecuteService();
        StubDataSourceDao dataSourceDao = new StubDataSourceDao();
        dataSourceDao.rows.put(H2_DS_ID, dataSourceEntity(H2_DS_ID, ProductTypeEnum.MYSQL));
        dataSourceDao.rows.put(HTTP_DS_ID, dataSourceEntity(HTTP_DS_ID, ProductTypeEnum.HTTP));
        inject(service, "dataSourceDao", dataSourceDao);
        inject(service, "executorMetadataCache", metadataCache);
        inject(service, "driverLoadService", driverLoadService);
        inject(service, "requestBodyExtractors", Arrays.asList(
                new JsonHttpRequestBodyExtractor(), new FormHttpRequestBodyExtractor()));
        // The pools. An HTTP-typed row cannot create its own (the type's probe statement is "GET /",
        // which H2 does not answer), its MySQL twin can, and DataSourceEntity.isSame does not compare
        // the type — so the HTTP row reuses the twin's pool.
        DataSourceUtils.getHikariDataSource(dataSourceEntity(HTTP_DS_ID, ProductTypeEnum.MYSQL),
                driverDir.getAbsolutePath());
        DataSourceUtils.getHikariDataSource(dataSourceEntity(H2_DS_ID, ProductTypeEnum.MYSQL),
                driverDir.getAbsolutePath());

        onlineApis.put("POST:probe", api(71L, "probe", H2_DS_ID));
        onlineApis.put("POST:http-probe", api(72L, "http-probe", HTTP_DS_ID));

        ApiOnlineDao apiOnlineDao = new ApiOnlineDao() {
            @Override
            public ApiAssignmentEntity getByUk(HttpMethodEnum method, String path) {
                return onlineApis.get(method.name() + ":" + path);
            }
        };
        filter = new AuthenticationFilter();
        inject(filter, "apiOnlineDao", apiOnlineDao);
        inject(filter, "executorMetadataCache", metadataCache);
        inject(filter, "accessRecordMapper", recordingMapper());
        inject(filter, "unifyAlarmOpsService", new UnifyAlarmOpsService() {
            @Override
            public void triggerAlarm(Map<String, String> dataModel) {
                alarms.add(dataModel);
            }
        });

        responseBody = new StringWriter();
        response = (HttpServletResponse) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{HttpServletResponse.class}, (proxy, m, a) -> {
                    switch (m.getName()) {
                        case "getWriter":
                            return new PrintWriter(responseBody, true);
                        case "getStatus":
                            return status[0];
                        case "setStatus":
                            status[0] = (Integer) a[0];
                            return null;
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == a[0];
                        case "toString":
                            return "stubResponse";
                        default:
                            // setContentType / setCharacterEncoding / ... have nothing to hold
                            return null;
                    }
                });
    }

    @After
    public void tearDown() throws Exception {
        RequestContextHolder.resetRequestAttributes();
        Field engineMap = ApiExecutorEngineFactory.class.getDeclaredField("engineMap");
        engineMap.setAccessible(true);
        engineMap.set(null, originalEngineMap);
        Field beanFactory = SpringUtil.class.getDeclaredField("beanFactory");
        beanFactory.setAccessible(true);
        beanFactory.set(null, originalBeanFactory);
        DataSourceUtils.dropHikariDataSource(H2_DS_ID);
        DataSourceUtils.dropHikariDataSource(HTTP_DS_ID);
    }

    @SuppressWarnings("unchecked")
    private void swapEngine() throws Exception {
        Field field = ApiExecutorEngineFactory.class.getDeclaredField("engineMap");
        field.setAccessible(true);
        originalEngineMap = (Map<ExecuteEngineEnum, BiFunction<HikariDataSource, ProductTypeEnum, ApiExecutorEngine>>)
                field.get(null);
        Map<ExecuteEngineEnum, BiFunction<HikariDataSource, ProductTypeEnum, ApiExecutorEngine>> replacement =
                new HashMap<>(originalEngineMap);
        replacement.put(ExecuteEngineEnum.SQL, (ds, type) -> engine);
        field.set(null, replacement);
    }

    /** Returns every default the stub Environment does, i.e. "credentials are not AES-encrypted". */
    private void installStubEnvironment() throws Exception {
        Environment environment = (Environment) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class[]{Environment.class}, (proxy, m, a) -> {
                    String name = m.getName();
                    if ("getProperty".equals(name) && null != a && a.length > 1) {
                        return a[1];
                    }
                    if ("hashCode".equals(name)) {
                        return System.identityHashCode(proxy);
                    }
                    if ("toString".equals(name)) {
                        return "stubEnvironment";
                    }
                    return null;
                });
        Object beanFactory = Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class[]{ConfigurableListableBeanFactory.class}, (proxy, m, a) -> {
                    String name = m.getName();
                    if ("getBean".equals(name) && null != a && 1 == a.length && a[0] instanceof Class) {
                        return Environment.class.isAssignableFrom((Class<?>) a[0]) ? environment : null;
                    }
                    if ("getBeansOfType".equals(name)) {
                        return Collections.emptyMap();
                    }
                    if ("hashCode".equals(name)) {
                        return System.identityHashCode(proxy);
                    }
                    if ("toString".equals(name)) {
                        return "stubBeanFactory";
                    }
                    return null;
                });
        Field field = SpringUtil.class.getDeclaredField("beanFactory");
        field.setAccessible(true);
        originalBeanFactory = field.get(null);
        field.set(null, beanFactory);
    }

    private AccessRecordMapper recordingMapper() {
        return (AccessRecordMapper) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{AccessRecordMapper.class}, (proxy, m, a) -> {
                    if ("insert".equals(m.getName())) {
                        accessRecords.add(a);
                        return 1;
                    }
                    if (m.getReturnType() == int.class) {
                        return 0;
                    }
                    return null;
                });
    }

    private static void inject(Object target, String name, Object value) {
        Class<?> type = target.getClass();
        while (null != type) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                field.set(target, value);
                return;
            } catch (NoSuchFieldException e) {
                type = type.getSuperclass();
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
        throw new IllegalStateException("no field " + name);
    }

    /** An H2 datasource; only the type differs between the two the tests use. */
    private static DataSourceEntity dataSourceEntity(long id, ProductTypeEnum type) {
        return DataSourceEntity.builder()
                .id(id)
                .name("h2-" + id)
                .type(type)
                .version("test")
                .driver("org.h2.Driver")
                .url("jdbc:h2:mem:dataApiFaultDb;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
                .username("sa")
                .password("")
                .build();
    }

    private static File h2DriverDir() throws Exception {
        File jar = new File(org.h2.Driver.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Assert.assertTrue("h2 must be on the test classpath as a jar: " + jar, jar.isFile());
        return jar.getParentFile();
    }

    /** A public POST API taking one required string from its JSON body. */
    private static ApiAssignmentEntity api(long id, String path, long datasourceId) {
        ItemParam name = new ItemParam();
        name.setName("name");
        name.setType(ParamTypeEnum.STRING);
        name.setLocation(ParamLocationEnum.REQUEST_BODY);
        name.setIsArray(false);
        name.setRequired(true);
        return ApiAssignmentEntity.builder()
                .id(id)
                .datasourceId(datasourceId)
                .method(HttpMethodEnum.POST)
                .path(path)
                .name(path + "-api")
                .engine(ExecuteEngineEnum.SQL)
                .cacheKeyType(CacheKeyTypeEnum.NONE)
                .namingStrategy(NamingStrategyEnum.CAMEL_CASE)
                .contextList(Collections.singletonList(new ApiContextEntity("select 1")))
                .params(Collections.singletonList(name))
                .responseFormat(Collections.emptyMap())
                .open(true)      // no credentials: the body is the only thing a caller can get wrong
                .alarm(true)     // failures of this API are reported
                .build();
    }

    /** Sends {@code body} to the API published at {@code path} through filter and servlet. */
    private void serve(String path, byte[] body) throws Exception {
        HttpServletRequest request = (HttpServletRequest) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (proxy, m, a) -> {
                    switch (m.getName()) {
                        case "getRequestURI":
                            return "/api/" + path;
                        case "getContextPath":
                            return "";
                        case "getMethod":
                            return "POST";
                        case "getContentType":
                            return "application/json";
                        case "getRemoteAddr":
                            return "10.0.0.1";
                        case "getParameterMap":
                            return Collections.emptyMap();
                        case "getInputStream":
                            return servletInputStream(body);
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == a[0];
                        case "toString":
                            return "stubRequest";
                        default:
                            // headers, query parameters, ... none
                            return null;
                    }
                });
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        HttpServlet servlet = new HttpApiServlet(service, false);
        try {
            filter.doFilter(request, response, (req, resp) -> servlet.service(req, resp));
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    private static ServletInputStream servletInputStream(byte[] body) {
        ByteArrayInputStream delegate = new ByteArrayInputStream(body);
        return new ServletInputStream() {
            @Override
            public int read() {
                return delegate.read();
            }

            @Override
            public int read(byte[] b, int off, int len) {
                return delegate.read(b, off, len);
            }

            @Override
            public boolean isFinished() {
                return delegate.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener readListener) {
                // no async support needed
            }
        };
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** The business code of the JSON envelope that was answered. */
    private Integer answeredCode() {
        JSONObject answer = JSONUtil.parseObj(responseBody.toString());
        return answer.getInt("code");
    }

    private void awaitRecords(int expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (accessRecords.size() < expected && System.currentTimeMillis() < deadline) {
            TimeUnit.MILLISECONDS.sleep(20);
        }
        Assert.assertEquals("access records are written on another thread", expected, accessRecords.size());
    }

    private void awaitAlarms(int expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (alarms.size() < expected && System.currentTimeMillis() < deadline) {
            TimeUnit.MILLISECONDS.sleep(20);
        }
        Assert.assertEquals("alarms are raised on another thread", expected, alarms.size());
    }

    // ------------------------------------------------------------------ the answers

    /** The control: the very same call, with everything in order, is served. */
    @Test
    public void aWellFormedBodyIsServedWithTheEnginesAnswer() throws Exception {
        serve("probe", utf8("{\"name\": \"ok\"}"));

        Assert.assertEquals(200, status[0].intValue());
        Assert.assertEquals(Integer.valueOf(ResponseErrorCode.SUCCESS.getCode()), answeredCode());
        Assert.assertEquals("from-engine", JSONUtil.parseObj(responseBody.toString()).get("data"));
        Assert.assertEquals("the body reached the engine", "ok", engine.paramCalls.get(0).get("name"));
        awaitRecords(1);
        Assert.assertEquals(Integer.valueOf(200), ((AccessRecordEntity) accessRecords.get(0)[0]).getStatus());
        // the record is written first and a 200 reports nothing after it: no alarm can follow
        Assert.assertTrue("a served call raises no alarm", alarms.isEmpty());
    }

    /**
     * The control for client faults: a body that parses but lacks a required parameter is refused
     * as an invalid argument — 400, its own code in the envelope, nothing executed, and the access
     * record says 400. (The failure alarm of an API follows every answer that is not a 200, this
     * one included; what sets the two cases below apart is the status, in the answer and in the
     * record.)
     */
    @Test
    public void aMissingRequiredParameterIsA400ThatRunsNothing() throws Exception {
        serve("probe", utf8("{}"));

        Assert.assertEquals(400, status[0].intValue());
        Assert.assertEquals(Integer.valueOf(ResponseErrorCode.ERROR_INVALID_ARGUMENT.getCode()), answeredCode());
        Assert.assertTrue("the engine must not run", engine.paramCalls.isEmpty());
        awaitRecords(1);
        Assert.assertEquals(Integer.valueOf(400), ((AccessRecordEntity) accessRecords.get(0)[0]).getStatus());
        awaitAlarms(1);
        Assert.assertEquals("/api/probe", alarms.get(0).get("path"));
    }

    /**
     * A truncated JSON body is as much the caller's mistake as the missing parameter above and is
     * refused the same way: 400, ERROR_INVALID_ARGUMENT, nothing executed, the access record says
     * 400. The parser's message quotes the body, so none of it may reach the answer.
     */
    @Test
    public void aJsonBodyThatDoesNotParseIsA400ThatRunsNothing() throws Exception {
        serve("probe", utf8("{\"name\": \"s3cret-7f31\""));

        Assert.assertEquals(400, status[0].intValue());
        Assert.assertEquals(Integer.valueOf(ResponseErrorCode.ERROR_INVALID_ARGUMENT.getCode()), answeredCode());
        Assert.assertFalse("the parser's message quotes the body: none of it may reach the answer",
                responseBody.toString().contains("s3cret-7f31"));
        Assert.assertTrue("the engine must never run for a body that does not parse",
                engine.paramCalls.isEmpty());

        awaitRecords(1);
        Assert.assertEquals("recorded as a client fault", Integer.valueOf(400),
                ((AccessRecordEntity) accessRecords.get(0)[0]).getStatus());
        awaitAlarms(1);
        Assert.assertEquals("/api/probe", alarms.get(0).get("path"));
    }

    /**
     * An HTTP-type data source whose response carries no rows is a legitimate answer: 200 with an
     * empty result. The unwrap of the engine's answer used to read element 0 of the row list and
     * threw an IndexOutOfBoundsException, which reached the caller as a 500.
     */
    @Test
    public void anHttpAnswerWithoutRowsIsA200WithAnEmptyResult() throws Exception {
        // what the SQL engine hands back for a query without rows: one, empty, row list
        engine.response = Collections.<Object>singletonList(new ArrayList<>());

        serve("http-probe", utf8("{\"name\": \"x\"}"));

        Assert.assertEquals(200, status[0].intValue());
        Assert.assertEquals("the engine ran and its empty answer is served",
                1, engine.paramCalls.size());
        Assert.assertTrue("an empty result, not an error envelope: " + responseBody,
                responseBody.toString().contains("[]"));
        awaitRecords(1);
        Assert.assertEquals(Integer.valueOf(200),
                ((AccessRecordEntity) accessRecords.get(0)[0]).getStatus());
        Assert.assertTrue("a served call raises no alarm", alarms.isEmpty());
    }
}
