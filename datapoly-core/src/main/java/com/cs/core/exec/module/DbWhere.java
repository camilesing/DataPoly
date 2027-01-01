// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.exec.annotation.Comment;
import groovy.lang.Closure;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The conditions of {@link DbTable}: comparisons joined by AND, where {@code and { … }} / {@code or { … }}
 * nest a group of their own and {@code or()} makes the next comparison an OR. Every comparison has a
 * {@code boolean condition} overload that appends nothing when the flag is false — the {@code <if test=…>}
 * of the SQL template as a chain:
 * {@code db.table('user').where().eq('id', id, id != null).like('name', kw, kw != null).selectOne()}.
 * The chain is built here and run by {@link DbTable}; every value is a bound {@code ?} parameter, never
 * spelled into the SQL, and every column name is checked as a plain identifier.
 */
public class DbWhere<Self extends DbWhere<Self>> {

    /** A column or table name: letters, digits and underscores, optionally one dot (schema.table). */
    static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?");

    /** What a term is: a comparison, a nested group, or an ORDER BY / GROUP BY clause. */
    enum Kind { CONDITION, GROUP, ORDER_BY, GROUP_BY }

    /** One entry of the list. */
    static final class Term {
        final Kind kind;
        /** AND / OR, for a condition or a group: how it joins what came before. */
        final String connector;
        final String column;
        final String operator;
        final Object value;
        final List<?> values;
        final DbWhere<?> group;
        final String text;

        private Term(Kind kind, String connector, String column, String operator, Object value, List<?> values,
                     DbWhere group, String text) {
            this.kind = kind;
            this.connector = connector;
            this.column = column;
            this.operator = operator;
            this.value = value;
            this.values = values;
            this.group = group;
            this.text = text;
        }

        static Term condition(String connector, String column, String operator, Object value) {
            return new Term(Kind.CONDITION, connector, column, operator, value, null, null, null);
        }

        static Term condition(String connector, String column, String operator, List<?> values) {
            return new Term(Kind.CONDITION, connector, column, operator, null, values, null, null);
        }

        static Term group(String connector, DbWhere<?> where) {
            return new Term(Kind.GROUP, connector, null, null, null, null, where, null);
        }

        static Term clause(Kind kind, String text) {
            return new Term(kind, null, null, null, null, null, null, text);
        }
    }

    final List<Term> terms = new ArrayList<>();
    /** The connector of the next condition or group: AND unless {@link #or} was called. */
    private String next = "AND";

    /** Refuses a name that is not a plain identifier: nothing a script computes may reach the SQL as SQL. */
    static String identifier(String name, String what) {
        if (null == name || !IDENTIFIER.matcher(name).matches()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "db.table: not a valid " + what + " name (letters, digits, underscores, one optional dot): ["
                            + name + "]");
        }
        return name;
    }

    @SuppressWarnings("unchecked")
    private Self add(Term term) {
        terms.add(term);
        next = "AND";
        return (Self) this;
    }

    private Self compare(String column, String operator, Object value) {
        return add(Term.condition(next, identifier(column, "column"), operator, value));
    }

    // ---------------------------------------------------------------- connectors and groups

    /** The next comparison is joined with OR. */
    @Comment("comment.dbWhere.or")
    public Self or() {
        next = "OR";
        return (Self) this;
    }

    /** The next comparison is joined with AND (the default). */
    @Comment("comment.dbWhere.and")
    public Self and() {
        next = "AND";
        return (Self) this;
    }

    /** A nested group joined with AND: {@code and { eq('a', 1); eq('b', 2) }}. */
    @Comment("comment.dbWhere.andGroup")
    public Self and(Closure<?> body) {
        return group("AND", body);
    }

    /** A nested group joined with AND, given as a where built beforehand (the Java spelling of the closure). */
    public Self and(DbWhere<?> where) {
        return addGroup("AND", where);
    }

    /** A nested group joined with OR: {@code or { eq('a', 1); eq('b', 2) }}. */
    @Comment("comment.dbWhere.orGroup")
    public Self or(Closure<?> body) {
        return group("OR", body);
    }

    /** A nested group joined with OR, given as a where built beforehand. */
    public Self or(DbWhere<?> where) {
        return addGroup("OR", where);
    }

    @SuppressWarnings("unchecked")
    private Self addGroup(String connector, DbWhere<?> where) {
        if (null == where) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "db.table: a condition group is required");
        }
        terms.add(Term.group(connector, where));
        next = "AND";
        return (Self) this;
    }

    @SuppressWarnings("unchecked")
    private Self group(String connector, Closure<?> body) {
        if (null == body) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "db.table: a closure is required for a nested group");
        }
        DbWhere<?> nested = new DbWhere<>();
        // the closure's delegate is the nested where: eq()/and() inside resolve against it, the script's
        // own variables stay reachable through the owner. Whatever the closure answers is ignored — the
        // group is what it appended to its delegate, so a closure whose last line is an eq() does not
        // hand back that eq()'s chain in place of the group
        body.setDelegate(nested);
        body.setResolveStrategy(Closure.DELEGATE_FIRST);
        body.call();
        return addGroup(connector, nested);
    }

    // ---------------------------------------------------------------- comparisons

    @Comment("comment.dbWhere.eq")
    public Self eq(@Comment("comment.param.column") String column, @Comment("comment.param.paramValue") Object value) {
        return compare(column, "=", value);
    }

    /** Same, appended only when {@code condition} is true. */
    @Comment("comment.dbWhere.eq")
    public Self eq(String column, Object value, boolean condition) {
        return condition ? eq(column, value) : (Self) this;
    }

    @Comment("comment.dbWhere.ne")
    public Self ne(String column, Object value) {
        return compare(column, "<>", value);
    }

    @Comment("comment.dbWhere.ne")
    public Self ne(String column, Object value, boolean condition) {
        return condition ? ne(column, value) : (Self) this;
    }

    @Comment("comment.dbWhere.lt")
    public Self lt(String column, Object value) {
        return compare(column, "<", value);
    }

    @Comment("comment.dbWhere.lt")
    public Self lt(String column, Object value, boolean condition) {
        return condition ? lt(column, value) : (Self) this;
    }

    @Comment("comment.dbWhere.lte")
    public Self lte(String column, Object value) {
        return compare(column, "<=", value);
    }

    @Comment("comment.dbWhere.lte")
    public Self lte(String column, Object value, boolean condition) {
        return condition ? lte(column, value) : (Self) this;
    }

    @Comment("comment.dbWhere.gt")
    public Self gt(String column, Object value) {
        return compare(column, ">", value);
    }

    @Comment("comment.dbWhere.gt")
    public Self gt(String column, Object value, boolean condition) {
        return condition ? gt(column, value) : (Self) this;
    }

    @Comment("comment.dbWhere.gte")
    public Self gte(String column, Object value) {
        return compare(column, ">=", value);
    }

    @Comment("comment.dbWhere.gte")
    public Self gte(String column, Object value, boolean condition) {
        return condition ? gte(column, value) : (Self) this;
    }

    /** The value is matched as a pattern as it is: the script puts its own % in it. */
    @Comment("comment.dbWhere.like")
    public Self like(String column, Object value) {
        return compare(column, "LIKE", value);
    }

    @Comment("comment.dbWhere.like")
    public Self like(String column, Object value, boolean condition) {
        return condition ? like(column, value) : (Self) this;
    }

    @Comment("comment.dbWhere.notLike")
    public Self notLike(String column, Object value) {
        return compare(column, "NOT LIKE", value);
    }

    @Comment("comment.dbWhere.notLike")
    public Self notLike(String column, Object value, boolean condition) {
        return condition ? notLike(column, value) : (Self) this;
    }

    @Comment("comment.dbWhere.isNull")
    public Self isNull(String column) {
        return compare(column, "IS NULL", null);
    }

    @Comment("comment.dbWhere.isNull")
    public Self isNull(String column, boolean condition) {
        return condition ? isNull(column) : (Self) this;
    }

    @Comment("comment.dbWhere.isNotNull")
    public Self isNotNull(String column) {
        return compare(column, "IS NOT NULL", null);
    }

    @Comment("comment.dbWhere.isNotNull")
    public Self isNotNull(String column, boolean condition) {
        return condition ? isNotNull(column) : (Self) this;
    }

    /** A List of values (a single value is a list of one); an empty list matches nothing. */
    @Comment("comment.dbWhere.in")
    public Self in(String column, Object value) {
        return add(Term.condition(next, identifier(column, "column"), "IN", listOf(value)));
    }

    @Comment("comment.dbWhere.in")
    public Self in(String column, Object value, boolean condition) {
        return condition ? in(column, value) : (Self) this;
    }

    @Comment("comment.dbWhere.notIn")
    public Self notIn(String column, Object value) {
        return add(Term.condition(next, identifier(column, "column"), "NOT IN", listOf(value)));
    }

    @Comment("comment.dbWhere.notIn")
    public Self notIn(String column, Object value, boolean condition) {
        return condition ? notIn(column, value) : (Self) this;
    }

    private static List<?> listOf(Object value) {
        if (value instanceof List) {
            return (List<?>) value;
        }
        return null == value ? null : java.util.Collections.singletonList(value);
    }

    // ---------------------------------------------------------------- clauses

    @Comment("comment.dbWhere.orderBy")
    public Self orderBy(@Comment("comment.param.column") String column) {
        terms.add(Term.clause(Kind.ORDER_BY, identifier(column, "column") + " ASC"));
        return (Self) this;
    }

    /** Ascending or descending by name (ASC / DESC, case-insensitive). */
    @Comment("comment.dbWhere.orderBy")
    public Self orderBy(String column, @Comment("comment.param.sort") String sort) {
        terms.add(Term.clause(Kind.ORDER_BY, identifier(column, "column") + " " + direction(sort)));
        return (Self) this;
    }

    @Comment("comment.dbWhere.orderByDesc")
    public Self orderByDesc(String column) {
        terms.add(Term.clause(Kind.ORDER_BY, identifier(column, "column") + " DESC"));
        return (Self) this;
    }

    @Comment("comment.dbWhere.groupBy")
    public Self groupBy(String column) {
        terms.add(Term.clause(Kind.GROUP_BY, identifier(column, "column")));
        return (Self) this;
    }

    private static String direction(String sort) {
        String direction = null == sort ? "ASC" : sort.trim().toUpperCase(java.util.Locale.ROOT);
        if (!"ASC".equals(direction) && !"DESC".equals(direction)) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "db.table: the sort must be ASC or DESC, not [" + sort + "]");
        }
        return direction;
    }

    // ---------------------------------------------------------------- rendering

    /** The conditions as SQL text without the WHERE keyword, with the bound values collected in order. */
    String render(List<Object> bindings) {
        StringBuilder sql = new StringBuilder();
        boolean first = true;
        for (Term term : terms) {
            if (term.kind == Kind.CONDITION) {
                if (!first) {
                    sql.append(' ').append(term.connector).append(' ');
                }
                renderCondition(sql, term, bindings);
                first = false;
            } else if (term.kind == Kind.GROUP) {
                List<Object> nestedBindings = new ArrayList<>();
                String nested = term.group.render(nestedBindings);
                if (nested.isEmpty()) {
                    // an empty group contributes nothing, not even a connector
                    continue;
                }
                if (!first) {
                    sql.append(' ').append(term.connector).append(' ');
                }
                sql.append('(').append(nested).append(')');
                bindings.addAll(nestedBindings);
                first = false;
            }
        }
        return sql.toString();
    }

    private static void renderCondition(StringBuilder sql, Term term, List<Object> bindings) {
        if (("IN".equals(term.operator) || "NOT IN".equals(term.operator))
                && (null == term.values || term.values.isEmpty())) {
            // IN () is a syntax error everywhere. An empty IN matches nothing and an empty NOT IN matches
            // everything, said as a constant: IN (NULL) is unknown either way, so it could not stand for
            // the NOT IN
            sql.append("IN".equals(term.operator) ? "1 = 0" : "1 = 1");
            return;
        }
        sql.append(term.column).append(' ').append(term.operator);
        if (term.values != null || "IN".equals(term.operator) || "NOT IN".equals(term.operator)) {
            List<?> values = term.values;
            sql.append(" (");
            for (int i = 0; i < values.size(); i++) {
                sql.append(i == 0 ? "?" : ", ?");
                bindings.add(values.get(i));
            }
            sql.append(')');
            return;
        }
        if ("IS NULL".equals(term.operator) || "IS NOT NULL".equals(term.operator)) {
            return;
        }
        sql.append(" ?");
        bindings.add(term.value);
    }

    /** The GROUP BY clause and the ORDER BY clause, in that order, each with its keyword; empty when none. */
    String renderClauses() {
        StringBuilder sql = new StringBuilder();
        for (Kind kind : new Kind[]{Kind.GROUP_BY, Kind.ORDER_BY}) {
            StringBuilder list = new StringBuilder();
            for (Term term : terms) {
                if (term.kind == kind) {
                    if (list.length() > 0) {
                        list.append(", ");
                    }
                    list.append(term.text);
                }
            }
            if (list.length() > 0) {
                if (sql.length() > 0) {
                    sql.append(' ');
                }
                sql.append(kind == Kind.GROUP_BY ? "GROUP BY " : "ORDER BY ").append(list);
            }
        }
        return sql.toString();
    }

    /** Whether any comparison was appended (an empty group does not count). */
    boolean hasConditions() {
        return !render(new ArrayList<>()).isEmpty();
    }

    /** The conditions and the clauses as text, no values: for a test or a debug line. */
    @Override
    public String toString() {
        List<Object> bindings = new ArrayList<>();
        String clauses = renderClauses();
        return "DbWhere{" + render(bindings) + (clauses.isEmpty() ? "" : " " + clauses) + ", bindings=" + bindings.size() + "}";
    }
}
