// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.exec.annotation.Comment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One table of the API's datasource, built by {@code db.table(name)}: a {@link DbWhere} of conditions and
 * clauses, and the statements that run over it — {@link #select}, {@link #selectOne}, {@link #count},
 * {@link #exists}, {@link #page}, {@link #insert}, {@link #batchInsert}, {@link #update}, {@link #delete},
 * and {@link #save} — the insert-or-update by primary key.
 * The SQL is assembled here and run by the {@code db} module: the same JdbcTemplate, the same debug records
 * and the same print-sql-log lines as {@code db.selectAll} and friends. Values are bound as {@code ?};
 * the table name and every column name are checked as plain identifiers, so a script cannot spell SQL
 * into them. A chain is built and may be run more than once; the conditions do not change when it runs.
 */
public class DbTable extends DbWhere<DbTable> {

    /** How the db module runs what the chain built: the module itself, package-private. */
    interface Runner {
        List<Map<String, Object>> query(String sql, List<Object> bindings, String method);

        Object queryValue(String sql, List<Object> bindings, String method);

        int write(String sql, List<Object> bindings, String method);

        /** One statement over rows of values: the true batch, atomic in one transaction. */
        int batch(String sql, List<Object[]> rows, String method);

        Map<String, Object> insert(String sql, List<Object> bindings, String method);

        /** A page: the request's apiPageNum/apiPageSize when page and size are null, the named ones otherwise. */
        List<Map<String, Object>> page(String sql, List<Object> bindings, Long pageNumber, Long size, String method);

        /**
         * The columns of the table's primary key in the database's own declaration, in key order; empty when the
         * table has none. The runner reads them once per table and pool and caches them.
         */
        String[] primaryKeys(String table);
    }

    private final String table;
    private final Runner runner;

    DbTable(String table, Runner runner) {
        this.table = identifier(table, "table");
        this.runner = runner;
    }

    /** The table as it was named, checked. */
    public String getTable() {
        return table;
    }

    /**
     * The conditions of this table; the chain continues on it ({@code db.table('t').where().eq(…)}) — this.
     * Spelled as a method because that is how the chain reads; it answers the table itself.
     */
    /**
     * A fresh condition chain on this table — fresh, so the chains a script builds off one table do not
     * accumulate each other's conditions: {@code def t = db.table('user'); t.where().eq('a', 1).select();
     * t.where().eq('b', 2).select()} runs two independent statements. The chain this is called on keeps
     * its own conditions.
     */
    @Comment("comment.dbTable.where")
    public DbTable where() {
        return new DbTable(table, runner);
    }

    // ---------------------------------------------------------------- reads

    private String selectSql(String columns, List<Object> bindings) {
        StringBuilder sql = new StringBuilder("SELECT ").append(columns).append(" FROM ").append(table);
        String where = render(bindings);
        if (!where.isEmpty()) {
            sql.append(" WHERE ").append(where);
        }
        String clauses = renderClauses();
        if (!clauses.isEmpty()) {
            sql.append(' ').append(clauses);
        }
        return sql.toString();
    }

    /** Every row of the given columns (* when none is given) that matches the conditions. */
    @Comment("comment.dbTable.select")
    public List<Map<String, Object>> select(@Comment("comment.param.columns") String... columns) {
        List<Object> bindings = new ArrayList<>();
        String sql = selectSql(columnList(columns), bindings);
        return runner.query(sql, bindings, "db.table.select");
    }

    /** The first row that matches, null when none does. */
    @Comment("comment.dbTable.selectOne")
    public Map<String, Object> selectOne(@Comment("comment.param.columns") String... columns) {
        List<Object> bindings = new ArrayList<>();
        String sql = selectSql(columnList(columns), bindings);
        List<Map<String, Object>> rows = runner.query(sql, bindings, "db.table.selectOne");
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** The number of rows that match (the chain's GROUP BY / ORDER BY do not apply to a count). */
    @Comment("comment.dbTable.count")
    public Integer count() {
        List<Object> bindings = new ArrayList<>();
        Object value = runner.queryValue("SELECT COUNT(*) FROM " + table + whereClause(bindings), bindings,
                "db.table.count");
        return null == value ? 0 : ((Number) value).intValue();
    }

    /** Whether a row matches: stops at the first one, no count. */
    @Comment("comment.dbTable.exists")
    public boolean exists() {
        List<Object> bindings = new ArrayList<>();
        String sql = "SELECT 1 FROM " + table + whereClause(bindings);
        Object value = runner.queryValue(sql, bindings, "db.table.exists");
        return null != value;
    }

    private String whereClause(List<Object> bindings) {
        String where = render(bindings);
        return where.isEmpty() ? "" : " WHERE " + where;
    }

    /** A page of the matching rows, by the request's apiPageNum/apiPageSize. */
    @Comment("comment.dbTable.page")
    public List<Map<String, Object>> page(@Comment("comment.param.columns") String... columns) {
        List<Object> bindings = new ArrayList<>();
        String sql = selectSql(columnList(columns), bindings);
        return runner.page(sql, bindings, null, null, "db.table.page");
    }

    /** A page of the matching rows, by the page and size the script names (counting from 1). */
    @Comment("comment.dbTable.pageManual")
    public List<Map<String, Object>> page(long pageNumber, long size, @Comment("comment.param.columns") String... columns) {
        List<Object> bindings = new ArrayList<>();
        String sql = selectSql(columnList(columns), bindings);
        return runner.page(sql, bindings, pageNumber, size, "db.table.page");
    }

    private static String columnList(String[] columns) {
        if (null == columns || columns.length == 0) {
            return "*";
        }
        StringBuilder list = new StringBuilder();
        for (String column : columns) {
            if (list.length() > 0) {
                list.append(", ");
            }
            list.append(identifier(column, "column"));
        }
        return list.toString();
    }

    // ---------------------------------------------------------------- writes

    /**
     * Inserts one row: the map's keys are the columns, its values the bound values; the generated keys
     * come back as {@code db.insert} answers them. The keys are the map's iteration order.
     */
    @Comment("comment.dbTable.insert")
    public Map<String, Object> insert(@Comment("comment.param.row") Map<String, Object> row) {
        return insert(row, null);
    }

    /** Same, asking the driver for the generated key of the named column (some drivers need the name). */
    @Comment("comment.dbTable.insert")
    public Map<String, Object> insert(@Comment("comment.param.row") Map<String, Object> row,
                                      @Comment("comment.param.primary") String primary) {
        if (null == row || row.isEmpty()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "db.table.insert: a row with at least one column is required");
        }
        List<Object> bindings = new ArrayList<>(row.values());
        String sql = "INSERT INTO " + table + " (" + columns(row) + ") VALUES ("
                + placeholders(row.size()) + ")";
        return runner.insert(sql, bindings, "db.table.insert");
    }

    /** One statement over many rows — the true batch, atomic in one transaction; every row names the same columns. */
    @Comment("comment.dbTable.batchInsert")
    public int batchInsert(@Comment("comment.param.rows") List<Map<String, Object>> rows) {
        if (null == rows || rows.isEmpty()) {
            return 0;
        }
        Map<String, Object> first = rows.get(0);
        if (null == first || first.isEmpty()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "db.table.batchInsert: a row with at least one column is required");
        }
        String sql = "INSERT INTO " + table + " (" + columns(first) + ") VALUES ("
                + placeholders(first.size()) + ")";
        List<Object[]> batch = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Object[] values = new Object[first.size()];
            int i = 0;
            for (String column : first.keySet()) {
                values[i++] = null == row ? null : row.get(column);
            }
            batch.add(values);
        }
        return runner.batch(sql, batch, "db.table.batchInsert");
    }

    private static String columns(Map<String, Object> row) {
        StringBuilder list = new StringBuilder();
        for (String column : row.keySet()) {
            if (list.length() > 0) {
                list.append(", ");
            }
            list.append(identifier(column, "column"));
        }
        return list.toString();
    }

    private static String placeholders(int count) {
        StringBuilder list = new StringBuilder();
        for (int i = 0; i < count; i++) {
            list.append(i == 0 ? "?" : ", ?");
        }
        return list.toString();
    }

    /**
     * Updates the matching rows with the map's values. Without the conditions the statement updates nothing —
     * an update of the whole table has to say so with {@code where().eq(primary, value)} or a {@code where()}
     * that is explicitly left empty by {@code update(row, true)}'s {@code all} spelling below. Blank values
     * (null, and empty strings unless {@code updateBlank} is true) are left out of the SET clause.
     */
    @Comment("comment.dbTable.update")
    public int update(@Comment("comment.param.row") Map<String, Object> row) {
        return update(row, false);
    }

    /** Same; {@code updateBlank} true also writes null and empty values. */
    @Comment("comment.dbTable.update")
    public int update(@Comment("comment.param.row") Map<String, Object> row,
                      @Comment("comment.param.updateBlank") boolean updateBlank) {
        if (null == row || row.isEmpty()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "db.table.update: a row with at least one column is required");
        }
        if (!hasConditions()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "db.table.update: no condition — an update of the whole table is refused; add where().eq(...) or use db.update(sql) on purpose");
        }
        List<Object> bindings = new ArrayList<>();
        StringBuilder sql = new StringBuilder("UPDATE ").append(table).append(" SET ");
        boolean any = false;
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            Object value = entry.getValue();
            if (!updateBlank && isBlank(value)) {
                continue;
            }
            if (any) {
                sql.append(", ");
            }
            sql.append(identifier(entry.getKey(), "column")).append(" = ?");
            bindings.add(value);
            any = true;
        }
        if (!any) {
            return 0;
        }
        sql.append(whereClause(bindings));
        return runner.write(sql.toString(), bindings, "db.table.update");
    }

    private static boolean isBlank(Object value) {
        return null == value || (value instanceof String && ((String) value).trim().isEmpty());
    }

    /**
     * Inserts the row, or updates it when a row with the same primary key exists (round 3, A2). The key column is
     * the one named, else the database's own declaration of the table's primary key (read once per table and
     * pool); a composite key, or a table without one when no column is named, is refused. The row must carry the
     * key's value (its spelling may differ in case from the database's): the update writes the other columns
     * (blanks skipped, like {@link #update}), the insert the whole row. A concurrent insert that wins the race
     * between the lookup and the insert turns the insert into one update. The chain's conditions do not apply — a
     * save looks the row up by its key. Answers {@code [action: insert|update, key: <the key's value>, rows: n]}.
     */
    @Comment("comment.dbTable.save")
    public Map<String, Object> save(@Comment("comment.param.row") Map<String, Object> row,
                                    @Comment("comment.param.primary") String primary) {
        if (null == row || row.isEmpty()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "db.table.save: a row with at least one column is required");
        }
        if (hasConditions()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "db.table.save: no condition — a save looks the row up by its primary key, the chain's conditions do not apply");
        }
        String keyColumn = null == primary ? null : identifier(primary, "column");
        if (null == keyColumn) {
            String[] declared = runner.primaryKeys(table);
            if (1 != declared.length) {
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "db.table.save: " + table
                        + (0 == declared.length ? " declares no primary key" : " declares a composite primary key ("
                        + String.join(", ", declared) + ")")
                        + "; name one column to save by: save(row, 'id')");
            }
            keyColumn = declared[0];
        }
        String rowKey = null;
        for (String column : row.keySet()) {
            if (null != column && column.equalsIgnoreCase(keyColumn)) {
                rowKey = column;
                break;
            }
        }
        if (null == rowKey || isBlank(row.get(rowKey))) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "db.table.save: the row needs a value for the primary key column [" + keyColumn + "]");
        }
        Object keyValue = row.get(rowKey);
        if (existsByKey(keyColumn, keyValue)) {
            return answer("update", keyValue, updateByKey(changes(row, rowKey), keyColumn, keyValue));
        }
        try {
            insertRow(row, keyColumn);
            return answer("insert", keyValue, 1);
        } catch (DataIntegrityViolationException e) {
            // a rival inserted the same key between the lookup and the insert: one update instead
            if (!isDuplicateKey(e)) {
                throw e;
            }
            return answer("update", keyValue, updateByKey(changes(row, rowKey), keyColumn, keyValue));
        }
    }

    /** Same with the database's declared primary key. */
    @Comment("comment.dbTable.save")
    public Map<String, Object> save(@Comment("comment.param.row") Map<String, Object> row) {
        return save(row, null);
    }

    /** Whether a row holds the key value — the chain's conditions do not take part. */
    protected boolean existsByKey(String keyColumn, Object keyValue) {
        Object found = runner.queryValue("SELECT 1 FROM " + table + " WHERE " + keyColumn + " = ?",
                new ArrayList<>(java.util.Collections.singletonList(keyValue)), "db.table.save");
        return null != found;
    }

    /** The insert of a save: the whole row, the key column named for the driver. */
    protected Map<String, Object> insertRow(Map<String, Object> row, String keyColumn) {
        return insert(row, keyColumn);
    }

    /** The update of a save: the given columns against the key value, blanks skipped. */
    protected int updateByKey(Map<String, Object> changes, String keyColumn, Object keyValue) {
        List<Object> bindings = new ArrayList<>();
        StringBuilder sql = new StringBuilder("UPDATE ").append(table).append(" SET ");
        boolean any = false;
        for (Map.Entry<String, Object> entry : changes.entrySet()) {
            if (isBlank(entry.getValue())) {
                continue;
            }
            if (any) {
                sql.append(", ");
            }
            sql.append(identifier(entry.getKey(), "column")).append(" = ?");
            bindings.add(entry.getValue());
            any = true;
        }
        if (!any) {
            return 0;
        }
        sql.append(" WHERE ").append(keyColumn).append(" = ?");
        bindings.add(keyValue);
        return runner.write(sql.toString(), bindings, "db.table.save");
    }

    private static Map<String, Object> changes(Map<String, Object> row, String rowKey) {
        Map<String, Object> changes = new LinkedHashMap<>(row);
        changes.remove(rowKey);
        return changes;
    }

    private static Map<String, Object> answer(String action, Object key, int rows) {
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("action", action);
        answer.put("key", key);
        answer.put("rows", rows);
        return answer;
    }

    /** Whether a data-integrity failure is a duplicate of a key: Spring's translation, or the SQLState the drivers use. */
    static boolean isDuplicateKey(DataIntegrityViolationException e) {
        if (e instanceof DuplicateKeyException) {
            return true;
        }
        Throwable cause = e.getCause();
        while (null != cause && !(cause instanceof SQLException)) {
            cause = cause.getCause();
        }
        if (cause instanceof SQLException) {
            SQLException sql = (SQLException) cause;
            return "23505".equals(sql.getSQLState()) || 1062 == sql.getErrorCode();
        }
        return false;
    }

    /** Deletes the matching rows; without a condition the statement is refused, like {@link #update}. */
    @Comment("comment.dbTable.delete")
    public int delete() {
        if (!hasConditions()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "db.table.delete: no condition — a delete of the whole table is refused; add where().eq(...) or use db.delete(sql) on purpose");
        }
        List<Object> bindings = new ArrayList<>();
        return runner.write("DELETE FROM " + table + whereClause(bindings), bindings, "db.table.delete");
    }

    @Override
    public String toString() {
        return "DbTable{" + table + " " + super.toString() + "}";
    }
}
