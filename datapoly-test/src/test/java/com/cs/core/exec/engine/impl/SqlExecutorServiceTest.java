// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine.impl;

import com.cs.common.enums.NamingStrategyEnum;
import com.cs.common.enums.ProductTypeEnum;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.persistence.entity.ApiContextEntity;
import com.cs.testing.fixtures.H2Fixtures;
import com.cs.testing.fixtures.H2TestDatabase;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.*;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.*;

/**
 * SQL engine over an in-memory H2 database (MySQL mode): dynamic tag rendering, #{}
 * binding, result filtering (only Collection results are returned), pagination via the
 * apiPageNum/apiPageSize convention, per-request transaction commit/rollback, the
 * ${} dollar guard and the checked/unchecked exception translation of the outer catch.
 */
public class SqlExecutorServiceTest {

    private HikariDataSource dataSource;
    private SqlExecutorService engine;

    @Before
    public void setUp() throws Exception {
        dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(H2TestDatabase.scratchDb("sqlEngineDb"));
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        H2Fixtures.t_user(dataSource);
        engine = new SqlExecutorService(dataSource, ProductTypeEnum.MYSQL);
    }

    @After
    public void tearDown() {
        if (null != dataSource) {
            dataSource.close();
        }
    }

    private static ApiContextEntity sql(String text) {
        return new ApiContextEntity(text);
    }

    private static final String SET_AUTO_COMMIT = "setAutoCommit";
    private static final String COMMIT = "commit";
    private static final String ROLLBACK = "rollback";

    /**
     * Pool double whose connections count every transaction call made on them. The engine decides per product
     * whether a connection may be put into a transaction at all, and that decision is invisible in a plain
     * "the query worked" assertion: a skipped and an executed commit both leave a SELECT working.
     */
    private HikariDataSource transactionCountingPool(final Map<String, Integer> transactionCalls) {
        return new HikariDataSource() {
            @Override
            public Connection getConnection() throws SQLException {
                final Connection real = dataSource.getConnection();
                return (Connection) Proxy.newProxyInstance(SqlExecutorServiceTest.class.getClassLoader(),
                        new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                            String name = method.getName();
                            if (SET_AUTO_COMMIT.equals(name) || COMMIT.equals(name) || ROLLBACK.equals(name)) {
                                transactionCalls.merge(name, 1, Integer::sum);
                            }
                            try {
                                return method.invoke(real, args);
                            } catch (InvocationTargetException e) {
                                throw e.getCause();
                            }
                        });
            }
        };
    }

    /** Engine over the counting pool; every call is recorded into {@code transactionCalls}. */
    private SqlExecutorService countingEngine(ProductTypeEnum productType, Map<String, Integer> transactionCalls) {
        return new SqlExecutorService(transactionCountingPool(transactionCalls), productType);
    }

    private int count() throws SQLException {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM t_user")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    @Test
    public void selectReturnsListOfRowMaps() {
        List<Object> results = engine.execute(
                Collections.singletonList(sql("SELECT name FROM t_user WHERE id = #{id} ORDER BY id")),
                Collections.singletonMap("id", 2L), NamingStrategyEnum.CAMEL_CASE, true);
        Assert.assertEquals(1, results.size());
        List<?> rows = (List<?>) results.get(0);
        Assert.assertEquals(1, rows.size());
        Assert.assertEquals("bob", ((Map<?, ?>) rows.get(0)).get("name"));
    }

    @Test
    public void dynamicTagsRenderConditionally() {
        Map<String, Object> params = new HashMap<>();
        params.put("minAge", 40);
        List<Object> results = engine.execute(
                Collections.singletonList(sql(
                        "SELECT name FROM t_user <where><if test=\"minAge != null\"> age &gt;= #{minAge}</if></where> ORDER BY id")),
                params, NamingStrategyEnum.NONE, true);
        List<?> rows = (List<?>) results.get(0);
        Assert.assertEquals(1, rows.size());
        Assert.assertEquals("bob", ((Map<?, ?>) rows.get(0)).get("name"));
    }

    @Test
    public void dynamicTagBranchOmittedWhenParamMissing() {
        Map<String, Object> params = new HashMap<>();
        List<Object> results = engine.execute(
                Collections.singletonList(sql(
                        "SELECT name FROM t_user <where><if test=\"minAge != null\"> age &gt;= #{minAge}</if></where> ORDER BY id")),
                params, NamingStrategyEnum.NONE, true);
        Assert.assertEquals(3, ((List<?>) results.get(0)).size());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void onlyCollectionResultsAreCollected() throws SQLException {
        List<Object> results = engine.execute(
                Arrays.asList(
                        sql("SELECT name FROM t_user ORDER BY id"),
                        sql("INSERT INTO t_user(name, age) VALUES ('dave', 9)"),
                        sql("UPDATE t_user SET age = 1 WHERE name = 'alice'")),
                Collections.emptyMap(), NamingStrategyEnum.NONE, true);
        // insert/update return "(n) rows affected" strings: not Collections, so not returned
        Assert.assertEquals(1, results.size());
        Assert.assertEquals(3, ((List<Map<String, Object>>) results.get(0)).size());
        // the update still executed (alice's age changed to 1)
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT age FROM t_user WHERE name = 'alice'")) {
            rs.next();
            Assert.assertEquals(1, rs.getInt(1));
        }
    }

    @Test
    public void paginationFollowsApiPageConvention() {
        Map<String, Object> params = new HashMap<>();
        params.put("apiPageNum", 2);
        params.put("apiPageSize", 2);
        List<Object> results = engine.execute(
                Collections.singletonList(sql("SELECT name FROM t_user ORDER BY id")),
                params, NamingStrategyEnum.NONE, true);
        List<?> rows = (List<?>) results.get(0);
        Assert.assertEquals(1, rows.size());
        Assert.assertEquals("carol", ((Map<?, ?>) rows.get(0)).get("name"));
    }

    @Test
    public void failureRollsBackWholeRequest() {
        try {
            engine.execute(
                    Arrays.asList(
                            sql("INSERT INTO t_user(name, age) VALUES ('ghost', 1)"),
                            sql("SELECT * FROM table_that_does_not_exist")),
                    Collections.emptyMap(), NamingStrategyEnum.NONE, true);
            Assert.fail("second statement must fail");
        } catch (RuntimeException expected) {
            Assert.assertTrue("H2 syntax error expected: " + expected.getMessage(),
                    expected.getMessage().contains("table_that_does_not_exist"));
            // rollback path taken; the first statement's insert must be undone
        }
        try {
            Assert.assertEquals(3, count());
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    public void nonTransactionalProductTypeSkipsCommitRollback() {
        // ODPS declares offTransactional(): neither the happy path nor the failure path may put its
        // connection into a transaction. The H2 pool behind the probe does support transactions, so
        // only the product type can keep these calls from happening.
        Map<String, Integer> transactionCalls = new HashMap<>();
        SqlExecutorService odpsEngine = countingEngine(ProductTypeEnum.ODPS, transactionCalls);

        List<Object> results = odpsEngine.execute(
                Collections.singletonList(sql("SELECT name FROM t_user WHERE id = 1")),
                Collections.emptyMap(), NamingStrategyEnum.NONE, true);
        Assert.assertEquals("alice", ((Map<?, ?>) ((List<?>) results.get(0)).get(0)).get("name"));
        Assert.assertEquals("no transaction call around a successful statement",
                Collections.emptyMap(), transactionCalls);

        try {
            odpsEngine.execute(Collections.singletonList(sql("SELECT * FROM table_that_does_not_exist")),
                    Collections.emptyMap(), NamingStrategyEnum.NONE, true);
            Assert.fail("the failing statement must still fail");
        } catch (RuntimeException expected) {
            // failure surfaced; the rollback of the transactional path must not have been attempted
        }
        Assert.assertEquals("no transaction call around a failing statement either",
                Collections.emptyMap(), transactionCalls);
    }

    @Test
    public void transactionalProductTypeCommitsAndRollsBack() {
        // control group for the test above: the same probe does see the transaction calls on a
        // transactional product type, so the empty map there is not an artefact of the probe
        Map<String, Integer> transactionCalls = new HashMap<>();
        SqlExecutorService mysqlEngine = countingEngine(ProductTypeEnum.MYSQL, transactionCalls);

        mysqlEngine.execute(Collections.singletonList(sql("SELECT name FROM t_user WHERE id = 1")),
                Collections.emptyMap(), NamingStrategyEnum.NONE, true);
        Map<String, Integer> committed = new HashMap<>();
        committed.put(SET_AUTO_COMMIT, 1);
        committed.put(COMMIT, 1);
        Assert.assertEquals("setAutoCommit(false) before, commit after", committed, transactionCalls);

        transactionCalls.clear();
        try {
            mysqlEngine.execute(Arrays.asList(
                            sql("INSERT INTO t_user(name, age) VALUES ('ghost', 1)"),
                            sql("SELECT * FROM table_that_does_not_exist")),
                    Collections.emptyMap(), NamingStrategyEnum.NONE, true);
            Assert.fail("second statement must fail");
        } catch (RuntimeException expected) {
            // failure path
        }
        Map<String, Integer> rolledBack = new HashMap<>();
        rolledBack.put(SET_AUTO_COMMIT, 1);
        rolledBack.put(ROLLBACK, 1);
        Assert.assertEquals("setAutoCommit(false) before, rollback instead of commit", rolledBack, transactionCalls);
        Assert.assertEquals("the rolled-back insert left no row", 3, countedRows());
    }

    private int countedRows() {
        try {
            return count();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    public void dollarSubstitutionForbiddenWhenNotAllowed() {
        try {
            engine.execute(
                    Collections.singletonList(sql("SELECT ${col} FROM t_user")),
                    Collections.singletonMap("col", "name"), NamingStrategyEnum.NONE, false);
            Assert.fail("${} must be rejected when dollar substitution is not allowed");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INTERNAL_ERROR, e.getCode());
        }
    }

    @Test
    public void dollarSubstitutionAllowedRendersLiteral() {
        List<Object> results = engine.execute(
                Collections.singletonList(sql("SELECT name FROM t_user WHERE id = 1 AND name = '${name}'")),
                Collections.singletonMap("name", "alice"), NamingStrategyEnum.NONE, true);
        Assert.assertEquals(1, ((List<?>) results.get(0)).size());
    }

    @Test
    public void checkedExceptionFromConnectionIsWrapped() {
        dataSource.close();
        try {
            engine.execute(Collections.singletonList(sql("SELECT 1")),
                    Collections.emptyMap(), NamingStrategyEnum.NONE, true);
            Assert.fail("closed pool must fail");
        } catch (RuntimeException e) {
            Assert.assertTrue("checked SQLException must be wrapped, got " + e.getClass(),
                    !(e instanceof CommonException));
            Assert.assertNotNull(e.getCause());
        }
    }
}
