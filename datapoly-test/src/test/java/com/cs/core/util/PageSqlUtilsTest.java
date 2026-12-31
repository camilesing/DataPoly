// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.util;

import com.cs.common.enums.ProductTypeEnum;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class PageSqlUtilsTest {

    /**
     * Builds a connection whose prepareStatement(sqlDialect) yields a result set with
     * the given mode value on column 2 (or no row / prepare failure).
     */
    private Connection buildObConnection(String modeValue, boolean hasNext, boolean failPrepare,
                                         List<String> preparedSql) {
        ResultSet resultSet = (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{ResultSet.class},
                (p, method, args) -> {
                    switch (method.getName()) {
                        case "next":
                            return hasNext;
                        case "getString":
                            return modeValue;
                        case "hashCode":
                            return System.identityHashCode(p);
                        case "equals":
                            return p == args[0];
                        default:
                            return null;
                    }
                });
        PreparedStatement statement = (PreparedStatement) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{PreparedStatement.class},
                (p, method, args) -> {
                    switch (method.getName()) {
                        case "executeQuery":
                            return resultSet;
                        case "hashCode":
                            return System.identityHashCode(p);
                        case "equals":
                            return p == args[0];
                        default:
                            return null;
                    }
                });
        return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{Connection.class},
                (p, method, args) -> {
                    switch (method.getName()) {
                        case "prepareStatement":
                            if (failPrepare) {
                                throw new SQLException("prepare failed");
                            }
                            preparedSql.add((String) args[0]);
                            return statement;
                        case "hashCode":
                            return System.identityHashCode(p);
                        case "equals":
                            return p == args[0];
                        default:
                            return null;
                    }
                });
    }

    @Test
    public void testNonOceanBaseDelegatesToProductType() {
        assertEquals("SELECT 1 LIMIT ? OFFSET ? ",
                PageSqlUtils.getPageSql(ProductTypeEnum.MYSQL, null, "SELECT 1", 2, 10));
    }

    @Test
    public void testOceanBaseMysqlModeUsesMysqlPaging() {
        List<String> preparedSql = new ArrayList<>();
        Connection conn = buildObConnection("MySQL", true, false, preparedSql);
        assertEquals("SELECT 1 LIMIT ? OFFSET ? ",
                PageSqlUtils.getPageSql(ProductTypeEnum.OCEANBASE, conn, "SELECT 1", 2, 10));
        assertEquals(PageSqlUtils.sqlDialect, preparedSql.get(0));
    }

    @Test
    public void testOceanBaseOracleModeUsesOraclePaging() {
        Connection conn = buildObConnection("Oracle", true, false, new ArrayList<String>());
        String pageSql = PageSqlUtils.getPageSql(ProductTypeEnum.OCEANBASE, conn, "SELECT 1", 2, 10);
        assertTrue(pageSql.contains("ROWNUM"));

        // the SQL and the bound values come from the same dialect: ROWNUM takes the upper bound first
        ProductTypeEnum dialect = PageSqlUtils.pagingDialect(ProductTypeEnum.OCEANBASE, conn);
        assertEquals(ProductTypeEnum.ORACLE, dialect);
        List<Object> parameters = new ArrayList<>();
        dialect.getPageConsumer().accept(2, 10, parameters);
        assertEquals(Arrays.asList(20, 10), parameters);

        Connection mysqlMode = buildObConnection("MySQL", true, false, new ArrayList<String>());
        assertEquals(ProductTypeEnum.OCEANBASE, PageSqlUtils.pagingDialect(ProductTypeEnum.OCEANBASE, mysqlMode));
        List<Object> limitParameters = new ArrayList<>();
        ProductTypeEnum.OCEANBASE.getPageConsumer().accept(2, 10, limitParameters);
        assertEquals(Arrays.asList(10, 10), limitParameters);

        // any other type is its own dialect
        assertEquals(ProductTypeEnum.MYSQL, PageSqlUtils.pagingDialect(ProductTypeEnum.MYSQL, mysqlMode));
    }

    /**
     * The mode is fixed for the life of a tenant, so it is asked for once per JDBC URL. Every paged
     * statement used to run the probe query first — one round trip to the business database per request.
     * A failed probe is not kept, and a connection whose URL cannot be read is probed as before.
     */
    @Test
    public void testOceanBaseModeIsAskedForOncePerJdbcUrl() throws Exception {
        String url = "jdbc:oceanbase://tenant-once-per-url.example:2881/app";
        List<String> probed = new ArrayList<String>();
        Connection first = withUrl(url, buildObConnection("Oracle", true, false, probed));
        Connection sameUrlLater = withUrl(url, buildObConnection("MySQL", true, false, probed));

        assertFalse(PageSqlUtils.isInMysqlMode(first));
        assertEquals(1, probed.size());
        assertFalse("the second connection of the URL answers what the first learned, without a probe",
                PageSqlUtils.isInMysqlMode(sameUrlLater));
        assertEquals(1, probed.size());

        List<String> anonymous = new ArrayList<String>();
        PageSqlUtils.isInMysqlMode(buildObConnection("MySQL", true, false, anonymous));
        PageSqlUtils.isInMysqlMode(buildObConnection("MySQL", true, false, anonymous));
        assertEquals("a connection without a readable URL is probed every time", 2, anonymous.size());

        List<String> failed = new ArrayList<String>();
        assertTrue("a failed probe keeps the MySQL guess", PageSqlUtils.isInMysqlMode(
                withUrl(url + "#failing", buildObConnection("Oracle", true, true, failed))));
        // the guess is not remembered: the next connection of that URL is probed and answers what the server says
        assertFalse(PageSqlUtils.isInMysqlMode(
                withUrl(url + "#failing", buildObConnection("Oracle", true, false, failed))));
        assertEquals(1, failed.size());
    }

    /** The connection, answering its JDBC URL through the metadata like a real driver does. */
    private static Connection withUrl(String url, Connection delegate) {
        return (Connection) Proxy.newProxyInstance(PageSqlUtilsTest.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (p, method, args) -> {
                    if ("getMetaData".equals(method.getName())) {
                        return Proxy.newProxyInstance(PageSqlUtilsTest.class.getClassLoader(),
                                new Class<?>[]{DatabaseMetaData.class},
                                (mp, m, a) -> "getURL".equals(m.getName()) ? url : null);
                    }
                    try {
                        return method.invoke(delegate, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        // the delegate's own exception (a SQLException from a failing prepare) must surface as is
                        throw e.getCause();
                    }
                });
    }

    @Test
    public void testOceanBaseNullModeValueRejected() {
        Connection conn = buildObConnection(null, true, false, new ArrayList<String>());
        try {
            PageSqlUtils.isInMysqlMode(conn);
            fail("null mode value must be rejected");
        } catch (RuntimeException expected) {
            assertTrue(expected.getMessage().contains("return null value"));
        }
    }

    @Test
    public void testOceanBaseNoResultRejected() {
        Connection conn = buildObConnection("MySQL", false, false, new ArrayList<String>());
        try {
            PageSqlUtils.isInMysqlMode(conn);
            fail("empty mode result must be rejected");
        } catch (RuntimeException expected) {
            assertTrue(expected.getMessage().contains("no result"));
        }
    }

    @Test
    public void testSqlFailureFallsBackToMysqlModeGuess() {
        Connection conn = buildObConnection("MySQL", true, true, new ArrayList<String>());
        assertTrue(PageSqlUtils.isInMysqlMode(conn));
    }
}
