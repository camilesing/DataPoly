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
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.*;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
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
        int page = PageSizeUtils.getPageFromParams(params);
        int size = PageSizeUtils.getSizeFromParams(params);
        // db.page() does not go through SqlJdbcUtils, so the guard on the dialects' (page - 1) * size runs here
        PageSizeUtils.checkPageOffset(page, size);
        XmlSqlTemplate template = new XmlSqlTemplate(sqlOrXml);
        SqlMeta sqlMeta = processTemplate(template, params);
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

}
