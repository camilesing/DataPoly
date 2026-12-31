// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.testing;

import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.ResultSet;
import java.util.Arrays;

/**
 * {@link ResultSet} stubs for the TypeHandler tests: the handlers read one column by name or by
 * index, so a stub is one row of labelled values. A {@code getString}/{@code getObject} for a column
 * the row does not carry answers {@code null}; every other method answers like an exhausted result set.
 */
public final class ResultSets {

    private ResultSets() {
    }

    /** One row whose single column {@code column} holds {@code value}; {@code wasNull()} answers false. */
    public static ResultSet row(String column, Object value) {
        return row(column, value, false);
    }

    /**
     * One row whose single column {@code column} holds {@code value}: what a SQL NULL reads back as
     * is {@code value == null} with {@code wasNull()} true.
     */
    public static ResultSet row(String column, Object value, boolean wasNull) {
        return of(new String[]{column}, new Object[]{value}, wasNull);
    }

    /** One row: {@code columns[i]} holds {@code values[i]}; index-based reads count from 1. */
    public static ResultSet of(String[] columns, Object[] values, boolean wasNull) {
        return (ResultSet) Proxy.newProxyInstance(ResultSets.class.getClassLoader(),
                new Class<?>[]{ResultSet.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getString":
                        case "getObject":
                            return valueOf(columns, values, args[0]);
                        case "wasNull":
                            return wasNull;
                        case "next":
                            return false;
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        case "toString":
                            return "stubResultSet" + Arrays.toString(columns);
                        default:
                            return StubMappers.defaultValue(method.getReturnType());
                    }
                });
    }

    /** A {@link CallableStatement} whose {@code getString} answers {@code value}: the reader the handlers also come with. */
    public static CallableStatement callableStatement(String value) {
        return (CallableStatement) Proxy.newProxyInstance(ResultSets.class.getClassLoader(),
                new Class<?>[]{CallableStatement.class}, (proxy, method, args) -> {
                    if ("getString".equals(method.getName())) {
                        return value;
                    }
                    if ("hashCode".equals(method.getName())) {
                        return System.identityHashCode(proxy);
                    }
                    if ("equals".equals(method.getName())) {
                        return proxy == args[0];
                    }
                    return "toString".equals(method.getName()) ? "stubCallableStatement"
                            : StubMappers.defaultValue(method.getReturnType());
                });
    }

    private static Object valueOf(String[] columns, Object[] values, Object column) {
        if (column instanceof Integer) {
            int index = (Integer) column - 1;
            return index >= 0 && index < values.length ? values[index] : null;
        }
        for (int i = 0; i < columns.length; i++) {
            if (columns[i].equalsIgnoreCase(String.valueOf(column))) {
                return values[i];
            }
        }
        return null;
    }
}
