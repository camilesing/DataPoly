// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.datatask;

import com.cs.common.datatask.DataTaskEnumFetchRequest;
import com.cs.common.datatask.DataTaskEnumFetchResult;
import com.cs.common.datatask.DataTaskEnumValueProvider;
import com.cs.common.enums.ProductTypeEnum;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.driver.DriverLoadService;
import com.cs.core.util.DataSourceUtils;
import com.cs.persistence.dao.DataSourceDao;
import com.cs.persistence.entity.DataSourceEntity;
import com.zaxxer.hikari.HikariDataSource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import java.io.File;
import java.sql.*;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Built-in {@link DataTaskEnumValueProvider}: renders and executes a {@code SELECT DISTINCT}
 * against the configured datasource.
 *
 * <p>Default statement (no {@code distinct_sql_<param>} override): the parameter name is read
 * as the column, the first {@code FROM} of the definition's SQL as the table, and the result is
 * capped at {@code maxValues}. On a dialect without {@code LIMIT} the default cannot run at all:
 * such a parameter needs the override, which {@link #validate} enforces on save. For MaxCompute the
 * latest partition is assumed — {@code WHERE dt = (SELECT MAX(dt) FROM <table>)} — because a full
 * distinct over a large ODPS table is both slow and meaningless for the run dialog; an explicit
 * override is the escape hatch when the source has no {@code dt} column or the table cannot be
 * parsed.</p>
 *
 * <p>This is deliberately the only provider that knows SQL. A future remote-metadata provider
 * implements the same SPI and claims its requests through {@link #supports}; the host's
 * configuration, throttle, storage and scheduling stay unchanged.</p>
 */
@Slf4j
@Component
public class JdbcDataTaskEnumValueProvider implements DataTaskEnumValueProvider {

    private static final int DEFAULT_MAX_VALUES = 32;
    private static final int DEFAULT_TIMEOUT_SECONDS = 120;
    private static final int MAX_ERROR_MESSAGE_LENGTH = 500;

    private static final Pattern FROM_KEYWORD = Pattern.compile("(?is)\\bfrom\\b");
    private static final Pattern FROM_TABLE = Pattern.compile(
            "^\\s+([`\"\\[\\]\\w$]+(?:\\.[`\"\\[\\]\\w$]+){0,2})");
    private static final Pattern NORMALIZED_TABLE = Pattern.compile("[\\w.-]+");
    private static final Pattern COLUMN_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_$]*");
    private static final Pattern SELECT_START = Pattern.compile("(?is)^\\s*select\\b");

    /**
     * The product types whose SQL dialect has no {@code LIMIT n} clause — exactly those whose
     * {@link ProductTypeEnum} page template is not LIMIT-based. The default statement ends in
     * {@code LIMIT}, so on one of these a parameter needs a {@code distinct_sql_<param>} override;
     * that is refused on save, not on the first refresh. Package-private for the test that ties the
     * set to the page templates.
     */
    static final Set<ProductTypeEnum> NO_LIMIT_CLAUSE = Collections.unmodifiableSet(EnumSet.of(
            ProductTypeEnum.ORACLE, ProductTypeEnum.SQLSERVER, ProductTypeEnum.DB2, ProductTypeEnum.SYBASE));

    private final DataSourceDao dataSourceDao;
    private final DriverLoadService driverLoadService;

    public JdbcDataTaskEnumValueProvider(DataSourceDao dataSourceDao, DriverLoadService driverLoadService) {
        this.dataSourceDao = dataSourceDao;
        this.driverLoadService = driverLoadService;
    }

    @Override
    public String type() {
        return DEFAULT_TYPE;
    }

    @Override
    public void validate(DataTaskEnumFetchRequest request) {
        if (StringUtils.isNotBlank(request.getCustomSql())) {
            validateCustomSql(request.getCustomSql(), request.getParamName());
            return;
        }
        // a dialect without LIMIT cannot run the default statement: refused here, on save, naming
        // the way out — not at the first refresh, wrapped as a connectivity problem
        requireLimitClause(request.getDatasourceType(), request.getParamName());
        // construct the default statement: this is where an unparseable table/column is reported
        defaultSql(request, false);
    }

    @Override
    public String sourceKey(DataTaskEnumFetchRequest request) {
        String sql = StringUtils.isNotBlank(request.getCustomSql())
                ? request.getCustomSql().trim()
                : defaultSql(request, false);
        String table = extractTable(sql);
        if (null == table) {
            return request.getDatasourceId() + "|" + request.getParamName();
        }
        return request.getDatasourceId() + "|" + normalizeTable(table);
    }

    @Override
    public DataTaskEnumFetchResult fetch(DataTaskEnumFetchRequest request) {
        DataSourceEntity datasource = dataSourceDao.getById(request.getDatasourceId());
        if (null == datasource) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS,
                    "common.datasource.not.found", request.getDatasourceId());
        }
        boolean odps = ProductTypeEnum.ODPS == datasource.getType();
        if (StringUtils.isBlank(request.getCustomSql())) {
            // saved before this check existed, or the datasource's type changed since: say what is
            // wrong instead of letting the dialect error surface as "cannot connect remote"
            requireLimitClause(datasource.getType(), request.getParamName());
        }
        String sql = StringUtils.isNotBlank(request.getCustomSql())
                ? request.getCustomSql().trim()
                : defaultSql(request, odps);
        validateCustomSql(sql, request.getParamName());

        int maxValues = request.getMaxValues() <= 0 ? DEFAULT_MAX_VALUES : request.getMaxValues();
        int timeoutSeconds = request.getTimeoutSeconds() <= 0
                ? DEFAULT_TIMEOUT_SECONDS : request.getTimeoutSeconds();
        try {
            File driverFile = driverLoadService.getVersionDriverFile(
                    datasource.getType(), datasource.getVersion());
            HikariDataSource pool = openPool(datasource, driverFile.getAbsolutePath());
            List<String> values = query(pool, sql, maxValues, timeoutSeconds);
            return DataTaskEnumFetchResult.builder().values(values).executedSql(sql).build();
        } catch (CommonException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Enum value fetch failed for datasource [{}] param [{}]: {}",
                    request.getDatasourceId(), request.getParamName(), e.getMessage(), e);
            throw new CommonException(ResponseErrorCode.ERROR_CANNOT_CONNECT_REMOTE,
                    "datatask.enum.fetch.failed",
                    StringUtils.abbreviate(StringUtils.defaultString(e.getMessage()),
                            MAX_ERROR_MESSAGE_LENGTH));
        }
    }

    /**
     * Datasource acquisition seam — the pooled infrastructure shared with API execution, which also
     * owns the pool's lifetime; overridable in tests to hand back a recording pool.
     */
    protected HikariDataSource openPool(DataSourceEntity datasource, String driverPath) {
        return DataSourceUtils.getHikariDataSource(datasource, driverPath);
    }

    /**
     * Borrows one connection, caps the statement by timeout and by rows, and returns the distinct
     * non-null values of the first column in source order. Every JDBC resource is closed here, also
     * on failure: this runs for every scheduled refresh of every enum parameter.
     */
    private List<String> query(HikariDataSource pool, String sql,
                               int maxValues, int timeoutSeconds) throws SQLException {
        try (Connection connection = pool.getConnection()) {
            try (Statement statement = connection.createStatement()) {
                try {
                    statement.setQueryTimeout(timeoutSeconds);
                } catch (SQLException e) {
                    log.debug("Driver ignores query timeout for enum fetch: {}", e.getMessage());
                }
                try {
                    statement.setMaxRows(maxValues);
                } catch (SQLException e) {
                    log.debug("Driver ignores max rows for enum fetch: {}", e.getMessage());
                }
                Set<String> values = new LinkedHashSet<>();
                try (ResultSet rs = statement.executeQuery(sql)) {
                    while (values.size() < maxValues && rs.next()) {
                        String value = rs.getString(1);
                        if (null != value) {
                            values.add(value);
                        }
                    }
                }
                return new ArrayList<>(values);
            }
        }
    }

    /**
     * Default statement for a parameter: {@code SELECT DISTINCT <column> FROM <table>} with an
     * optional MaxCompute latest-partition predicate and a {@code LIMIT}. Package-private for
     * the unit tests that pin the rendering.
     */
    String defaultSql(DataTaskEnumFetchRequest request, boolean odps) {
        String table = extractTable(request.getDefinitionSql());
        if (null == table) {
            throw unresolved(request);
        }
        String column = request.getParamName();
        if (null == column || !COLUMN_NAME.matcher(column).matches()) {
            throw unresolved(request);
        }
        int maxValues = request.getMaxValues() <= 0 ? DEFAULT_MAX_VALUES : request.getMaxValues();
        StringBuilder sql = new StringBuilder("SELECT DISTINCT ").append(column)
                .append(" FROM ").append(table);
        if (odps) {
            sql.append(" WHERE dt = (SELECT MAX(dt) FROM ").append(table).append(")");
        }
        sql.append(" LIMIT ").append(maxValues);
        return sql.toString();
    }

    /**
     * The table following the <em>first</em> {@code FROM}. A derived table ({@code FROM (SELECT})
     * and a dynamic name ({@code FROM ${table}}) yield null instead of scanning on to an inner
     * {@code FROM} — guessing there would silently query the wrong source; the caller then asks
     * for a {@code distinct_sql_<param>} override.
     */
    static String extractTable(String sql) {
        if (StringUtils.isBlank(sql)) {
            return null;
        }
        Matcher keyword = FROM_KEYWORD.matcher(sql);
        if (!keyword.find()) {
            return null;
        }
        Matcher table = FROM_TABLE.matcher(sql.substring(keyword.end()));
        if (!table.find()) {
            return null;
        }
        String candidate = table.group(1);
        String normalized = normalizeTable(candidate);
        if (normalized.isEmpty()
                || !NORMALIZED_TABLE.matcher(normalized).matches()
                || !normalized.matches(".*[A-Za-z_].*")) {
            return null;
        }
        return candidate;
    }

    private static String normalizeTable(String table) {
        return table.replace("`", "")
                .replace("\"", "")
                .replace("[", "")
                .replace("]", "")
                .toLowerCase(Locale.ROOT);
    }

    private static void validateCustomSql(String sql, String paramName) {
        String trimmed = StringUtils.trimToEmpty(sql);
        if (!SELECT_START.matcher(trimmed).find()
                || trimmed.contains(";")
                || trimmed.contains("#{")
                || trimmed.contains("${")) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "datatask.enum.config.sql.invalid", paramName);
        }
    }

    /** The save-time form: the request carries the datasource type by name, nothing is looked up. */
    private static void requireLimitClause(String datasourceType, String paramName) {
        String name = StringUtils.trimToEmpty(datasourceType);
        for (ProductTypeEnum type : NO_LIMIT_CLAUSE) {
            if (type.name().equalsIgnoreCase(name) || type.getContext().getName().equalsIgnoreCase(name)) {
                throw noLimitClause(type, paramName);
            }
        }
    }

    private static void requireLimitClause(ProductTypeEnum type, String paramName) {
        if (null != type && NO_LIMIT_CLAUSE.contains(type)) {
            throw noLimitClause(type, paramName);
        }
    }

    private static CommonException noLimitClause(ProductTypeEnum type, String paramName) {
        return new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                "datatask.enum.sql.limit.unsupported", paramName, type.getContext().getName());
    }

    private static CommonException unresolved(DataTaskEnumFetchRequest request) {
        return new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                "datatask.enum.sql.unresolved", request.getParamName());
    }
}