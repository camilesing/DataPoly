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
import org.springframework.jdbc.support.GeneratedKeyHolder;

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
    }

    @Override
    public String getVarModuleName() {
        return VAR_NAME;
    }

    private SqlMeta processTemplate(XmlSqlTemplate template) {
        try {
            return template.process(params, dollarSubstitutionAllowed);
        } catch (DollarSubstitutionException e) {
            log.warn("Blocked script db SQL template with dollar substitution: {}", e.getMessage());
            throw new CommonException(ResponseErrorCode.ERROR_INTERNAL_ERROR, "api.sql.dollar.forbidden");
        }
    }

    private Map<String, Object> build(Map<String, Object> row) {
        return Optional.ofNullable(row).map(r -> ConvertUtils.to(r, converter)).orElse(null);
    }

    private List<Map<String, Object>> build(List<Map<String, Object>> rows) {
        return rows.stream().map(this::build).collect(Collectors.toList());
    }

    @Comment("comment.db.selectAll")
    public List<Map<String, Object>> selectAll(@Comment("comment.param.sqlOrXml") String sqlOrXml) throws SQLException {
        XmlSqlTemplate template = new XmlSqlTemplate(sqlOrXml);
        SqlMeta sqlMeta = processTemplate(template);
        if (printSqlLog) {
            log.info("ExecuteSQL [db.selectAll]:{}\n{}", sqlMeta.getSql(), sqlMeta.getParameter());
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
        XmlSqlTemplate template = new XmlSqlTemplate(sqlOrXml);
        SqlMeta sqlMeta = processTemplate(template);
        String countSql = String.format("select count(*) from (%s) a", sqlMeta.getSql());
        if (printSqlLog) {
            log.info("ExecuteSQL [db.selectCount]:{}\n{}", countSql, sqlMeta.getParameter());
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
        XmlSqlTemplate template = new XmlSqlTemplate(sqlOrXml);
        SqlMeta sqlMeta = processTemplate(template);
        if (printSqlLog) {
            log.info("ExecuteSQL [db.selectOne]:{}\n{}", sqlMeta.getSql(), sqlMeta.getParameter());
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
        int page = PageSizeUtils.getPageFromParams(params);
        int size = PageSizeUtils.getSizeFromParams(params);
        // db.page() does not go through SqlJdbcUtils, so the guard on the dialects' (page - 1) * size runs here
        PageSizeUtils.checkPageOffset(page, size);
        XmlSqlTemplate template = new XmlSqlTemplate(sqlOrXml);
        SqlMeta sqlMeta = processTemplate(template);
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
            log.info("ExecuteSQL [db.page]:{}\n{}", pageSql, parameters);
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
        XmlSqlTemplate template = new XmlSqlTemplate(sqlOrXml);
        SqlMeta sqlMeta = processTemplate(template);
        List<Object> parameters = sqlMeta.getParameter();
        if (printSqlLog) {
            log.info("ExecuteSQL [db.insert]:{}\n{}", sqlMeta.getSql(), parameters);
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
        XmlSqlTemplate template = new XmlSqlTemplate(sqlOrXml);
        SqlMeta sqlMeta = processTemplate(template);
        List<Object> parameters = sqlMeta.getParameter();
        if (printSqlLog) {
            log.info("ExecuteSQL [db.update]:{}\n{}", sqlMeta.getSql(), parameters);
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
     * (a transaction left open is rolled back when the script ends).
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
                SqlMeta sqlMeta = processTemplate(template);
                total += jdbcTemplate.update(sqlMeta.getSql(), sqlMeta.getParameter().toArray());
            }
            return total;
        } finally {
            DebugExecuteLogger.add(sqlList.stream().collect(Collectors.joining(";")),
                    Collections.emptyList(), System.currentTimeMillis() - start);
        }
    }

    @Comment("comment.db.delete")
    public int delete(@Comment("comment.param.sqlOrXml") String sqlOrXml) {
        XmlSqlTemplate template = new XmlSqlTemplate(sqlOrXml);
        SqlMeta sqlMeta = processTemplate(template);
        List<Object> parameters = sqlMeta.getParameter();
        if (printSqlLog) {
            log.info("ExecuteSQL [db.delete]:{}\n{}", sqlMeta.getSql(), parameters);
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

}

