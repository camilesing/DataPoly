// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine.impl;

import com.cs.common.consts.Constants;
import com.cs.common.enums.NamingStrategyEnum;
import com.cs.common.enums.ProductTypeEnum;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.persistence.entity.ApiContextEntity;
import com.cs.testing.HutoolSpringStub;
import com.cs.testing.HutoolSpringStub.Registration;
import com.cs.testing.fixtures.H2Fixtures;
import com.cs.testing.fixtures.H2TestDatabase;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.*;

/**
 * GRAPHQL engine end-to-end over an in-memory H2 database (MySQL pagination dialect): field
 * selection pruning, argument/variable binding into MyBatis dynamic SQL, the variables-as-JSON-
 * string debug path, pagination via the apiPageNum/apiPageSize convention, mutations, GraphQL
 * error semantics and the compiled-schema cache.
 */
public class GraphqlExecutorServiceTest {

    private static final String SDL = "type Query {\n" +
            "  users(id: Long, nameLike: String): [User]\n" +
            "    @sql(sql: \"\"\"SELECT id, name, age, birthday FROM t_user WHERE 1=1\n" +
            "      <if test=\"id != null\"> AND id = #{id}</if>\n" +
            "      <if test=\"nameLike != null and nameLike != ''\"> AND name LIKE CONCAT('%', #{nameLike}, '%')</if>\"\"\")\n" +
            "}\n" +
            "type Mutation {\n" +
            "  addUser(name: String): String\n" +
            "    @sql(sql: \"\"\"INSERT INTO t_user(name, age, birthday) VALUES (#{name}, 0, CURRENT_DATE)\"\"\")\n" +
            "}\n" +
            "type User { id: Long  name: String  age: Int  birthday: Date }\n";

    private HikariDataSource dataSource;

    /** Keys of the JVM-wide schema cache when the test started: none the test adds may survive it. */
    private Set<String> cacheKeysBefore;
    private static Set<String> cacheKeysBeforeClass;
    /** The container the test runs against: none unless {@link #installEnvironment(Map)} swaps it; closed after every test. */
    private Registration spring;

    @BeforeClass
    public static void rememberTheSchemaCache() throws Exception {
        cacheKeysBeforeClass = new HashSet<>(schemaCache().keySet());
    }

    @Before
    public void setUp() throws Exception {
        dataSource = new HikariDataSource();
        // DATABASE_TO_LOWER keeps unquoted identifiers lower case so column labels match the SDL
        // field names after camel-case conversion (H2's default folds them to upper case)
        dataSource.setJdbcUrl(H2TestDatabase.scratchDb("graphqlEngine"));
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        H2Fixtures.t_userWithBirthdays(dataSource);
        cacheKeysBefore = new HashSet<>(schemaCache().keySet());
        spring = HutoolSpringStub.installNone();
    }

    @After
    public void tearDown() throws Exception {
        // SCHEMA_CACHE is JVM-wide: the runtimes this test assembled, and above all the ones it seeded by
        // hand (failing executions, LRU filler), must not outlive it and surface in a later test class
        schemaCache().keySet().retainAll(cacheKeysBefore);
        if (null != dataSource) {
            dataSource.close();
        }
        spring.close();
    }

    @AfterClass
    public static void schemaCacheIsLeftAsItWasFound() throws Exception {
        Assert.assertTrue("no key of this class may leak into the JVM-wide schema cache: " + schemaCache().keySet(),
                cacheKeysBeforeClass.containsAll(schemaCache().keySet()));
    }

    private GraphqlExecutorService engine() {
        return new GraphqlExecutorService(dataSource, ProductTypeEnum.MYSQL);
    }

    private List<ApiContextEntity> sdlContext() {
        return Collections.singletonList(ApiContextEntity.builder().sqlText(SDL).build());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> execute(String query, Object variables) {
        Map<String, Object> params = new HashMap<>();
        params.put(Constants.PARAM_GRAPHQL_QUERY, query);
        params.put(Constants.PARAM_GRAPHQL_VARIABLES, variables);
        List<Object> results = engine().execute(sdlContext(), params, NamingStrategyEnum.CAMEL_CASE, true);
        Assert.assertEquals(1, results.size());
        return (Map<String, Object>) results.get(0);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> usersOf(Map<String, Object> result) {
        Assert.assertTrue("expected no errors: " + result.get("errors"),
                null == result.get("errors") || ((List<?>) result.get("errors")).isEmpty());
        return (List<Map<String, Object>>) ((Map<String, Object>) result.get("data")).get("users");
    }

    @Test
    public void fieldSelectionPrunesOutput() {
        List<Map<String, Object>> users = usersOf(execute("{ users { name } }", null));
        Assert.assertEquals(3, users.size());
        Assert.assertEquals("alice", users.get(0).get("name"));
        Assert.assertFalse("unselected column must be pruned", users.get(0).containsKey("id"));
    }

    @Test
    public void longScalarSerializesJdbcValues() {
        List<Map<String, Object>> users = usersOf(execute("{ users { id } }", null));
        Assert.assertEquals(Long.valueOf(1L), users.get(0).get("id"));
    }

    @Test
    public void dateScalarSerializesAsIsoDateString() {
        List<Map<String, Object>> users = usersOf(execute("{ users { name birthday } }", null));
        Assert.assertEquals("1994-05-06", users.get(0).get("birthday"));
    }

    @Test
    public void literalArgumentFiltersRowsThroughDynamicIf() {
        List<Map<String, Object>> users = usersOf(execute("{ users(id: 2) { name } }", null));
        Assert.assertEquals(1, users.size());
        Assert.assertEquals("bob", users.get(0).get("name"));
    }

    @Test
    public void variableArgumentFiltersRowsThroughDynamicIf() {
        List<Map<String, Object>> users = usersOf(
                execute("query($uid: Long) { users(id: $uid) { name } }", Map.of("uid", 1L)));
        Assert.assertEquals(1, users.size());
        Assert.assertEquals("alice", users.get(0).get("name"));
    }

    @Test
    public void stringLikeConditionMatchesSubstring() {
        List<Map<String, Object>> users = usersOf(
                execute("query($n: String) { users(nameLike: $n) { name } }", Map.of("n", "a")));
        Assert.assertEquals(Arrays.asList("alice", "carol"),
                users.stream().map(u -> u.get("name")).collect(java.util.stream.Collectors.toList()));
    }

    @Test
    public void variablesAcceptedAsJsonStringForDebugPath() {
        List<Map<String, Object>> users = usersOf(
                execute("query($uid: Long) { users(id: $uid) { name } }", "{\"uid\": 3}"));
        Assert.assertEquals(1, users.size());
        Assert.assertEquals("carol", users.get(0).get("name"));
    }

    @Test
    public void paginationFollowsApiPageConvention() {
        Map<String, Object> variables = new HashMap<>();
        variables.put(Constants.PARAM_PAGE_NUMBER, 2);
        variables.put(Constants.PARAM_PAGE_SIZE, 2);
        List<Map<String, Object>> users = usersOf(execute("{ users { name } }", variables));
        Assert.assertEquals(1, users.size());
        Assert.assertEquals("carol", users.get(0).get("name"));
    }

    @Test
    public void mutationFieldExecutesInsert() throws Exception {
        Map<String, Object> result = execute("mutation { addUser(name: \"dave\") }", null);
        Assert.assertTrue("expected no errors: " + result.get("errors"),
                null == result.get("errors") || ((List<?>) result.get("errors")).isEmpty());
        Assert.assertEquals("(1) rows affected", ((Map<String, Object>) result.get("data")).get("addUser"));
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM t_user")) {
            Assert.assertTrue(rs.next());
            Assert.assertEquals(4, rs.getInt(1));
        }
    }

    @Test
    public void unknownFieldReportsGraphqlErrorInsteadOfThrowing() {
        Map<String, Object> result = execute("{ missing }", null);
        Assert.assertNull(result.get("data"));
        Assert.assertFalse(((List<?>) result.get("errors")).isEmpty());
    }

    @Test
    public void missingQueryParamRejected() {
        try {
            engine().execute(sdlContext(), Collections.emptyMap(), NamingStrategyEnum.CAMEL_CASE, true);
            Assert.fail("missing query must fail");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void multipleContextsRejected() {
        Map<String, Object> params = new HashMap<>();
        params.put(Constants.PARAM_GRAPHQL_QUERY, "{ users { name } }");
        try {
            engine().execute(Arrays.asList(ApiContextEntity.builder().sqlText(SDL).build(),
                            ApiContextEntity.builder().sqlText(SDL).build()),
                    params, NamingStrategyEnum.CAMEL_CASE, true);
            Assert.fail("multiple SDL documents must fail");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void introspectionAvailableByDefault() {
        Map<String, Object> result = execute("{ __schema { queryType { name } } }", null);
        Map<?, ?> data = (Map<?, ?>) result.get("data");
        Map<?, ?> schema = (Map<?, ?>) data.get("__schema");
        Assert.assertEquals("Query", ((Map<?, ?>) schema.get("queryType")).get("name"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void compiledSchemaCachedPerSdl() throws Exception {
        Field cacheField = GraphqlExecutorService.class.getDeclaredField("SCHEMA_CACHE");
        cacheField.setAccessible(true);
        Map<String, Object> cache = (Map<String, Object>) cacheField.get(null);
        Assert.assertEquals(3, usersOf(execute("{ users { name } }", null)).size());
        // the compiled instances themselves: a rebuild under the same key leaves the size unchanged
        Map<String, Object> compiled = new HashMap<>(cache);
        Assert.assertFalse(compiled.isEmpty());
        Assert.assertEquals(3, usersOf(execute("{ users { name } }", null)).size());
        Assert.assertEquals(compiled.size(), cache.size());
        for (Map.Entry<String, Object> entry : compiled.entrySet()) {
            Assert.assertSame("identical SDL must reuse the compiled schema", entry.getValue(), cache.get(entry.getKey()));
        }
    }

    // ------------------------------------------------------------------ error/edge extensions

    /** SDL variants unique per scenario: the schema cache is keyed by SDL digest, so each
     *  property-dependent build (introspection off, slow fetcher, broken SQL) needs its own SDL. */
    private static final String SDL_BROKEN_TABLE = "type Query {\n" +
            "  broken: [String] @sql(sql: \"\"\"SELECT id FROM no_such_table\"\"\")\n" +
            "}\n";

    private static final String SDL_DOLLAR = "type Query {\n" +
            "  dyn(name: String): [String] @sql(sql: \"\"\"SELECT name FROM t_user WHERE name = '${name}'\"\"\")\n" +
            "}\n";

    private static final String SDL_PING_INTROSPECTION = "type Query {\n" +
            "  pingA: String @sql(sql: \"\"\"SELECT 'pong' AS ponga\"\"\")\n" +
            "}\n";

    /** Nested on purpose: a depth-2 query only passes when the garbage limit really fell back to the default. */
    private static final String SDL_PING_GARBAGE = "type Query {\n" +
            "  pingB: [PingB] @sql(sql: \"\"\"SELECT 'pong' AS pongb\"\"\")\n" +
            "}\ntype PingB { pongb: String }\n";

    /** Own SDL for the blank-timeout test; it used to share SDL_PING_GARBAGE with the garbage-max-depth one. */
    private static final String SDL_PING_TIMEOUT_BLANK = "type Query {\n" +
            "  pingE: String @sql(sql: \"\"\"SELECT 'pong' AS ponge\"\"\")\n" +
            "}\n";

    private static final String SDL_PING_INTROSPECTION_ON = "type Query {\n" +
            "  pingD: String @sql(sql: \"\"\"SELECT 'pong' AS pongd\"\"\")\n" +
            "}\n";

    private static final String SDL_PING_MAXDEPTH = "type Query {\n" +
            "  rows: [PingRow] @sql(sql: \"\"\"SELECT 'pong' AS pongc\"\"\")\n" +
            "}\ntype PingRow { pongc: String }\n";

    @SuppressWarnings("unchecked")
    private Map<String, Object> executeWith(String sdl, String query, Object variables) {
        Map<String, Object> params = new HashMap<>();
        params.put(Constants.PARAM_GRAPHQL_QUERY, query);
        params.put(Constants.PARAM_GRAPHQL_VARIABLES, variables);
        List<Object> results = new GraphqlExecutorService(dataSource, ProductTypeEnum.MYSQL)
                .execute(Collections.singletonList(ApiContextEntity.builder().sqlText(sdl).build()),
                        params, NamingStrategyEnum.CAMEL_CASE, true);
        Assert.assertEquals(1, results.size());
        return (Map<String, Object>) results.get(0);
    }

    /**
     * {@link #executeWith} on a schema this very test assembles. The max-depth limit and the introspection
     * pruning are read when the runtime is built, and the runtime is cached JVM-wide by SDL digest: with
     * the entry of an earlier test still cached, a property test runs against that build and passes without
     * ever exercising the branch it is named for. Which test got to build depended on JUnit's method-name
     * hash order — two of them even shared one SDL.
     */
    private Map<String, Object> executeWithFreshSchema(String sdl, String query, Object variables) throws Exception {
        String digest = cn.hutool.crypto.digest.DigestUtil.sha256Hex(sdl);
        schemaCache().remove(digest);
        Map<String, Object> result = executeWith(sdl, query, variables);
        Assert.assertTrue("the schema must have been assembled by this call", schemaCache().containsKey(digest));
        return result;
    }

    /**
     * Swaps the container for one whose Environment carries {@code properties}: the executor reads
     * its switches through it. The registration of the previous container is closed first, so the
     * one handed out here puts back what was there before the test.
     */
    private void installEnvironment(Map<String, String> properties) {
        spring.close();
        spring = HutoolSpringStub.install(HutoolSpringStub.environment(properties));
    }

    @Test
    public void invalidJsonVariablesStringRejected() {
        try {
            execute("query($uid: Long) { users(id: $uid) { name } }", "{not json");
            Assert.fail("invalid variables JSON must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void blankStringAndNonStringVariablesFallBackToEmptyMap() {
        Assert.assertEquals(3, usersOf(execute("{ users { name } }", "")).size());
        Assert.assertEquals(3, usersOf(execute("{ users { name } }", 42)).size());
    }

    @Test
    public void nullParamsBehaveLikeMissingQuery() {
        try {
            new GraphqlExecutorService(dataSource, ProductTypeEnum.MYSQL)
                    .execute(sdlContext(), null, NamingStrategyEnum.CAMEL_CASE, true);
            Assert.fail("null params must fail like a missing query");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void sqlFailureBecomesFieldErrorNotTransportError() {
        Map<String, Object> result = executeWith(SDL_BROKEN_TABLE, "{ broken }", null);
        List<Map<String, Object>> errors = (List<Map<String, Object>>) result.get("errors");
        Assert.assertNotNull(errors);
        Assert.assertFalse(errors.isEmpty());
        Assert.assertTrue("JDBC details must stay server-side, generic message expected",
                errors.get(0).containsValue("SQL execution failed")
                        || String.valueOf(errors.get(0).get("message")).contains("SQL execution failed"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void dollarForbiddenInFieldSqlBecomesFieldError() {
        Map<String, Object> params = new HashMap<>();
        params.put(Constants.PARAM_GRAPHQL_QUERY, "{ dyn(name: \"alice\") }");
        List<Object> results = new GraphqlExecutorService(dataSource, ProductTypeEnum.MYSQL)
                .execute(Collections.singletonList(ApiContextEntity.builder().sqlText(SDL_DOLLAR).build()),
                        params, NamingStrategyEnum.CAMEL_CASE, false);
        Map<String, Object> result = (Map<String, Object>) results.get(0);
        List<Map<String, Object>> errors = (List<Map<String, Object>>) result.get("errors");
        Assert.assertNotNull(errors);
        Assert.assertFalse("${} must surface as a GraphQL error when forbidden", errors.isEmpty());
        Assert.assertTrue(String.valueOf(errors.get(0).get("message")),
                String.valueOf(errors.get(0).get("message")).contains("api.sql.dollar.forbidden"));
    }

    /**
     * {@code introspection-enabled=false} must really refuse introspection (docs/zh/usage.md): pruning the
     * __-prefixed fields from the schema never did, graphql-java resolves __schema/__type as system
     * fields regardless of the query type it was handed. The switch is applied per request now.
     */
    @Test
    @SuppressWarnings("unchecked")
    public void introspectionDisabledAnswersMetaFieldQueriesWithErrors() throws Exception {
        installEnvironment(Collections.singletonMap("datapoly.executor.graphql.introspection-enabled", "false"));

        Map<String, Object> meta = executeWithFreshSchema(SDL_PING_INTROSPECTION,
                "{ __schema { queryType { name } } }", null);
        List<Map<String, Object>> errors = (List<Map<String, Object>>) meta.get("errors");
        Assert.assertNotNull("__schema must be refused", errors);
        Assert.assertFalse("__schema must be refused", errors.isEmpty());
        Assert.assertNull("a refused introspection query returns no data", meta.get("data"));

        // aliases do not sneak past: the merged selection set carries the real field name
        Map<String, Object> aliased = executeWith(SDL_PING_INTROSPECTION, "{ s: __schema { queryType { name } } }", null);
        Assert.assertFalse(((List<?>) aliased.get("errors")).isEmpty());
        Assert.assertNull(aliased.get("data"));

        Map<String, Object> single = executeWith(SDL_PING_INTROSPECTION, "{ __type(name: \"Query\") { name } }", null);
        Assert.assertFalse("__type must be refused too", ((List<?>) single.get("errors")).isEmpty());
        Assert.assertNull(single.get("data"));

        // ordinary fields are untouched, and so is __typename (a type tag, not a schema description)
        Map<String, Object> pong = executeWith(SDL_PING_INTROSPECTION, "{ pingA __typename }", null);
        Assert.assertNull(String.valueOf(pong.get("errors")), pong.get("errors"));
        Map<?, ?> pongData = (Map<?, ?>) pong.get("data");
        Assert.assertEquals("[{ponga=pong}]", pongData.get("pingA"));
        Assert.assertEquals("Query", pongData.get("__typename"));
    }

    @Test
    public void introspectionEnabledPropertyKeepsIntrospectionAvailable() throws Exception {
        // its own SDL: the schema cache is keyed by SDL digest and is shared across tests
        installEnvironment(Collections.singletonMap("datapoly.executor.graphql.introspection-enabled", "true"));
        Map<String, Object> meta = executeWithFreshSchema(SDL_PING_INTROSPECTION_ON,
                "{ __schema { queryType { name } } }", null);
        Assert.assertNull(String.valueOf(meta.get("errors")), meta.get("errors"));
        Map<?, ?> schema = (Map<?, ?>) ((Map<?, ?>) meta.get("data")).get("__schema");
        Assert.assertEquals("Query", ((Map<?, ?>) schema.get("queryType")).get("name"));
    }

    @Test
    public void garbageMaxDepthPropertyFallsBackToDefault() throws Exception {
        installEnvironment(Collections.singletonMap("datapoly.executor.graphql.max-depth", "not-a-number"));
        // depth 2: inside the default limit (10), outside any smaller one a mis-parse could produce
        Map<String, Object> pong = executeWithFreshSchema(SDL_PING_GARBAGE, "{ pingB { pongb } }", null);
        Assert.assertNull(pong.get("errors"));
        Assert.assertEquals(Collections.singletonList(Collections.singletonMap("pongb", "pong")),
                ((Map<?, ?>) pong.get("data")).get("pingB"));
    }

    @Test
    public void maxDepthLimitEnforcedByProperty() throws Exception {
        installEnvironment(Collections.singletonMap("datapoly.executor.graphql.max-depth", "1"));
        Map<String, Object> result = executeWithFreshSchema(SDL_PING_MAXDEPTH, "{ rows { pongc } }", null);
        List<?> errors = (List<?>) result.get("errors");
        Assert.assertNotNull("depth 2 must exceed the configured limit 1", errors);
        Assert.assertFalse(errors.isEmpty());
        Assert.assertTrue(String.valueOf(errors.get(0)),
                String.valueOf(errors.get(0)).contains("depth"));
    }

    @Test
    public void blankTimeoutPropertyFallsBackToDefault() throws Exception {
        installEnvironment(Collections.singletonMap("datapoly.executor.graphql.timeout-seconds", "  "));
        Map<String, Object> pong = executeWith(SDL_PING_TIMEOUT_BLANK, "{ pingE }", null);
        Assert.assertNull(pong.get("errors"));
        Assert.assertEquals("[{ponge=pong}]", ((Map<?, ?>) pong.get("data")).get("pingE"));
    }

    // ------------------------------------------------------------------ execution-failure branches

    @Test
    public void nullScriptsRejected() {
        Map<String, Object> params = new HashMap<>();
        params.put(Constants.PARAM_GRAPHQL_QUERY, "{ users { name } }");
        try {
            new GraphqlExecutorService(dataSource, ProductTypeEnum.MYSQL)
                    .execute(null, params, NamingStrategyEnum.CAMEL_CASE, true);
            Assert.fail("null scripts must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    /** Minimal SDL each stub schema is assembled from (unique per test via suffix replacement). */
    private static String stubSdl(String pingName) {
        return "type Query {\n  " + pingName + ": String @sql(sql: \"\"\"SELECT 'pong' AS p\"\"\")\n}\n";
    }

    private static graphql.schema.GraphQLSchema stubSchema(String sdl) {
        return new com.cs.template.GraphqlSdlTemplate(sdl)
                .buildGraphQLSchema((coordinates, sql) -> environment -> Collections.singletonList("pong"));
    }

    /** GraphQL double whose execution fails before any field resolution with the given throwable. */
    private static graphql.GraphQL failingGraphQL(graphql.schema.GraphQLSchema schema, Throwable failure) {
        return graphql.GraphQL.newGraphQL(schema)
                .instrumentation(new graphql.execution.instrumentation.SimpleInstrumentation() {
                    @Override
                    public graphql.execution.instrumentation.InstrumentationContext<graphql.ExecutionResult> beginExecution(
                            graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters parameters,
                            graphql.execution.instrumentation.InstrumentationState state) {
                        if (failure instanceof RuntimeException) {
                            throw (RuntimeException) failure;
                        }
                        throw (Error) failure;
                    }
                })
                .build();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, graphql.GraphQL> schemaCache() throws Exception {
        Field cacheField = GraphqlExecutorService.class.getDeclaredField("SCHEMA_CACHE");
        cacheField.setAccessible(true);
        return (Map<String, graphql.GraphQL>) cacheField.get(null);
    }

    private static Map<String, Object> queryParams() {
        Map<String, Object> params = new HashMap<>();
        params.put(Constants.PARAM_GRAPHQL_QUERY, "{ ping }");
        return params;
    }

    @Test
    public void commonExceptionFromExecutionIsRethrownAsIs() throws Exception {
        String sdl = stubSdl("pingFailA");
        CommonException boom = new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.graphql.boom");
        schemaCache().put(cn.hutool.crypto.digest.DigestUtil.sha256Hex(sdl),
                failingGraphQL(stubSchema(sdl), boom));
        try {
            engine().execute(Collections.singletonList(ApiContextEntity.builder().sqlText(sdl).build()),
                    queryParams(), NamingStrategyEnum.CAMEL_CASE, true);
            Assert.fail("the engine-level CommonException must cross unchanged");
        } catch (CommonException e) {
            Assert.assertSame(boom, e);
        }
    }

    @Test
    public void runtimeExceptionFromExecutionIsRethrownAsIs() throws Exception {
        String sdl = stubSdl("pingFailB");
        IllegalStateException boom = new IllegalStateException("fetcher exploded");
        schemaCache().put(cn.hutool.crypto.digest.DigestUtil.sha256Hex(sdl),
                failingGraphQL(stubSchema(sdl), boom));
        try {
            engine().execute(Collections.singletonList(ApiContextEntity.builder().sqlText(sdl).build()),
                    queryParams(), NamingStrategyEnum.CAMEL_CASE, true);
            Assert.fail("the engine-level RuntimeException must cross unchanged");
        } catch (IllegalStateException e) {
            Assert.assertSame(boom, e);
        }
    }

    @Test
    public void nonRuntimeExceptionFromExecutionBecomesAnInternalError() throws Exception {
        String sdl = stubSdl("pingFailC");
        // an Error is neither CommonException nor RuntimeException: wrapped as ERROR_INTERNAL_ERROR
        AssertionError boom = new AssertionError("engine bug");
        schemaCache().put(cn.hutool.crypto.digest.DigestUtil.sha256Hex(sdl),
                failingGraphQL(stubSchema(sdl), boom));
        try {
            engine().execute(Collections.singletonList(ApiContextEntity.builder().sqlText(sdl).build()),
                    queryParams(), NamingStrategyEnum.CAMEL_CASE, true);
            Assert.fail("non-runtime failures must surface as CommonException");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INTERNAL_ERROR, e.getCode());
            Assert.assertSame(boom, e.getCause());
        }
    }

    @Test
    public void schemaCacheEvictsTheLeastRecentlyUsedEntry() throws Exception {
        Map<String, graphql.GraphQL> cache = schemaCache();
        graphql.GraphQL shared = graphql.GraphQL.newGraphQL(stubSchema(stubSdl("lruShared"))).build();
        for (int i = 0; i < 129; i++) {
            cache.put("lru-seed-" + i, shared);
        }
        Assert.assertTrue("seeding alone must not exceed the cap", cache.size() <= 128);
        Assert.assertFalse("the eldest seed entry must have been evicted", cache.containsKey("lru-seed-0"));

        // one more real build through the engine keeps the cache within the bound
        Map<String, Object> pong = executeWith(stubSdl("lruFresh"), "{ lruFresh }", null);
        Assert.assertNull(pong.get("errors"));
        Assert.assertTrue("the cache must stay at or below 128 entries, saw " + cache.size(),
                cache.size() <= 128);
    }

    @Test
    public void getOrBuildGraphQLSecondLockCheckReusesTheCachedInstance() throws Exception {
        String sdl = stubSdl("dclPing");
        String digest = cn.hutool.crypto.digest.DigestUtil.sha256Hex(sdl);
        Map<String, graphql.GraphQL> cache = schemaCache();
        cache.remove(digest);
        graphql.GraphQL cached = graphql.GraphQL.newGraphQL(stubSchema(sdl)).build();

        Field lockField = GraphqlExecutorService.class.getDeclaredField("SCHEMA_ASSEMBLY_LOCK");
        lockField.setAccessible(true);
        Object lock = lockField.get(null);
        Method build = GraphqlExecutorService.class.getDeclaredMethod("getOrBuildGraphQL", String.class);
        build.setAccessible(true);

        java.util.concurrent.atomic.AtomicReference<Object> built = new java.util.concurrent.atomic.AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                built.set(build.invoke(null, sdl));
            } catch (Throwable t) {
                built.set(t);
            }
        }, "graphql-dcl-worker");
        // hold the assembly lock: the worker passes the cache lookup (miss) and parks on the monitor
        synchronized (lock) {
            worker.start();
            long deadline = System.currentTimeMillis() + 5000L;
            while (worker.getState() != Thread.State.BLOCKED && System.currentTimeMillis() < deadline) {
                Thread.sleep(10L);
            }
            Assert.assertEquals("worker must be parked on the assembly lock",
                    Thread.State.BLOCKED, worker.getState());
            cache.put(digest, cached); // another thread assembled it while we held the lock
        }
        worker.join(5000L);
        Assert.assertSame("the second lock check must return the cached instance",
                cached, built.get());
    }
}
