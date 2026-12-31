// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.datatask;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import org.apache.commons.lang3.StringUtils;

/**
 * Read-only gate of the synchronous preview. A preview is documented as a dry run, so only a single
 * read-only query may pass: the statement must start with {@code SELECT} or {@code WITH} (a CTE),
 * and nothing may follow its first top-level semicolon. Without this gate a definition whose SQL is
 * an UPDATE or DELETE was executed and committed by the preview as faithfully as by a real run, which
 * handed a user holding only the execute permission a way to write the business database.
 *
 * <p>The verdict is taken on the statement as it will be sent — after the dynamic tags and
 * {@code ${}} resolved — because that, not the authored text, is what the database would execute.
 * Leading whitespace, comments and parentheses are skipped the way {@code SqlMeta#isQuerySQL} skips
 * them, so {@code (select ...)} and a {@code --} or block-commented header still read as a query.
 * Quotes and comments are tracked while looking for the semicolon, and a statement whose quote or
 * comment never closes is refused rather than guessed at. Dollar-quoted strings are not understood: a semicolon inside
 * one is reported as a second statement, which refuses the preview instead of letting something
 * through.</p>
 */
final class DataTaskPreviewGuard {

    /** Longest fragment of offending text an error message quotes. */
    private static final int SNIPPET_LENGTH = 60;

    private DataTaskPreviewGuard() {
    }

    /**
     * @throws CommonException ERROR_INVALID_ARGUMENT naming the offending statement type, the text
     *         after the first semicolon, or the unclosed quote or comment
     */
    static void requireReadOnlyQuery(String sql) {
        // indices reported by the scan refer to this trimmed text, not to the statement as authored
        String text = StringUtils.trimToEmpty(sql);
        Scan scan = scan(text);
        if (!"SELECT".equalsIgnoreCase(scan.keyword) && !"WITH".equalsIgnoreCase(scan.keyword)) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "datatask.preview.query.only",
                    snippet(StringUtils.defaultIfBlank(scan.keyword, text)));
        }
        if (scan.intoAt >= 0) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "datatask.preview.query.into", snippet(text.substring(scan.intoAt)));
        }
        if (null != scan.tail) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "datatask.preview.single.statement", snippet(scan.tail));
        }
        if (scan.unterminatedAt >= 0) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "datatask.preview.unbalanced", snippet(text.substring(scan.unterminatedAt)));
        }
    }

    /** What one pass over a statement found. */
    static final class Scan {
        /** First word after the leading trivia; empty when the statement starts with anything else. */
        final String keyword;
        /** Text after the first top-level semicolon, trivia skipped; null when the statement is single. */
        final String tail;
        /** Where an unclosed quote or comment starts; -1 when every one of them closed. */
        final int unterminatedAt;
        /**
         * Where a top-level {@code INTO} of a SELECT or WITH statement starts; -1 when there is none.
         * {@code SELECT ... INTO new_table} creates a table on SQL Server, {@code INTO OUTFILE} writes a
         * file on MySQL: both are writes behind a statement that starts with SELECT.
         */
        final int intoAt;

        Scan(String keyword, String tail, int unterminatedAt) {
            this(keyword, tail, unterminatedAt, -1);
        }

        Scan(String keyword, String tail, int unterminatedAt, int intoAt) {
            this.keyword = keyword;
            this.tail = tail;
            this.unterminatedAt = unterminatedAt;
            this.intoAt = intoAt;
        }
    }

    static Scan scan(String sql) {
        int length = sql.length();
        int i = 0;
        while (i < length) {
            if (isTrivia(sql, i)) {
                int end = triviaEnd(sql, i);
                if (end < 0) {
                    return new Scan("", null, i);
                }
                i = end;
                continue;
            }
            break;
        }
        int wordStart = i;
        while (i < length && isWordChar(sql.charAt(i))) {
            i++;
        }
        String keyword = sql.substring(wordStart, i);

        // parentheses are tracked so that INTO counts only at the statement's own level, not inside a
        // subquery; a stray closing parenthesis never pushes the depth below zero
        int depth = 0;
        int intoAt = -1;
        while (i < length) {
            char c = sql.charAt(i);
            if ('(' == c) {
                depth++;
                i++;
                continue;
            }
            if (')' == c) {
                depth = Math.max(0, depth - 1);
                i++;
                continue;
            }
            if ('\'' == c || '"' == c || '`' == c) {
                int end = quotedEnd(sql, i);
                if (end < 0) {
                    return new Scan(keyword, null, i, intoAt);
                }
                i = end;
                continue;
            }
            if (isTrivia(sql, i)) {
                int end = triviaEnd(sql, i);
                if (end < 0) {
                    return new Scan(keyword, null, i, intoAt);
                }
                i = end;
                continue;
            }
            if (';' == c) {
                String rest = restAfter(sql, i + 1);
                // nothing but trivia behind the semicolon: the statement simply ends there
                return new Scan(keyword, rest.isEmpty() ? null : rest, -1, intoAt);
            }
            if (0 == depth && isWordChar(c)) {
                int at = i;
                while (i < length && isWordChar(sql.charAt(i))) {
                    i++;
                }
                if (-1 == intoAt && "INTO".regionMatches(true, 0, sql, at, i - at)) {
                    intoAt = at;
                }
                continue;
            }
            i++;
        }
        return new Scan(keyword, null, -1, intoAt);
    }

    /**
     * Index just past a quoted region (string literal or quoted identifier) starting at {@code index},
     * or -1 when it never closes. A quote inside is written twice; a backslash escapes the next
     * character in string literals, the way the MySQL/Hive family reads them and the way
     * {@code SqlLiteralInliner} reads them — never in a backtick identifier, which only knows doubling.
     */
    private static int quotedEnd(String sql, int index) {
        char quote = sql.charAt(index);
        boolean backslashEscapes = '`' != quote;
        int i = index + 1;
        while (i < sql.length()) {
            char c = sql.charAt(i);
            if (backslashEscapes && '\\' == c && i + 1 < sql.length()) {
                i += 2;
                continue;
            }
            if (quote == c) {
                if (i + 1 < sql.length() && quote == sql.charAt(i + 1)) {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        return -1;
    }

    /** Whitespace, an opening parenthesis, or a comment at {@code index}; a quote is not trivia. */
    private static boolean isTrivia(String sql, int index) {
        char c = sql.charAt(index);
        return Character.isWhitespace(c) || c == '(' || isLineComment(sql, index) || isBlockComment(sql, index);
    }

    /**
     * Index just past the trivia starting at {@code index}, or -1 when a comment never closes. An
     * opening parenthesis is skipped one character at a time so that {@code (() ...} is trivia too.
     */
    private static int triviaEnd(String sql, int index) {
        char c = sql.charAt(index);
        if (Character.isWhitespace(c) || c == '(') {
            return index + 1;
        }
        if (isLineComment(sql, index)) {
            int lineEnd = sql.indexOf('\n', index);
            return lineEnd < 0 ? sql.length() : lineEnd + 1;
        }
        int blockEnd = sql.indexOf("*/", index + 2);
        return blockEnd < 0 ? -1 : blockEnd + 2;
    }

    /**
     * What follows a top-level semicolon once its own leading trivia is skipped: empty when the
     * statement simply ends there. Quotes past the semicolon are not parsed — anything at all after it
     * is a second statement, whatever it is made of.
     */
    private static String restAfter(String sql, int index) {
        int length = sql.length();
        int i = index;
        while (i < length) {
            char c = sql.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (isLineComment(sql, i)) {
                int lineEnd = sql.indexOf('\n', i);
                i = lineEnd < 0 ? length : lineEnd + 1;
            } else if (isBlockComment(sql, i)) {
                int blockEnd = sql.indexOf("*/", i + 2);
                if (blockEnd < 0) {
                    return sql.substring(i);
                }
                i = blockEnd + 2;
            } else {
                break;
            }
        }
        return sql.substring(i);
    }

    /**
     * {@code --} to the end of the line — the one line comment every engine agrees on.
     * {@code #} is deliberately not one here: only the MySQL/Hive family reads it as a comment, and
     * on the other engines the text after it belongs to the statement, so skipping it could hide a
     * semicolon from this scan. A definition headed by a {@code #} comment is refused with a message
     * that shows it; {@code --} costs nothing to use instead.
     */
    private static boolean isLineComment(String sql, int index) {
        return sql.startsWith("--", index);
    }

    /**
     * {@code /*} to {@code *&#47;} — but not MySQL's executable comment {@code /*! ... *&#47;}: the server
     * runs what is written inside it, so it is not trivia here. A statement opening with one reads as
     * starting with something other than SELECT or WITH and is refused.
     */
    private static boolean isBlockComment(String sql, int index) {
        return sql.startsWith("/*", index) && !sql.startsWith("/*!", index);
    }

    private static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private static String snippet(String text) {
        return StringUtils.abbreviate(StringUtils.trimToEmpty(text), SNIPPET_LENGTH);
    }
}
