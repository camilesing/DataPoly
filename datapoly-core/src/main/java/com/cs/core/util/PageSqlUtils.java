// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.util;

import com.cs.common.enums.ProductTypeEnum;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;

import java.sql.*;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@UtilityClass
public class PageSqlUtils {

    public static final String sqlDialect = "show global variables where variable_name = 'ob_compatibility_mode'";

    /**
     * The compatibility mode learned for a JDBC URL. It is fixed for the life of an OceanBase tenant, so it
     * is asked for once per URL: every paged statement used to run the probe query first, one round trip
     * to the business database per request (and a second connection, in db.page()). Only an answer the
     * server gave is kept — a failed probe is retried next time, as before.
     */
    private static final Map<String, Boolean> MYSQL_MODE_BY_URL = new ConcurrentHashMap<>();

    /** Bound of the per-URL memory: datasources come and go, the map must not grow with them. */
    private static final int MODE_CACHE_MAX_ENTRIES = 256;

    public static String getPageSql(ProductTypeEnum productType, Connection conn, String sql, Integer page,
                                    Integer size) {
        return pagingDialect(productType, conn).getPageSql(sql, page, size);
    }

    /**
     * The dialect that decides both the paging SQL and the order of its bound values. OceanBase speaks
     * Oracle when its tenant runs in Oracle mode; taking the SQL from one dialect and the values from
     * the other swaps the bounds (ROWNUM needs the upper bound first, LIMIT the page size).
     */
    public static ProductTypeEnum pagingDialect(ProductTypeEnum productType, Connection connection) {
        if (ProductTypeEnum.OCEANBASE == productType && !PageSqlUtils.isInMysqlMode(connection)) {
            return ProductTypeEnum.ORACLE;
        }
        return productType;
    }

    public static boolean isInMysqlMode(Connection connection) {
        String url = jdbcUrl(connection);
        Boolean learned = null == url ? null : MYSQL_MODE_BY_URL.get(url);
        if (null != learned) {
            return learned;
        }
        try (PreparedStatement statement = connection.prepareStatement(sqlDialect)) {
            try (ResultSet resultSet = statement.executeQuery()) {
                if (resultSet.next()) {
                    String value = resultSet.getString(2);
                    if (Objects.nonNull(value)) {
                        boolean mysqlMode = value.toUpperCase().contains("MYSQL");
                        remember(url, mysqlMode);
                        return mysqlMode;
                    } else {
                        throw new RuntimeException("Execute SQL[" + sqlDialect + "] return null value");
                    }
                } else {
                    throw new RuntimeException("Execute SQL[" + sqlDialect + "] no result");
                }
            }
        } catch (SQLException sqlException) {
            if (log.isDebugEnabled()) {
                log.debug("Failed to execute sql :{}, and guesses OceanBase is MySQL Mode!", sqlDialect);
            }
        }
        return true;
    }

    private static String jdbcUrl(Connection connection) {
        try {
            DatabaseMetaData metaData = connection.getMetaData();
            return null == metaData ? null : metaData.getURL();
        } catch (SQLException | RuntimeException e) {
            return null;
        }
    }

    private static void remember(String url, boolean mysqlMode) {
        if (null != url && MYSQL_MODE_BY_URL.size() < MODE_CACHE_MAX_ENTRIES) {
            MYSQL_MODE_BY_URL.put(url, mysqlMode);
        }
    }
}