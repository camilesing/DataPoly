// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import com.cs.common.enums.NamingStrategyEnum;
import com.cs.common.enums.ProductTypeEnum;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.persistence.MetaStoreDatabase;
import com.cs.testing.fixtures.H2TestDatabase;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.After;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.*;

/**
 * db.call, the stored-procedure entry of the db module: the OUT declarations' validation, the IN
 * placeholder count (quotes, comments and declared OUT positions taken into account), a function call with
 * its result set on H2, and — behind Docker, skipped without it — a real procedure with an IN and an OUT
 * parameter on the MySQL the product ships for.
 */
public class DbCallTest {

    private HikariDataSource dataSource;
    private Map<String, Object> params;
    private DbVarModule db;

    @Before
    public void setUp() throws Exception {
        dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(H2TestDatabase.scratchDb("dbCallDb"));
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("DROP ALIAS IF EXISTS DP_DOUBLE");
            statement.execute("CREATE ALIAS DP_DOUBLE FOR \"com.cs.core.exec.module.DbCallTest.doubleIt\"");
        }
        params = new HashMap<>();
        db = new DbVarModule(dataSource, ProductTypeEnum.MYSQL, params, NamingStrategyEnum.CAMEL_CASE, false, true);
    }

    @After
    public void tearDown() {
        if (null != dataSource) {
            dataSource.close();
        }
    }

    /** The H2 alias behind the IN test: doubles its argument. */
    public static int doubleIt(int n) {
        return n * 2;
    }

    @Test
    public void outDeclarationsAreValidatedByTypesConstantName() {
        Assert.assertTrue(DbVarModule.outParametersOf(null).isEmpty());
        Assert.assertTrue(DbVarModule.outParametersOf(Collections.emptyMap()).isEmpty());
        Map<String, Object> options = new HashMap<>();
        options.put("registerOut", Arrays.asList(
                mapOf("index", 2, "sqlType", "INTEGER"),
                mapOf("index", 3, "sqlType", "decimal")));
        Map<Integer, Integer> out = DbVarModule.outParametersOf(options);
        Assert.assertEquals(java.sql.Types.INTEGER, out.get(2).intValue());
        Assert.assertEquals("case-insensitive constant name", java.sql.Types.DECIMAL, out.get(3).intValue());
        // VARCHAR when left out
        options.put("registerOut", Collections.singletonList(mapOf("index", 1)));
        Assert.assertEquals(java.sql.Types.VARCHAR, DbVarModule.outParametersOf(options).get(1).intValue());
        // refusals: an unknown option, a type that is not a Types constant, an index under 1, a shape that is not a list of maps
        List<Map<String, Object>> bad = new ArrayList<>();
        bad.add(Collections.singletonMap("isolation", 1));
        bad.add(Collections.singletonMap("registerOut", "x"));
        bad.add(Collections.singletonMap("registerOut", Collections.singletonList("x")));
        bad.add(Collections.singletonMap("registerOut", Collections.singletonList(mapOf("index", 0))));
        bad.add(Collections.singletonMap("registerOut", Collections.singletonList(mapOf("index", "two"))));
        bad.add(Collections.singletonMap("registerOut", Collections.singletonList(mapOf("index", 1, "sqlType", "STRING"))));
        for (Map<String, Object> refused : bad) {
            try {
                DbVarModule.outParametersOf(refused);
                Assert.fail("must be refused: " + refused);
            } catch (CommonException e) {
                Assert.assertEquals(refused.toString(), ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            }
        }
    }

    /** The first column of the first row of a call's first result set, as a number. */
    @SuppressWarnings("unchecked")
    private static int firstScalar(Map<String, Object> answer) {
        List<Map<String, Object>> rows = ((List<List<Map<String, Object>>>) answer.get("results")).get(0);
        return ((Number) rows.get(0).values().iterator().next()).intValue();
    }

    private static Map<String, Object> mapOf(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], pairs[i + 1]);
        }
        return map;
    }

    @Test
    public void aFunctionCallAnswersItsResultAndUpdateCounts() throws Exception {
        params.put("n", 21);
        Map<String, Object> answer = db.call("CALL DP_DOUBLE(#{n})");
        Assert.assertEquals("no OUT: empty", Collections.emptyMap(), answer.get("out"));
        // H2 answers a scalar function as a result set of one row and one column
        List<List<Map<String, Object>>> results = (List<List<Map<String, Object>>>) answer.get("results");
        Assert.assertEquals(1, results.size());
        Assert.assertEquals(1, results.get(0).size());
        Assert.assertEquals(42, ((Number) results.get(0).get(0).values().iterator().next()).intValue());
        List<Integer> counts = (List<Integer>) answer.get("updateCounts");
        Assert.assertEquals(Collections.singletonList(-1), counts);
        // bindings on top of the request parameters
        Map<String, Object> bindings = new HashMap<>();
        bindings.put("n", 5);
        results = (List<List<Map<String, Object>>>) db.call("CALL DP_DOUBLE(#{n})", bindings).get("results");
        Assert.assertEquals(10, ((Number) results.get(0).get(0).values().iterator().next()).intValue());
        Assert.assertEquals("the binding never lands in the request", 21, params.get("n"));
    }

    @Test
    public void placeholdersSkipQuotesOnly() {
        Assert.assertEquals("the ? in quotes is text", Arrays.asList(0, 8), DbVarModule.inText("? 'a?b' ?"));
        Assert.assertEquals(Collections.singletonList(0), DbVarModule.inText("?'?'"));
        Assert.assertTrue(DbVarModule.inText("'it''s ?'").isEmpty());
        Assert.assertEquals(Arrays.asList(0, 1), DbVarModule.inText("??"));
        Assert.assertEquals(Collections.singletonList(6), DbVarModule.inText("\"a?b\" ?"));
        Assert.assertTrue(DbVarModule.inText("").isEmpty());
        // a ? in a comment counts, as the drivers count it
        Assert.assertEquals(Arrays.asList(0, 5), DbVarModule.inText("? /* ? */"));
        Assert.assertEquals(Arrays.asList(0, 14), DbVarModule.inText("? -- trailing ?"));
    }

    @Test
    public void theInPlaceholderCountAccountsForQuotesAndDeclaredOutPositions() throws Exception {
        // a ? inside quotes is text, not a placeholder: the template leaves it, the driver would not bind it
        params.put("n", 1);
        com.cs.template.SqlMeta meta = new com.cs.template.XmlSqlTemplate("CALL DP_DOUBLE(#{n}) /* 'x?y' */").process(params, true);
        Assert.assertEquals("the template leaves a quoted ? alone", "CALL DP_DOUBLE(?) /* 'x?y' */", meta.getSql());
        Map<String, Object> answer = db.call("CALL DP_DOUBLE(#{n}) /* 'x?y' */");
        Assert.assertEquals(2, firstScalar(answer));
        // a declared OUT position is not bound: the count of IN placeholders drops by it
        // a declared OUT position is not bound: the count of IN placeholders drops by it
        Map<String, Object> options = new HashMap<>();
        options.put("registerOut", Collections.singletonList(mapOf("index", 1, "sqlType", "INTEGER")));
        try {
            // DP_DOUBLE's one ? declared OUT leaves no IN placeholder for the one bound value
            db.call("CALL DP_DOUBLE(#{n})", null, options);
            Assert.fail("a bound value with no IN placeholder must be refused");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void aMissingProcedureSurfacesAsTheDriversFailure() {
        try {
            db.call("CALL DP_NO_SUCH(1)");
            Assert.fail("a procedure that does not exist must fail");
        } catch (org.springframework.dao.DataAccessException expected) {
            // the translated failure of the driver
        }
    }

    /** A real procedure with an IN and an OUT parameter on MySQL 8.0, the engine the product ships for. */
    @Test
    public void aMySqlProcedureRoundTripsAnInOutParameter() throws Exception {
        Assume.assumeTrue("Docker is not available on this machine: the MySQL round trip is skipped",
                MetaStoreDatabase.dockerAvailable());
        org.testcontainers.containers.JdbcDatabaseContainer<?> mysql = MetaStoreDatabase.mysql();
        String database = "db_call_" + System.nanoTime();
        try (Connection root = java.sql.DriverManager.getConnection(mysql.getJdbcUrl(), MetaStoreDatabase.MYSQL_ROOT_USER,
                mysql.getPassword()); Statement statement = root.createStatement()) {
            statement.execute("CREATE DATABASE " + database);
        }
        String url = mysql.getJdbcUrl().replace("/metastore", "/" + database);
        HikariDataSource procedureSource = new HikariDataSource();
        procedureSource.setJdbcUrl(url);
        procedureSource.setUsername(MetaStoreDatabase.MYSQL_ROOT_USER);
        procedureSource.setPassword(mysql.getPassword());
        try (Connection connection = procedureSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("DROP PROCEDURE IF EXISTS DP_DOUBLE");
            statement.execute("CREATE PROCEDURE DP_DOUBLE(IN n INT, OUT doubled INT) BEGIN SET doubled = n * 2; END");
        }
        try {
            DbVarModule mysqlDb = new DbVarModule(procedureSource, ProductTypeEnum.MYSQL, new HashMap<>(),
                    NamingStrategyEnum.CAMEL_CASE, false, true);
            Map<String, Object> bindings = new HashMap<>();
            bindings.put("n", 21);
            Map<String, Object> options = new HashMap<>();
            options.put("registerOut", Collections.singletonList(mapOf("index", 2, "sqlType", "INTEGER")));
            Map<String, Object> answer = mysqlDb.call("{call DP_DOUBLE(#{n}, ?)}", bindings, options);
            Map<Object, Object> out = (Map<Object, Object>) answer.get("out");
            Assert.assertEquals("the OUT parameter by its position", 42, ((Number) out.get(2)).intValue());
            Assert.assertTrue(((List<?>) answer.get("results")).isEmpty());
            Assert.assertEquals("a procedure without a result set: its update count",
                    Collections.singletonList(0), answer.get("updateCounts"));
            // the debug record carries the statement and the IN value, never the OUT
            com.cs.core.exec.logger.DebugExecuteLogger.init();
            try {
                mysqlDb.call("{call DP_DOUBLE(#{n}, ?)}", bindings, options);
                // the record carries the statement as the driver saw it (the template's #{} resolved) and the IN value
                String text = com.cs.core.exec.logger.DebugExecuteLogger.get().get(0).getDisplayText();
                Assert.assertTrue(text, text.contains("{call DP_DOUBLE(?, ?)}") && text.contains("21(Integer)"));
            } finally {
                com.cs.core.exec.logger.DebugExecuteLogger.clear();
            }
        } finally {
            procedureSource.close();
            try (Connection root = java.sql.DriverManager.getConnection(mysql.getJdbcUrl(), MetaStoreDatabase.MYSQL_ROOT_USER,
                    mysql.getPassword())) {
                try (Statement statement = root.createStatement()) {
                    statement.execute("DROP DATABASE IF EXISTS " + database);
                }
            }
        }
    }
}
