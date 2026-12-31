// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.datatask;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.manager.EnglishMessages;
import org.junit.Assert;
import org.junit.Test;

/**
 * The read-only gate of the preview: what it lets through, what it refuses, and what the refusal
 * says. Everything here is decided on the statement as rendered; the engine-level tests in
 * {@link DataTaskJobEngineTest} cover that this really runs before the datasource is touched.
 */
public class DataTaskPreviewGuardTest {

    private static void passes(String sql) {
        DataTaskPreviewGuard.requireReadOnlyQuery(sql);
    }

    private static CommonException refused(String sql) {
        try {
            DataTaskPreviewGuard.requireReadOnlyQuery(sql);
        } catch (CommonException e) {
            Assert.assertEquals("statement: " + sql, ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            return e;
        }
        throw new AssertionError("expected the preview to refuse: " + sql);
    }

    // ------------------------------------------------------------------ accepted

    @Test
    public void selectAndWithAreTheQueriesThatPass() {
        passes("select 1");
        passes("SELECT * FROM t WHERE a = 1");
        passes("with a as (select 1) select * from a");
        passes("WITH RECURSIVE r(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM r WHERE n < 10) SELECT sum(n) FROM r");
    }

    @Test
    public void leadingWhitespaceCommentsAndParenthesesAreSkipped() {
        passes("   \n\t select 1");
        passes("-- header\n/* block */ select 1");
        // the same trivia SqlMeta.isQuerySQL skips: a parenthesized query is a query too
        passes("(select 1)");
        passes("((select 1) union (select 2))");
    }

    @Test
    public void theFirstKeywordIsReadCaseInsensitively() {
        passes("SeLeCt 1");
        passes("wItH a as (select 1) sElEcT * from a");

        CommonException refused = refused("dElEtE from t");
        Assert.assertTrue("the keyword is named as it was written: " + refused.getMessage(),
                mentions(refused, "datatask.preview.query.only", "dElEtE"));
    }

    @Test
    public void aHashIsNotSkippedAsAComment() {
        // only the MySQL/Hive family reads '#' as a comment; elsewhere what follows it is statement
        // text, so the scan must not jump over it and possibly miss a semicolon in there
        Assert.assertTrue(mentions(refused("# mysql style comment\nselect 1"),
                "datatask.preview.query.only", "# mysql style comment"));
        Assert.assertEquals("delete from t", DataTaskPreviewGuard.scan("select 1 # note; delete from t").tail);
        Assert.assertTrue(mentions(refused("select 1 # note; delete from t"),
                "datatask.preview.single.statement", "delete from t"));
        // without a semicolon behind it the hash is just text inside one query
        passes("select 1 -- note\n");
    }

    @Test
    public void aStatementMayEndWithASemicolonAndComments() {
        passes("select 1;");
        passes("select 1 ;");
        passes("select 1; -- done");
        passes("select 1;\n/* trailing block */");
    }

    @Test
    public void semicolonsInsideLiteralsAndIdentifiersAreNotSeparators() {
        passes("select * from t where a = 'x;y'");
        passes("select 'it''s;fine' from t");
        passes("select \"a;b\" from t");
        String backtick = String.valueOf((char) 96);
        passes("select " + backtick + "a;b" + backtick + " from t");
        // a backslash-escaped quote keeps the literal open, so the semicolon stays inside it
        passes("select 'a\\';b'");
        // ... and once that literal really closes, the statement after the semicolon is seen
        refused("select 'a\\'; b' ; delete from t");
    }

    @Test
    public void onlyTheFirstWordDecidesWhatElseIsRead() {
        // a write keyword later in the statement is just text
        passes("select 'update' as kind");
        passes("select * from update_log where action = 'delete'");
        refused("update select_log set read_at = now()");
    }

    // ------------------------------------------------------------------- refused

    @Test
    public void writesAndEverythingElseAreRefusedNamingTheStatementType() {
        String[] statements = {
            "update t set a = 1",
            "DELETE FROM t WHERE id = 1",
            "insert into t values (1)",
            "create table x (a int)",
            "drop table t",
            "truncate table t",
            "alter table t add column c int",
            "grant select on t to u",
            // read-only in a sense, but not SELECT/WITH: the rule is the first keyword, nothing finer
            "show tables",
            "explain select 1",
            "values (1)",
        };
        for (String statement : statements) {
            CommonException refused = refused(statement);
            String keyword = statement.split("[ (]")[0];
            Assert.assertTrue("statement: " + statement, mentions(refused, "datatask.preview.query.only", keyword));
        }
    }

    /**
     * Two writes that start with a word the rule admits. MySQL runs what is inside {@code /*! *&#47;},
     * so read as a plain comment {@code /*!INSERT ... *&#47; SELECT 1} started with SELECT; and
     * {@code SELECT ... INTO} creates a table on SQL Server or writes a file on MySQL. The INTO is
     * looked for at the statement's own level only: inside a subquery, a quoted identifier, a string or
     * a comment it is not a write.
     */
    @Test
    public void executableCommentsAndSelectIntoAreRefused() {
        Assert.assertTrue(mentions(refused("/*!INSERT INTO t (a)*/ SELECT 1"),
                "datatask.preview.query.only", "/*!INSERT INTO t (a)*/ SELECT 1"));
        Assert.assertTrue(mentions(refused(" /*! UPDATE t SET a = 1 */ SELECT 1"),
                "datatask.preview.query.only", "/*! UPDATE t SET a = 1 */ SELECT 1"));

        Assert.assertTrue(mentions(refused("SELECT * INTO t_copy FROM t"),
                "datatask.preview.query.into", "INTO t_copy FROM t"));
        Assert.assertTrue(mentions(refused("WITH c AS (SELECT 1 AS a) select c.a, 1 into t_copy from c"),
                "datatask.preview.query.into", "into t_copy from c"));
        Assert.assertTrue(mentions(refused("SELECT * FROM t INTO OUTFILE '/tmp/x'"),
                "datatask.preview.query.into", "INTO OUTFILE '/tmp/x'"));

        DataTaskPreviewGuard.requireReadOnlyQuery("SELECT 'into' AS x, `into` FROM t");
        DataTaskPreviewGuard.requireReadOnlyQuery("SELECT count(*) AS into_count FROM t -- into t2\n");
        DataTaskPreviewGuard.requireReadOnlyQuery("SELECT * FROM (SELECT 1 AS x INTO y) z");
    }

    @Test
    public void stackedStatementsAreRefused() {
        Assert.assertTrue(mentions(refused("select 1; delete from t where 1 = 1"),
                "datatask.preview.single.statement", "delete from t where 1 = 1"));
        Assert.assertTrue(mentions(refused("select 1; drop table t"),
                "datatask.preview.single.statement", "drop table t"));
        // a second semicolon is text after the first one as well
        Assert.assertTrue(mentions(refused("select 1;;"), "datatask.preview.single.statement", ";"));
        // comments in between do not hide the second statement
        Assert.assertTrue(mentions(refused("select 1 ; -- nothing to see\n drop table t"),
                "datatask.preview.single.statement", "drop table t"));
        Assert.assertTrue(mentions(refused("select 1 /* gap */ ; update t set a = 1"),
                "datatask.preview.single.statement", "update t set a = 1"));
    }

    @Test
    public void anUnclosedQuoteOrCommentIsRefusedRatherThanGuessedAt() {
        Assert.assertTrue(mentions(refused("select 'abc"), "datatask.preview.unbalanced", "'abc"));
        Assert.assertTrue(mentions(refused("select 1 /* open"), "datatask.preview.unbalanced", "/* open"));
        Assert.assertTrue(mentions(refused("select \"abc"), "datatask.preview.unbalanced", "\"abc"));
    }

    @Test
    public void theFirstKeywordMustBeAWholeWord() {
        refused("selectx from t");
        refused("withhold");
        refused("123");
        refused("-- only a comment");
        refused("");
        refused("   ");
    }

    @Test
    public void longOffendingTextIsAbbreviatedInTheMessage() {
        StringBuilder tail = new StringBuilder("delete from t where note = '");
        for (int i = 0; i < 200; i++) {
            tail.append('x');
        }
        tail.append("'");
        // behind a message source: without one the message is the bare key, always short, and the
        // length said nothing about the abbreviation
        EnglishMessages.run(() -> {
            String message = String.valueOf(refused("select 1; " + tail).getMessage());
            Assert.assertTrue("message: " + message, message.length() < 200);
            Assert.assertTrue("the abbreviated text is still named: " + message,
                    message.contains("delete from t where note = 'xxx"));
            Assert.assertFalse("the whole offending text is not echoed", message.contains(tail.toString()));
        });
    }

    @Test
    public void theScanReportsWhatItFound() {
        DataTaskPreviewGuard.Scan scan = DataTaskPreviewGuard.scan("/* c */ (select 'a;b') ; -- x\n delete from t");
        Assert.assertEquals("select", scan.keyword);
        Assert.assertEquals("delete from t", scan.tail);
        Assert.assertEquals(-1, scan.unterminatedAt);

        scan = DataTaskPreviewGuard.scan("\n  WITH a AS (SELECT 1) SELECT * FROM a");
        Assert.assertEquals("WITH", scan.keyword);
        Assert.assertNull(scan.tail);
        Assert.assertEquals(-1, scan.unterminatedAt);

        scan = DataTaskPreviewGuard.scan("select 'never closed");
        Assert.assertEquals("select", scan.keyword);
        Assert.assertNull(scan.tail);
        Assert.assertEquals(7, scan.unterminatedAt);
    }

    @Test
    public void messagesComeFromTheBundlesAndNameTheOffendingPart() {
        EnglishMessages.run(() -> {
            Assert.assertEquals("preview runs read-only queries only: the statement must start with"
                            + " SELECT or WITH, but this one starts with update",
                    refused("update t set a = 1").getMessage());
            Assert.assertEquals("preview runs a single statement only: remove the text after the first"
                            + " semicolon (delete from t)",
                    refused("select 1; delete from t").getMessage());
            Assert.assertEquals("preview runs a single complete statement only: a quote or comment in the"
                            + " SQL is never closed (near 'abc)",
                    refused("   select 'abc").getMessage());
            // nothing to name a type with: the start of the statement is quoted instead
            Assert.assertEquals("preview runs read-only queries only: the statement must start with"
                            + " SELECT or WITH, but this one starts with 123",
                    refused("123").getMessage());
        });
    }

    /**
     * Without a container the message is the key itself and nothing more can be asked of it; behind
     * a message source it is the resolved text, which must then carry the argument. The exact wording
     * is asserted through the real bundle in {@link #messagesComeFromTheBundlesAndNameTheOffendingPart()}.
     */
    private static boolean mentions(CommonException e, String key, String argument) {
        String message = String.valueOf(e.getMessage());
        return message.equals(key) || (message.contains(argument) && !message.equals(key));
    }
}
