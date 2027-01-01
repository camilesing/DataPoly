// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import com.cs.common.enums.*;
import com.cs.common.exception.*;
import com.cs.common.service.VarModuleInterface;
import com.cs.core.exec.annotation.*;
import com.cs.core.exec.annotation.Module;
import com.cs.core.exec.logger.DebugExecuteLogger;
import com.cs.core.util.*;
import com.cs.template.*;
import groovy.lang.Closure;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.*;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.math.BigInteger;
import java.sql.*;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Module(DbVarModule.VAR_NAME)
public class DbVarModule implements VarModuleInterface {

    protected static final String VAR_NAME = "db";

    private DataSource dataSource;
    private JdbcTemplate jdbcTemplate;
    private ProductTypeEnum productType;
    private Map<String, Object> params;
    private Function<String, String> converter;
    private boolean printSqlLog;
    private boolean dollarSubstitutionAllowed;
    /** Runs {@link #batchUpdate(String, List)} in one transaction; joins a script transaction open on the thread. */
    private TransactionTemplate batchTransaction;

    public DbVarModule(DataSource dataSource, ProductTypeEnum productType, Map<String, Object> params,
                       NamingStrategyEnum strategy, boolean printSqlLog) {
        this(dataSource, productType, params, strategy, printSqlLog, true);
    }

    public DbVarModule(DataSource dataSource, ProductTypeEnum productType, Map<String, Object> params,
                       NamingStrategyEnum strategy, boolean printSqlLog, boolean dollarSubstitutionAllowed) {
        this.dataSource = dataSource;
        this.jdbcTemplate = new JdbcTemplate(dataSource);
        this.productType = productType;
        this.params = params;
        this.converter = Optional.ofNullable(strategy).orElse(NamingStrategyEnum.NONE).getFunction();
        this.printSqlLog = printSqlLog;
        this.dollarSubstitutionAllowed = dollarSubstitutionAllowed;
        this.batchTransaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    @Override
    public String getVarModuleName() {
        return VAR_NAME;
    }

    private SqlMeta processTemplate(XmlSqlTemplate template, Map<String, Object> bound) {
        try {
            return template.process(bound, dollarSubstitutionAllowed);
        } catch (DollarSubstitutionException e) {
            log.warn("Blocked script db SQL template with dollar substitution: {}", e.getMessage());
            throw new CommonException(ResponseErrorCode.ERROR_INTERNAL_ERROR, "api.sql.dollar.forbidden");
        }
    }

    /**
     * The parameters one call binds its {@code #{}} names against: the request parameters with the given bindings on
     * top. A copy, so a loop passes its computed values without {@code req.setParam} and the request itself — what
     * the other calls and the {@code req} module see — is never changed. The request map itself when nothing is given.
     */
    private Map<String, Object> bound(Map<String, Object> bindings) {
        if (null == bindings || bindings.isEmpty()) {
            return params;
        }
        Map<String, Object> merged = null == params ? new HashMap<>() : new HashMap<>(params);
        merged.putAll(bindings);
        return merged;
    }

    private Map<String, Object> build(Map<String, Object> row) {
        return Optional.ofNullable(row).map(r -> ConvertUtils.to(r, converter)).orElse(null);
    }

    private List<Map<String, Object>> build(List<Map<String, Object>> rows) {
        return rows.stream().map(this::build).collect(Collectors.toList());
    }

    @Comment("comment.db.selectAll")
    public List<Map<String, Object>> selectAll(@Comment("comment.param.sqlOrXml") String sqlOrXml) throws SQLException {
        return selectAll(sqlOrXml, null);
    }

    /** Same, with {@code #{}} names resolved from the bindings first and the request parameters second. */
    @Comment("comment.db.selectAll")
    public List<Map<String, Object>> selectAll(@Comment("comment.param.sqlOrXml") String sqlOrXml,
                                               @Comment("comment.param.bindings") Map<String, Object> bindings) throws SQLException {
        Map<String, Object> bound = bound(bindings);
        XmlSqlTemplate template = new XmlSqlTemplate(sqlOrXml);
        SqlMeta sqlMeta = processTemplate(template, bound);
        if (printSqlLog) {
            log.info("ExecuteSQL [db.selectAll]:{}\\n{}", sqlMeta.getSql(), sqlMeta.getParameter());
        }
        long start = System.currentTimeMillis();
        try {
            return build(jdbcTemplate.queryForList(sqlMeta.getSql(), sqlMeta.getParameter().toArray()));
        } finally {
            DebugExecuteLogger.add(sqlMeta.getSql(), sqlMeta.getParameter(), System.currentTimeMillis() - start);
        }
    }

    @Comment("comment.db.selectCount")
    public Integer selectCount(@Comment("comment.param.sqlOrXml") String sqlOrXml) {
        return selectCount(sqlOrXml, null);
    }

    /** Same, with {@code #{}} names resolved from the bindings first and the request parameters second. */
    @Comment("comment.db.selectCount")
    public Integer selectCount(@Comment("comment.param.sqlOrXml") String sqlOrXml,
                               @Comment("comment.param.bindings") Map<String, Object> bindings) {
        Map<String, Object> bound = bound(bindings);
        XmlSqlTemplate template = new XmlSqlTemplate(sqlOrXml);
        SqlMeta sqlMeta = processTemplate(template, bound);
        String countSql = String.format("select count(*) from (%s) a", sqlMeta.getSql());
        if (printSqlLog) {
            log.info("ExecuteSQL [db.selectCount]:{}\\n{}", countSql, sqlMeta.getParameter());
        }
        long start = System.currentTimeMillis();
        try {
            return jdbcTemplate.queryForObject(countSql, Integer.class, sqlMeta.getParameter().toArray());
        } finally {
            DebugExecuteLogger.add(countSql, sqlMeta.getParameter(), System.currentTimeMillis() - start);
        }
    }

    @Comment("comment.db.selectOne")
    public Map<String, Object> selectOne(@Comment("comment.param.sqlOrXml") String sqlOrXml) {
        return selectOne(sqlOrXml, null);
    }

    /** Same, with {@code #{}} names resolved from the bindings first and the request parameters second. */
    @Comment("comment.db.selectOne")
    public Map<String, Object> selectOne(@Comment("comment.param.sqlOrXml") String sqlOrXml,
                                         @Comment("comment.param.bindings") Map<String, Object> bindings) {
        Map<String, Object> bound = bound(bindings);
        XmlSqlTemplate template = new XmlSqlTemplate(sqlOrXml);
        SqlMeta sqlMeta = processTemplate(template, bound);
        if (printSqlLog) {
            log.info("ExecuteSQL [db.selectOne]:{}\\n{}", sqlMeta.getSql(), sqlMeta.getParameter());
        }
        long start = System.currentTimeMillis();
        try {
            return build(jdbcTemplate
                    .query(sqlMeta.getSql(), new ResultSetExtractor<Map<String, Object>>() {
                                private ColumnMapRowMapper mapper = new ColumnMapRowMapper();

                                @Override
                                public Map<String, Object> extractData(ResultSet rs) throws SQLException, DataAccessException {
                                    if (rs.next()) {
                                        return mapper.mapRow(rs, 0);
                                    }
                                    return null;
                                }
                            },
                            sqlMeta.getParameter().toArray()));
        } finally {
            DebugExecuteLogger.add(sqlMeta.getSql(), sqlMeta.getParameter(), System.currentTimeMillis() - start);
        }
    }

    @Comment("comment.db.page")
    public List<Map<String, Object>> page(@Comment("comment.param.sqlOrXml") String sqlOrXml)
            throws SQLException {
        // the page and size come from the request parameters only: no bindings overload
        return page(sqlOrXml, null, PageSizeUtils.getPageFromParams(params), PageSizeUtils.getSizeFromParams(params));
    }

    /**
     * Manual paging: the page and size the script computed, not the request's {@code apiPageNum/apiPageSize}.
     * {@code #{}} names resolve from the bindings first and the request parameters second — the request's own
     * paging parameters stay readable there, so {@code db.page(sql, null, req.getParam('apiPageNum'), 20)} is one
     * way to page by a size the script decides. Page numbers count from 1; a page or size under 1 is an argument
     * error, and so is an offset the dialect could not compute without overflowing (the same guard the
     * request-driven overload applies).
     */
    @Comment("comment.db.pageManual")
    public List<Map<String, Object>> page(@Comment("comment.param.sqlOrXml") String sqlOrXml,
                                          @Comment("comment.param.bindings") Map<String, Object> bindings,
                                          @Comment("comment.param.pageNumber") long page,
                                          @Comment("comment.param.pageSize") long size) throws SQLException {
        if (page < 1 || size < 1) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "db.page: page and size must be 1 or more, not [" + page + ", " + size + "]");
        }
        if (page > Integer.MAX_VALUE || size > Integer.MAX_VALUE) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.page.out.of.range");
        }
        PageSizeUtils.checkPageOffset((int) page, (int) size);
        return page(sqlOrXml, bindings, (int) page, (int) size);
    }

    private List<Map<String, Object>> page(String sqlOrXml, Map<String, Object> bindings, int page, int size)
            throws SQLException {
        // db.page() does not go through SqlJdbcUtils, so the guard on the dialects' (page - 1) * size runs here;
        // both overloads meet it, the manual one with the values the script named and the request-driven one
        // with apiPageNum/apiPageSize (a size the request clamps, a page it does not)
        PageSizeUtils.checkPageOffset(page, size);
        Map<String, Object> bound = bound(bindings);
        XmlSqlTemplate template = new XmlSqlTemplate(sqlOrXml);
        SqlMeta sqlMeta = processTemplate(template, bound);
        List<Object> parameters = sqlMeta.getParameter();
        // one dialect answers for both the paging SQL and the order of its bound values
        ProductTypeEnum dialect = productType;
        if (productType.isMultiDialect()) {
            try (Connection connection = dataSource.getConnection()) {
                dialect = PageSqlUtils.pagingDialect(productType, connection);
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }
        String pageSql = dialect.getPageSql(sqlMeta.getSql(), page, size);
        dialect.getPageConsumer().accept(page, size, parameters);
        if (printSqlLog) {
            log.info("ExecuteSQL [db.page]:{}\\n{}", pageSql, parameters);
        }
        long start = System.currentTimeMillis();
        try {
            return build(jdbcTemplate.queryForList(pageSql, parameters.toArray()));
        } finally {
            DebugExecuteLogger.add(pageSql, parameters, System.currentTimeMillis() - start);
        }
    }

    /**
     * One row, one column: the first column of the first row the statement answers, null when the statement
     * answers no row at all. Unlike {@link #selectOne}, which answers the whole row as a map, this is for a
     * statement that computes one value ({@code select count(*) ...}, {@code select max(price) ...}) and spares
     * the script the {@code row.values().iterator().next()} dance. Several rows: the first one wins, as
     * {@code selectOne} does. The value comes back as the driver's object (Integer, Long, BigDecimal, String,
     * a date), not converted to text.
     */
    @Comment("comment.db.selectValue")
    public Object selectValue(@Comment("comment.param.sqlOrXml") String sqlOrXml) {
        return selectValue(sqlOrXml, null);
    }

    /** Same, with {@code #{}} names resolved from the bindings first and the request parameters second. */
    @Comment("comment.db.selectValue")
    public Object selectValue(@Comment("comment.param.sqlOrXml") String sqlOrXml,
                              @Comment("comment.param.bindings") Map<String, Object> bindings) {
        Map<String, Object> bound = bound(bindings);
        XmlSqlTemplate template = new XmlSqlTemplate(sqlOrXml);
        SqlMeta sqlMeta = processTemplate(template, bound);
        if (printSqlLog) {
            log.info("ExecuteSQL [db.selectValue]:{}\\n{}", sqlMeta.getSql(), sqlMeta.getParameter());
        }
        long start = System.currentTimeMillis();
        try {
            return jdbcTemplate.query(sqlMeta.getSql(), new ResultSetExtractor<Object>() {
                @Override
                public Object extractData(ResultSet rs) throws SQLException, DataAccessException {
                    return rs.next() ? rs.getObject(1) : null;
                }
            }, sqlMeta.getParameter().toArray());
        } finally {
            DebugExecuteLogger.add(sqlMeta.getSql(), sqlMeta.getParameter(), System.currentTimeMillis() - start);
        }
    }

    /**
     * {@link #selectValue} as an {@code Integer}: for {@code count(*)} and other integer answers. A value the
     * driver answers as something else — a decimal, text, a date — is an {@code ERROR_INVALID_ARGUMENT} rather
     * than a silent 0 or a ClassCastException from inside the pool thread. No row answers null.
     */
    @Comment("comment.db.selectInt")
    public Integer selectInt(@Comment("comment.param.sqlOrXml") String sqlOrXml) {
        return selectInt(sqlOrXml, null);
    }

    /** Same, with {@code #{}} names resolved from the bindings first and the request parameters second. */
    @Comment("comment.db.selectInt")
    public Integer selectInt(@Comment("comment.param.sqlOrXml") String sqlOrXml,
                             @Comment("comment.param.bindings") Map<String, Object> bindings) {
        Object value = selectValue(sqlOrXml, bindings);
        if (null == value) {
            return null;
        }
        // an integer type only (Integer, Long, Short, Byte, BigInteger): a DECIMAL or a floating-point column is
        // refused even when its value happens to be whole, like selectCount's Integer.class conversion would fail
        if (value instanceof Integer) {
            return (Integer) value;
        }
        if (value instanceof Long || value instanceof Short || value instanceof Byte || value instanceof BigInteger) {
            BigInteger integer = new BigInteger(value.toString());
            if (integer.bitLength() < 32) {
                return integer.intValue();
            }
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "db.selectInt: the statement's first column does not fit an Integer: " + value);
        }
        throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                "db.selectInt: the statement's first column is not an integer column but a " + value.getClass().getName());
    }

    @Comment("comment.db.insert")
    public Map<String, Object> insert(@Comment("comment.param.sqlOrXml") String sqlOrXml) {
        return insert(sqlOrXml, null);
    }

    /** Same, with {@code #{}} names resolved from the bindings first and the request parameters second. */
    @Comment("comment.db.insert")
    public Map<String, Object> insert(@Comment("comment.param.sqlOrXml") String sqlOrXml,
                                      @Comment("comment.param.bindings") Map<String, Object> bindings) {
        Map<String, Object> bound = bound(bindings);
        XmlSqlTemplate template = new XmlSqlTemplate(sqlOrXml);
        SqlMeta sqlMeta = processTemplate(template, bound);
        List<Object> parameters = sqlMeta.getParameter();
        if (printSqlLog) {
            log.info("ExecuteSQL [db.insert]:{}\\n{}", sqlMeta.getSql(), parameters);
        }
        GeneratedKeyHolder keyHolder = new GeneratedKeyHolder();
        long start = System.currentTimeMillis();
        try {
            jdbcTemplate.update(
                    connection -> {
                        PreparedStatement ps = connection.prepareStatement(sqlMeta.getSql(), Statement.RETURN_GENERATED_KEYS);
                        new ArgumentPreparedStatementSetter(parameters.toArray()).setValues(ps);
                        return ps;
                    },
                    keyHolder);
            return build(keyHolder.getKeys());
        } finally {
            DebugExecuteLogger.add(sqlMeta.getSql(), parameters, System.currentTimeMillis() - start);
        }
    }

    @Comment("comment.db.update")
    public int update(@Comment("comment.param.sqlOrXml") String sqlOrXml) {
        return update(sqlOrXml, null);
    }

    /** Same, with {@code #{}} names resolved from the bindings first and the request parameters second. */
    @Comment("comment.db.update")
    public int update(@Comment("comment.param.sqlOrXml") String sqlOrXml,
                      @Comment("comment.param.bindings") Map<String, Object> bindings) {
        Map<String, Object> bound = bound(bindings);
        XmlSqlTemplate template = new XmlSqlTemplate(sqlOrXml);
        SqlMeta sqlMeta = processTemplate(template, bound);
        List<Object> parameters = sqlMeta.getParameter();
        if (printSqlLog) {
            log.info("ExecuteSQL [db.update]:{}\\n{}", sqlMeta.getSql(), parameters);
        }
        long start = System.currentTimeMillis();
        try {
            return jdbcTemplate.update(sqlMeta.getSql(), parameters.toArray());
        } finally {
            DebugExecuteLogger.add(sqlMeta.getSql(), parameters, System.currentTimeMillis() - start);
        }
    }

    /**
     * Runs the statements one after another, each on its own: every call goes through
     * {@code JdbcTemplate.update} outside any transaction, so the connection auto-commits it before
     * the next one starts. This is NOT atomic — a statement that fails leaves the ones before it
     * committed and the ones after it unrun, and nothing here undoes the first part. A script that
     * needs all-or-nothing wraps the calls in the transaction module: {@code def tx = db.beginTx()},
     * then {@code tx.commit()} on success or {@code tx.rollback()} on failure. The handle binds one
     * connection with auto-commit off to the thread, so these very statements then run inside it
     * (a transaction left open is rolled back when the script ends). For one statement over many
     * rows of values, {@link #batchUpdate(String, List)} is the atomic one.
     */
    @Comment("comment.db.batchUpdate")
    public int batchUpdate(@Comment("comment.param.sqlList") List<String> sqlList) {
        if (printSqlLog) {
            log.info("ExecuteSQL [db.batchUpdate]:{}", sqlList);
        }
        long start = System.currentTimeMillis();
        try {
            int total = 0;
            // every statement runs the same XmlSqlTemplate pipeline as the single-shot
            // methods: plain SQL passes through unchanged, #{} becomes a bound parameter,
            // and ${} literal substitution is subject to the same dollar guard
            for (String sqlOrXml : sqlList) {
                XmlSqlTemplate template = new XmlSqlTemplate(sqlOrXml);
                SqlMeta sqlMeta = processTemplate(template, params);
                total += jdbcTemplate.update(sqlMeta.getSql(), sqlMeta.getParameter().toArray());
            }
            return total;
        } finally {
            DebugExecuteLogger.add(sqlList.stream().collect(Collectors.joining(";")),
                    Collections.emptyList(), System.currentTimeMillis() - start);
        }
    }

    /**
     * One statement over many rows of values, the true JDBC batch: {@code JdbcTemplate.batchUpdate} inside a
     * transaction of its own, so a row that fails takes the whole batch down — every row is applied or none, which
     * is what {@link #batchUpdate(List)} does not promise. The transaction is REQUIRED: a script transaction open
     * on the thread ({@code db.beginTx()}) is joined and the rows are committed with it, otherwise this commits
     * when the batch is through. The statement goes through the same template pipeline as the other methods, so
     * dynamic tags see the request parameters; a {@code #{}} in it becomes a {@code ?} bound from each row in order
     * (the request parameters do not fill it). Returns the summed affected rows; an empty row list runs nothing.
     */
    @Comment("comment.db.batchUpdateRows")
    public int batchUpdate(@Comment("comment.param.sqlOrXml") String sqlOrXml,
                           @Comment("comment.param.paramRows") List<List<?>> paramRows) {
        if (null == paramRows || paramRows.isEmpty()) {
            return 0;
        }
        XmlSqlTemplate template = new XmlSqlTemplate(sqlOrXml);
        SqlMeta sqlMeta = processTemplate(template, params);
        String sql = sqlMeta.getSql();
        List<Object[]> rows = new ArrayList<>(paramRows.size());
        for (List<?> row : paramRows) {
            rows.add(null == row ? new Object[0] : row.toArray());
        }
        if (printSqlLog) {
            log.info("ExecuteSQL [db.batchUpdate rows={}]:{}\\n{}", rows.size(), sql, rows);
        }
        List<Object> parameters = new ArrayList<>(paramRows);
        long start = System.currentTimeMillis();
        try {
            Integer affected = batchTransaction.execute(status -> {
                int total = 0;
                // one count per row; a driver that reports SUCCESS_NO_INFO (-2) or a generated key adds nothing
                for (int count : jdbcTemplate.batchUpdate(sql, rows)) {
                    total += Math.max(count, 0);
                }
                return total;
            });
            return null == affected ? 0 : affected;
        } finally {
            DebugExecuteLogger.add(sql, parameters, System.currentTimeMillis() - start);
        }
    }

    @Comment("comment.db.delete")
    public int delete(@Comment("comment.param.sqlOrXml") String sqlOrXml) {
        return delete(sqlOrXml, null);
    }

    /** Same, with {@code #{}} names resolved from the bindings first and the request parameters second. */
    @Comment("comment.db.delete")
    public int delete(@Comment("comment.param.sqlOrXml") String sqlOrXml,
                      @Comment("comment.param.bindings") Map<String, Object> bindings) {
        Map<String, Object> bound = bound(bindings);
        XmlSqlTemplate template = new XmlSqlTemplate(sqlOrXml);
        SqlMeta sqlMeta = processTemplate(template, bound);
        List<Object> parameters = sqlMeta.getParameter();
        if (printSqlLog) {
            log.info("ExecuteSQL [db.delete]:{}\\n{}", sqlMeta.getSql(), parameters);
        }
        long start = System.currentTimeMillis();
        try {
            return jdbcTemplate.update(sqlMeta.getSql(), parameters.toArray());
        } finally {
            DebugExecuteLogger.add(sqlMeta.getSql(), parameters, System.currentTimeMillis() - start);
        }
    }

    /**
     * One table of this datasource, for the single-table chain: {@code db.table('user').where().eq('id', 1).selectOne()}.
     * The chain assembles the SQL and runs it through this module — the same connection, the same debug records
     * and print-sql-log lines as the other methods; values are bound as {@code ?}, the table and column names are
     * checked as plain identifiers.
     */
    @Comment("comment.db.table")
    public DbTable table(@Comment("comment.param.tableName") String table) {
        return new DbTable(table, runner);
    }

    /** What a {@link DbTable} runs its statements through: this module's pipeline, under the chain's method name. */
    private final DbTable.Runner runner = new DbTable.Runner() {
        @Override
        public List<Map<String, Object>> query(String sql, List<Object> bindings, String method) {
            record(sql, bindings, method);
            long start = System.currentTimeMillis();
            try {
                return build(jdbcTemplate.queryForList(sql, bindings.toArray()));
            } finally {
                DebugExecuteLogger.add(sql, bindings, System.currentTimeMillis() - start);
            }
        }

        @Override
        public Object queryValue(String sql, List<Object> bindings, String method) {
            record(sql, bindings, method);
            long start = System.currentTimeMillis();
            try {
                return jdbcTemplate.query(sql, new ResultSetExtractor<Object>() {
                    @Override
                    public Object extractData(ResultSet rs) throws SQLException, DataAccessException {
                        return rs.next() ? rs.getObject(1) : null;
                    }
                }, bindings.toArray());
            } finally {
                DebugExecuteLogger.add(sql, bindings, System.currentTimeMillis() - start);
            }
        }

        @Override
        public int write(String sql, List<Object> bindings, String method) {
            record(sql, bindings, method);
            long start = System.currentTimeMillis();
            try {
                return jdbcTemplate.update(sql, bindings.toArray());
            } finally {
                DebugExecuteLogger.add(sql, bindings, System.currentTimeMillis() - start);
            }
        }

        @Override
        public int batch(String sql, List<Object[]> rows, String method) {
            if (printSqlLog) {
                log.info("ExecuteSQL [{} rows={}]:{}\\n{}", method, rows.size(), sql, rows);
            }
            long start = System.currentTimeMillis();
            try {
                Integer affected = batchTransaction.execute(status -> {
                    int total = 0;
                    for (int count : jdbcTemplate.batchUpdate(sql, rows)) {
                        total += Math.max(count, 0);
                    }
                    return total;
                });
                return null == affected ? 0 : affected;
            } finally {
                List<Object> flat = new ArrayList<>();
                for (Object[] row : rows) {
                    flat.addAll(Arrays.asList(row));
                }
                DebugExecuteLogger.add(sql, flat, System.currentTimeMillis() - start);
            }
        }

        @Override
        public Map<String, Object> insert(String sql, List<Object> bindings, String method) {
            record(sql, bindings, method);
            GeneratedKeyHolder keyHolder = new GeneratedKeyHolder();
            long start = System.currentTimeMillis();
            try {
                jdbcTemplate.update(connection -> {
                    PreparedStatement ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
                    new ArgumentPreparedStatementSetter(bindings.toArray()).setValues(ps);
                    return ps;
                }, keyHolder);
                return build(keyHolder.getKeys());
            } finally {
                DebugExecuteLogger.add(sql, bindings, System.currentTimeMillis() - start);
            }
        }

        @Override
        public List<Map<String, Object>> page(String sql, List<Object> bindings, Long pageNumber, Long size, String method) {
            // the request's paging parameters unless the script named its own
            int page = null == pageNumber ? PageSizeUtils.getPageFromParams(params) : pageNumber.intValue();
            int rows = null == size ? PageSizeUtils.getSizeFromParams(params) : size.intValue();
            if (page < 1 || rows < 1) {
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                        "db.table.page: page and size must be 1 or more, not [" + page + ", " + rows + "]");
            }
            PageSizeUtils.checkPageOffset(page, rows);
            // one dialect answers for both the paging SQL and the order of its bound values
            ProductTypeEnum dialect = productType;
            if (productType.isMultiDialect()) {
                try (Connection connection = dataSource.getConnection()) {
                    dialect = PageSqlUtils.pagingDialect(productType, connection);
                } catch (SQLException e) {
                    throw new RuntimeException(e);
                }
            }
            List<Object> parameters = new ArrayList<>(bindings);
            String pageSql = dialect.getPageSql(sql, page, rows);
            dialect.getPageConsumer().accept(page, rows, parameters);
            record(pageSql, parameters, method);
            long start = System.currentTimeMillis();
            try {
                return build(jdbcTemplate.queryForList(pageSql, parameters.toArray()));
            } finally {
                DebugExecuteLogger.add(pageSql, parameters, System.currentTimeMillis() - start);
            }
        }

        private void record(String sql, List<Object> bindings, String method) {
            if (printSqlLog) {
                log.info("ExecuteSQL [{}]:{}\\n{}", method, sql, bindings);
            }
        }
    };

    @Comment("comment.db.beginTx")
    public TxVarModule beginTx() {
        return new TxVarModule(dataSource);
    }

    /**
     * Same, under the definition the options name ({@link TxVarModule#definitionOf}): {@code isolation},
     * {@code propagation}, {@code readOnly}. Nothing else is accepted, and a value that is not one of the
     * documented names is an argument error rather than a silent default.
     */
    @Comment("comment.db.beginTxWithOptions")
    public TxVarModule beginTx(@Comment("comment.param.txOptions") Map<String, Object> options) {
        return new TxVarModule(dataSource, TxVarModule.definitionOf(options));
    }

    /**
     * The transaction template: {@code db.transaction { ... }} opens a transaction, runs the closure and commits
     * when the closure returns normally; a Throwable out of the closure rolls back and is rethrown as is. The
     * closure's answer is the call's answer. Equivalent to the {@code def tx = db.beginTx(); try { ...; tx.commit() }
     * catch (Throwable t) { tx.rollback(); throw t }} spelling, without the chance of forgetting the commit —
     * and a closure that throws an Error (a StackOverflowError of a runaway recursion) rolls back too, where a
     * hand-written {@code catch (Exception)} would not. Everything the closure runs on this thread joins the
     * transaction: {@code db.*} statements and {@code db.batchUpdate(sql, rows)}. A transaction the closure
     * leaves open itself ({@code db.beginTx()} inside it) is still rolled back by the executor's cleanup.
     */
    @Comment("comment.db.transaction")
    public Object transaction(@Comment("comment.param.txBody") Closure<?> body) {
        if (null == body) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "db.transaction: a closure is required");
        }
        TxVarModule tx = new TxVarModule(dataSource);
        try {
            Object answer = body.call();
            tx.commit();
            return answer;
        } catch (Throwable t) {
            rollbackQuietly(tx);
            throw t;
        }
    }

    /** Same, under the definition the options name ({@link TxVarModule#definitionOf}). */
    @Comment("comment.db.transactionWithOptions")
    public Object transaction(@Comment("comment.param.txOptions") Map<String, Object> options,
                              @Comment("comment.param.txBody") Closure<?> body) {
        if (null == body) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "db.transaction: a closure is required");
        }
        TxVarModule tx = new TxVarModule(dataSource, TxVarModule.definitionOf(options));
        try {
            Object answer = body.call();
            tx.commit();
            return answer;
        } catch (Throwable t) {
            rollbackQuietly(tx);
            throw t;
        }
    }

    /** Rolls back, and keeps the closure's own failure the one the caller sees: a rollback that fails is logged. */
    private static void rollbackQuietly(TxVarModule tx) {
        try {
            tx.rollback();
        } catch (RuntimeException e) {
            log.warn("Script transaction rollback failed after the body failed: {}", e.getMessage());
        }
    }

}
