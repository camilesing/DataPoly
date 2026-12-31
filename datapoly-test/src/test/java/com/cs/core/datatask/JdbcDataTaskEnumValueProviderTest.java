// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.datatask;

import com.cs.common.datatask.DataTaskEnumFetchRequest;
import com.cs.common.datatask.DataTaskEnumFetchResult;
import com.cs.common.exception.CommonException;
import com.cs.common.enums.ProductTypeEnum;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.driver.DriverLoadService;
import com.cs.persistence.dao.DataSourceDao;
import com.cs.persistence.entity.DataSourceEntity;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.Assert;
import org.junit.Test;

import java.io.File;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

public class JdbcDataTaskEnumValueProviderTest {

    private final JdbcDataTaskEnumValueProvider provider =
            new JdbcDataTaskEnumValueProvider(null, null);

    @Test
    public void extractsTheFirstFromTable() {
        Assert.assertEquals("ads_risk_event_result",
                JdbcDataTaskEnumValueProvider.extractTable(
                        "SELECT *\nFROM ads_risk_event_result\nWHERE dt = '20261110'"));
        Assert.assertEquals("db.schema.t",
                JdbcDataTaskEnumValueProvider.extractTable("select * from db.schema.t where x = 1"));
        Assert.assertEquals("`db`.`t`",
                JdbcDataTaskEnumValueProvider.extractTable("select * from `db`.`t`"));
        Assert.assertEquals("[db].[t]",
                JdbcDataTaskEnumValueProvider.extractTable("select * from [db].[t]"));
    }

    @Test
    public void refusesDerivedAndDynamicTables() {
        Assert.assertNull(JdbcDataTaskEnumValueProvider.extractTable(
                "select * from (select * from inner_t) x"));
        Assert.assertNull(JdbcDataTaskEnumValueProvider.extractTable(
                "select * from ${dynamic_table}"));
        Assert.assertNull(JdbcDataTaskEnumValueProvider.extractTable("select 1"));
    }

    @Test
    public void rendersTheDefaultDistinctStatement() {
        DataTaskEnumFetchRequest request = request("city",
                "select city, dt from ads_risk_event_result where dt = #{dt}");

        Assert.assertEquals("SELECT DISTINCT city FROM ads_risk_event_result LIMIT 32",
                provider.defaultSql(request, false));
        Assert.assertEquals("SELECT DISTINCT city FROM ads_risk_event_result"
                        + " WHERE dt = (SELECT MAX(dt) FROM ads_risk_event_result) LIMIT 32",
                provider.defaultSql(request, true));
    }

    @Test
    public void customSqlWinsOverTheDefault() {
        DataTaskEnumFetchRequest request = request("city", "select 1 from t");
        request.setCustomSql("SELECT DISTINCT city FROM other_t LIMIT 32");

        // validate/fetch use the override; the default renderer is only the fallback
        provider.validate(request);
        Assert.assertEquals("1|other_t", provider.sourceKey(request));
    }

    @Test
    public void sourceKeyIsDatasourcePlusSchemaQualifiedTable() {
        DataTaskEnumFetchRequest request = request("dt",
                "select * from `DB`.`T` where 1 = 1");
        Assert.assertEquals("1|db.t", provider.sourceKey(request));
    }

    @Test
    public void rejectsUnsafeOrUnresolvableCustomSql() {
        DataTaskEnumFetchRequest nonSelect = request("city", "select 1 from t");
        nonSelect.setCustomSql("delete from t");
        expectInvalid(nonSelect, "datatask.enum.config.sql.invalid");

        DataTaskEnumFetchRequest multi = request("city", "select 1 from t");
        multi.setCustomSql("select 1 from t; select 2 from t");
        expectInvalid(multi, "datatask.enum.config.sql.invalid");

        DataTaskEnumFetchRequest placeholder = request("city", "select 1 from t");
        placeholder.setCustomSql("select distinct city from t where dt = #{dt}");
        expectInvalid(placeholder, "datatask.enum.config.sql.invalid");

        DataTaskEnumFetchRequest unresolved = request("city", "select 1 from (select 1) x");
        expectInvalid(unresolved, "datatask.enum.sql.unresolved");
    }

    /**
     * The default statement ends in LIMIT n, which Oracle, SQL Server, DB2 and Sybase reject: such a
     * parameter is refused on save, naming the override that gets it through, instead of saving fine
     * and failing at every refresh as "cannot connect remote".
     */
    @Test
    public void aDialectWithoutLimitIsRefusedOnSaveUnlessOverridden() {
        for (ProductTypeEnum type : JdbcDataTaskEnumValueProvider.NO_LIMIT_CLAUSE) {
            DataTaskEnumFetchRequest request = request("city", "select city from t");
            request.setDatasourceType(type.name());
            expectInvalid(request, "datatask.enum.sql.limit.unsupported");

            // the override is the way out; it is checked as a statement, not against the dialect
            request.setCustomSql("SELECT DISTINCT city FROM t WHERE ROWNUM <= 32");
            provider.validate(request);
        }
        // the lower-case spelling the datasource form shows is understood the same way
        DataTaskEnumFetchRequest spelled = request("city", "select city from t");
        spelled.setDatasourceType("oracle");
        expectInvalid(spelled, "datatask.enum.sql.limit.unsupported");
    }

    @Test
    public void aLimitDialectNeedsNoOverride() {
        for (ProductTypeEnum type : new ProductTypeEnum[]{ProductTypeEnum.MYSQL, ProductTypeEnum.POSTGRESQL,
                ProductTypeEnum.DM, ProductTypeEnum.ODPS}) {
            DataTaskEnumFetchRequest request = request("city", "select city from t");
            request.setDatasourceType(type.name());
            provider.validate(request);
        }
    }

    /**
     * The classification follows the one place the dialects are written down: a type with a page
     * template that is not LIMIT-based has no LIMIT clause, so a new such type fails here until it
     * is classified. Types without a template (ODPS among them) claim nothing and are left alone.
     */
    @Test
    public void theTypesWithoutLimitAreExactlyThoseWhosePageTemplateIsNotLimitBased() {
        for (ProductTypeEnum type : ProductTypeEnum.values()) {
            String paged = type.getPageSql("%s", 1, 1);
            if (!"%s".equals(paged)) {
                Assert.assertEquals(type.name(), paged.contains("LIMIT"),
                        !JdbcDataTaskEnumValueProvider.NO_LIMIT_CLAUSE.contains(type));
            }
        }
    }

    @Test
    public void aDefaultThatCannotRunIsNotReportedAsAConnectivityProblemOnRefresh() {
        RecordingJdbc jdbc = new RecordingJdbc();
        DataTaskEnumFetchRequest request = fetchRequest("select city from t", 5, 120);
        request.setDatasourceType(ProductTypeEnum.ORACLE.name());

        com.cs.manager.EnglishMessages.run(() -> {
            try {
                providerFor(datasource(ProductTypeEnum.ORACLE), jdbc.pool, null).fetch(request);
                Assert.fail("expected CommonException");
            } catch (CommonException e) {
                Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
                Assert.assertEquals("datasource type oracle has no LIMIT clause, so the default statement"
                        + " cannot fetch the values of this parameter; configure distinct_sql_city", e.getMessage());
            }
        });
        // nothing is opened: the statement was never renderable
        Assert.assertTrue(openedWith.isEmpty());
        Assert.assertTrue(jdbc.calls.isEmpty());
    }

    // ------------------------------------------------------ fetch over a recording pool

    /**
     * The pool the provider borrows from, handing out scripted JDBC doubles: every call is recorded
     * in order, so the test can see what was opened and whether it was released again.
     */
    private static class RecordingJdbc {
        final List<String> calls = new ArrayList<>();
        final List<String> executed = new ArrayList<>();
        /** First-column values the result set yields, in order. */
        String[] column = {"a", "b", null, "a", "c"};
        /** When set, the driver rejects the call. */
        SQLException timeoutFailure;
        SQLException maxRowsFailure;
        SQLException executeFailure;
        int nextCalls;
        int readCount;

        final HikariDataSource pool = new HikariDataSource() {
            @Override
            public Connection getConnection() {
                calls.add("pool.getConnection");
                return connection();
            }
        };

        private Connection connection() {
            return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Connection.class},
                    (p, m, a) -> {
                        String name = m.getName();
                        if ("createStatement".equals(name)) {
                            calls.add("conn.createStatement");
                            return statement();
                        }
                        if ("close".equals(name)) {
                            calls.add("conn.close");
                            return null;
                        }
                        return scalarDefault(m.getReturnType());
                    });
        }

        private Statement statement() {
            return (Statement) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Statement.class},
                    (p, m, a) -> {
                        String name = m.getName();
                        if ("setQueryTimeout".equals(name)) {
                            calls.add("stmt.setQueryTimeout(" + a[0] + ")");
                            if (null != timeoutFailure) {
                                throw timeoutFailure;
                            }
                            return null;
                        }
                        if ("setMaxRows".equals(name)) {
                            calls.add("stmt.setMaxRows(" + a[0] + ")");
                            if (null != maxRowsFailure) {
                                throw maxRowsFailure;
                            }
                            return null;
                        }
                        if ("executeQuery".equals(name)) {
                            executed.add(String.valueOf(a[0]));
                            calls.add("stmt.executeQuery");
                            if (null != executeFailure) {
                                throw executeFailure;
                            }
                            return resultSet();
                        }
                        if ("close".equals(name)) {
                            calls.add("stmt.close");
                            return null;
                        }
                        return scalarDefault(m.getReturnType());
                    });
        }

        private ResultSet resultSet() {
            return (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{ResultSet.class},
                    (p, m, a) -> {
                        String name = m.getName();
                        if ("next".equals(name)) {
                            nextCalls++;
                            boolean hasNext = nextCalls <= column.length;
                            calls.add("rs.next");
                            return hasNext;
                        }
                        if ("getString".equals(name)) {
                            readCount++;
                            calls.add("rs.getString");
                            return column[nextCalls - 1];
                        }
                        if ("close".equals(name)) {
                            calls.add("rs.close");
                            return null;
                        }
                        return scalarDefault(m.getReturnType());
                    });
        }

        List<String> withoutRowReads() {
            List<String> kept = new ArrayList<>();
            for (String call : calls) {
                if (!call.startsWith("rs.next") && !call.startsWith("rs.getString")) {
                    kept.add(call);
                }
            }
            return kept;
        }
    }

    private static Object scalarDefault(Class<?> type) {
        if (type == boolean.class) {
            return Boolean.FALSE;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        return null;
    }

    private static DataSourceEntity datasource(ProductTypeEnum type) {
        DataSourceEntity entity = new DataSourceEntity();
        entity.setId(9L);
        entity.setType(type);
        entity.setVersion("1.0");
        return entity;
    }

    /** The driver path the provider resolved the datasource to, and opened the pool with. */
    private final List<String> openedWith = new ArrayList<>();

    private JdbcDataTaskEnumValueProvider providerFor(final DataSourceEntity datasource, final HikariDataSource pool,
                                                      final CommonException driverFailure) {
        DataSourceDao dataSourceDao = new DataSourceDao() {
            @Override
            public DataSourceEntity getById(Long id) {
                return null != datasource && Objects.equals(id, datasource.getId()) ? datasource : null;
            }
        };
        DriverLoadService driverLoadService = new DriverLoadService() {
            @Override
            public File getVersionDriverFile(ProductTypeEnum dbTypeEnum, String driverVersion) {
                if (null != driverFailure) {
                    throw driverFailure;
                }
                return new File("h2-driver.jar");
            }
        };
        return new JdbcDataTaskEnumValueProvider(dataSourceDao, driverLoadService) {
            @Override
            protected HikariDataSource openPool(DataSourceEntity ds, String driverPath) {
                openedWith.add(driverPath);
                return pool;
            }
        };
    }

    private static List<String> fileNames(List<String> paths) {
        List<String> names = new ArrayList<>();
        for (String path : paths) {
            names.add(new File(path).getName());
        }
        return names;
    }

    private static DataTaskEnumFetchRequest fetchRequest(String definitionSql, int maxValues, int timeoutSeconds) {
        return DataTaskEnumFetchRequest.builder()
                .datasourceId(9L)
                .paramName("city")
                .definitionSql(definitionSql)
                .maxValues(maxValues)
                .timeoutSeconds(timeoutSeconds)
                .build();
    }

    @Test
    public void fetchBorrowsOneConnectionAndReleasesEverythingItOpened() {
        RecordingJdbc jdbc = new RecordingJdbc();

        DataTaskEnumFetchResult result = providerFor(datasource(ProductTypeEnum.MYSQL), jdbc.pool, null)
                .fetch(fetchRequest("select city from t", 5, 120));

        // distinct non-null values in source order, and the statement the operator will be shown
        Assert.assertEquals(Arrays.asList("a", "b", "c"), result.getValues());
        Assert.assertEquals("SELECT DISTINCT city FROM t LIMIT 5", result.getExecutedSql());
        Assert.assertEquals("the pool is opened on the driver file resolved for the datasource",
                Collections.singletonList("h2-driver.jar"), fileNames(openedWith));
        Assert.assertEquals(Collections.singletonList("SELECT DISTINCT city FROM t LIMIT 5"), jdbc.executed);

        // one connection, one statement: timeout and row cap are set before the query, and everything
        // is closed again in reverse order — this runs for every scheduled refresh of every parameter
        Assert.assertEquals(Arrays.asList(
                "pool.getConnection", "conn.createStatement", "stmt.setQueryTimeout(120)", "stmt.setMaxRows(5)",
                "stmt.executeQuery", "rs.close", "stmt.close", "conn.close"), jdbc.withoutRowReads());
        Assert.assertEquals("the whole column is read", 6, jdbc.nextCalls);
        Assert.assertEquals("nulls are skipped, duplicates collapse", 5, jdbc.readCount);
    }

    @Test
    public void fetchAppliesTheDefaultTimeoutAndRowCap() {
        RecordingJdbc jdbc = new RecordingJdbc();

        providerFor(datasource(ProductTypeEnum.MYSQL), jdbc.pool, null)
                .fetch(fetchRequest("select city from t", 0, 0));

        Assert.assertEquals(Arrays.asList("stmt.setQueryTimeout(120)", "stmt.setMaxRows(32)"),
                jdbc.calls.subList(2, 4));
        Assert.assertEquals("SELECT DISTINCT city FROM t LIMIT 32", jdbc.executed.get(0));
    }

    @Test
    public void fetchStopsReadingOnceTheRowCapIsReached() {
        RecordingJdbc jdbc = new RecordingJdbc();

        DataTaskEnumFetchResult result = providerFor(datasource(ProductTypeEnum.MYSQL), jdbc.pool, null)
                .fetch(fetchRequest("select city from t", 2, 120));

        Assert.assertEquals(Arrays.asList("a", "b"), result.getValues());
        Assert.assertEquals("no row is fetched past the cap", 2, jdbc.nextCalls);
        Assert.assertEquals("SELECT DISTINCT city FROM t LIMIT 2", result.getExecutedSql());
    }

    @Test
    public void fetchAppendsTheLatestPartitionPredicateForMaxCompute() {
        RecordingJdbc jdbc = new RecordingJdbc();

        DataTaskEnumFetchResult result = providerFor(datasource(ProductTypeEnum.ODPS), jdbc.pool, null)
                .fetch(fetchRequest("select city from t", 32, 120));

        Assert.assertEquals("SELECT DISTINCT city FROM t WHERE dt = (SELECT MAX(dt) FROM t) LIMIT 32",
                result.getExecutedSql());
        Assert.assertEquals(Collections.singletonList(result.getExecutedSql()), jdbc.executed);
    }

    @Test
    public void fetchRunsTheCustomOverrideAsWritten() {
        RecordingJdbc jdbc = new RecordingJdbc();
        DataTaskEnumFetchRequest request = fetchRequest("select city from t", 32, 120);
        request.setCustomSql("  SELECT DISTINCT city FROM other_t ORDER BY 1  ");

        DataTaskEnumFetchResult result = providerFor(datasource(ProductTypeEnum.MYSQL), jdbc.pool, null)
                .fetch(request);

        // trimmed, not re-rendered: the cap and the partition predicate belong to the default only
        Assert.assertEquals("SELECT DISTINCT city FROM other_t ORDER BY 1", result.getExecutedSql());
        Assert.assertEquals(Collections.singletonList("SELECT DISTINCT city FROM other_t ORDER BY 1"), jdbc.executed);
    }

    @Test
    public void aDriverIgnoringTimeoutAndRowCapStillGetsItsQuery() {
        RecordingJdbc jdbc = new RecordingJdbc();
        jdbc.timeoutFailure = new SQLException("timeout unsupported");
        jdbc.maxRowsFailure = new SQLException("max rows unsupported");

        DataTaskEnumFetchResult result = providerFor(datasource(ProductTypeEnum.MYSQL), jdbc.pool, null)
                .fetch(fetchRequest("select city from t", 5, 120));

        // neither is essential: the statement is bounded in the SQL itself, and the loop stops at the cap
        Assert.assertEquals(Arrays.asList("a", "b", "c"), result.getValues());
        Assert.assertEquals(Arrays.asList("rs.close", "stmt.close", "conn.close"),
                jdbc.calls.subList(jdbc.calls.size() - 3, jdbc.calls.size()));
    }

    @Test
    public void aFailingQueryIsReportedAsAConnectivityProblemAndStillReleasesTheConnection() {
        RecordingJdbc jdbc = new RecordingJdbc();
        jdbc.executeFailure = new SQLException("connection reset");

        com.cs.manager.EnglishMessages.run(() -> {
            try {
                providerFor(datasource(ProductTypeEnum.MYSQL), jdbc.pool, null)
                        .fetch(fetchRequest("select city from t", 5, 120));
                Assert.fail("expected CommonException");
            } catch (CommonException e) {
                Assert.assertEquals(ResponseErrorCode.ERROR_CANNOT_CONNECT_REMOTE, e.getCode());
                // the driver's reason travels inside the message, where the operator sees it
                Assert.assertEquals("failed to fetch enum values: connection reset", e.getMessage());
            }
        });
        // no result set was ever opened; statement and connection are closed all the same
        Assert.assertEquals(Arrays.asList("stmt.executeQuery", "stmt.close", "conn.close"),
                jdbc.withoutRowReads().subList(4, 7));
    }

    @Test
    public void anOverlongDriverMessageIsAbbreviated() {
        RecordingJdbc jdbc = new RecordingJdbc();
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 400; i++) {
            text.append("0123456789");
        }
        jdbc.executeFailure = new SQLException(text.toString());

        try {
            providerFor(datasource(ProductTypeEnum.MYSQL), jdbc.pool, null)
                    .fetch(fetchRequest("select city from t", 5, 120));
            Assert.fail("expected CommonException");
        } catch (CommonException e) {
            // the reason lands in an API response and a WARN line: bounded, not the whole driver dump
            Assert.assertTrue("message length " + e.getMessage().length(), e.getMessage().length() < 560);
        }
    }

    @Test
    public void aMissingDatasourceIsReportedBeforeAnyPoolIsOpened() {
        RecordingJdbc jdbc = new RecordingJdbc();

        try {
            providerFor(null, jdbc.pool, null).fetch(fetchRequest("select city from t", 5, 120));
            Assert.fail("expected CommonException");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, e.getCode());
        }
        Assert.assertTrue("no datasource, no pool", openedWith.isEmpty());
        Assert.assertTrue(jdbc.calls.isEmpty());
    }

    @Test
    public void anUnresolvableDriverIsNotDisguisedAsAConnectivityProblem() {
        RecordingJdbc jdbc = new RecordingJdbc();
        CommonException driverFailure = new CommonException(
                ResponseErrorCode.ERROR_INVALID_ARGUMENT, "driver.missing");

        try {
            providerFor(datasource(ProductTypeEnum.MYSQL), jdbc.pool, driverFailure)
                    .fetch(fetchRequest("select city from t", 5, 120));
            Assert.fail("expected CommonException");
        } catch (CommonException e) {
            Assert.assertSame("the driver problem keeps its own code", driverFailure, e);
        }
        Assert.assertTrue(jdbc.calls.isEmpty());
    }

    private static DataTaskEnumFetchRequest request(String paramName, String definitionSql) {
        return DataTaskEnumFetchRequest.builder()
                .datasourceId(1L)
                .paramName(paramName)
                .definitionSql(definitionSql)
                .maxValues(32)
                .timeoutSeconds(120)
                .build();
    }

    private void expectInvalid(DataTaskEnumFetchRequest request, String messageKey) {
        try {
            provider.validate(request);
            Assert.fail("expected invalid enum fetch request");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            Assert.assertTrue("message should carry the i18n key, was: " + e.getMessage(),
                    e.getMessage().contains(messageKey));
        }
    }
}