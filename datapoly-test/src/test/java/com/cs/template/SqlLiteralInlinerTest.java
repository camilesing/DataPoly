// Use of this source code is governed by a BSD-style license
package com.cs.template;

import org.junit.*;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.*;

public class SqlLiteralInlinerTest {

    /** The portable spelling every engine parses: the default of {@code XmlSqlTemplate#processInlined}. */
    private static final SqlLiteralInliner STANDARD = new SqlLiteralInliner();
    /** The MaxCompute/Hive spelling, where a backslash is an escape character. */
    private static final SqlLiteralInliner MAX_COMPUTE = new SqlLiteralInliner.MaxCompute();

    private static List<Object> values(Object... values) {
        return new ArrayList<>(Arrays.asList(values));
    }

    private static List<String> names(String... names) {
        return new ArrayList<>(Arrays.asList(names));
    }

    // ------------------------------------------------------------- standard spelling

    @Test
    public void literalsAreTypedAndEscaped() {
        Assert.assertEquals("NULL", STANDARD.literal(null, "p"));
        Assert.assertEquals("'abc'", STANDARD.literal("abc", "p"));
        // a quote inside a value is written twice: the form PostgreSQL, Oracle and DB2 read back
        Assert.assertEquals("'O''Brien'", STANDARD.literal("O'Brien", "p"));
        // a backslash is an ordinary character, it is left exactly as it was
        Assert.assertEquals("'a\\b'", STANDARD.literal("a\\b", "p"));
        Assert.assertEquals("'导出'", STANDARD.literal("导出", "p"));
        Assert.assertEquals("''", STANDARD.literal("", "p"));
        Assert.assertEquals("42", STANDARD.literal(42L, "p"));
        Assert.assertEquals("TRUE", STANDARD.literal(Boolean.TRUE, "p"));
        Assert.assertEquals("FALSE", STANDARD.literal(Boolean.FALSE, "p"));
        Assert.assertEquals("1.50", STANDARD.literal(new BigDecimal("1.50"), "p"));
        Assert.assertEquals("10000000000", STANDARD.literal(1.0E10D, "p"));
    }

    @Test
    public void aQuoteIsDoubledThePortableWay() {
        Assert.assertEquals("'O''Reilly'", STANDARD.literal("O'Reilly", "p"));
        Assert.assertEquals("'it''s ''twice'''", STANDARD.literal("it's 'twice'", "p"));
        // an apostrophe at both ends still yields one closed literal
        Assert.assertEquals("'''quoted'''", STANDARD.literal("'quoted'", "p"));
    }

    @Test
    public void backslashesAreLeftAsTheyAre() {
        // under standard_conforming_strings none of these is an escape sequence, so none is rewritten
        Assert.assertEquals("'C:\\new\\dir'", STANDARD.literal("C:\\new\\dir", "p"));
        Assert.assertEquals("'a\\\\b'", STANDARD.literal("a\\\\b", "p"));
        Assert.assertEquals("'trailing\\'", STANDARD.literal("trailing\\", "p"));
        Assert.assertEquals("'%_\\'", STANDARD.literal("%_\\", "p"));
    }

    @Test
    public void quotesAndBackslashesInOneValueAreHandledIndependently() {
        // one backslash stays one backslash, one quote becomes two: neither interferes with the other
        Assert.assertEquals("'a\\''b'", STANDARD.literal("a\\'b", "p"));
        // the value is backslash + n + quote: one backslash stays, the quote is doubled, the literal closes
        Assert.assertEquals("x = '\\n'''",
                STANDARD.inline("x = ?", values("\\n'"), names("v")));
    }

    @Test
    public void valuesWithoutALiteralFormAreRefusedByName() {
        try {
            STANDARD.literal(Double.NaN, "ratio");
            Assert.fail("expected ParameterInliningException");
        } catch (ParameterInliningException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("ratio"));
        }
        try {
            STANDARD.literal(Arrays.asList(1, 2), "ids");
            Assert.fail("expected ParameterInliningException");
        } catch (ParameterInliningException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("ids"));
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("foreach"));
        }
        try {
            STANDARD.literal(new HashMap<String, Object>(), "filter");
            Assert.fail("expected ParameterInliningException");
        } catch (ParameterInliningException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("filter"));
        }
    }

    @Test
    public void placeholdersAreReplacedInOrder() {
        String sql = STANDARD.inline("select * from t where a = ? and b = ? and a > ?",
                values(1L, "x'y", null), names("a", "b", "c"));
        Assert.assertEquals("select * from t where a = 1 and b = 'x''y' and a > NULL", sql);
    }

    // ------------------------------------------------------------ MaxCompute spelling

    @Test
    public void maxComputeKeepsItsBackslashEscapes() {
        Assert.assertEquals("NULL", MAX_COMPUTE.literal(null, "p"));
        // the spelling MaxCompute and the Hive family read: a backslash escapes itself and a quote
        Assert.assertEquals("'O\\'Brien'", MAX_COMPUTE.literal("O'Brien", "p"));
        Assert.assertEquals("'a\\\\b'", MAX_COMPUTE.literal("a\\b", "p"));
        Assert.assertEquals("'导出'", MAX_COMPUTE.literal("导出", "p"));
        Assert.assertEquals("''", MAX_COMPUTE.literal("", "p"));
        Assert.assertEquals("42", MAX_COMPUTE.literal(42L, "p"));
        Assert.assertEquals("TRUE", MAX_COMPUTE.literal(Boolean.TRUE, "p"));
        Assert.assertEquals("FALSE", MAX_COMPUTE.literal(Boolean.FALSE, "p"));
        Assert.assertEquals("1.50", MAX_COMPUTE.literal(new BigDecimal("1.50"), "p"));
        Assert.assertEquals("10000000000", MAX_COMPUTE.literal(1.0E10D, "p"));
    }

    @Test
    public void maxComputeEscapesQuotesAndBackslashesInOneValue() {
        // a backslash before a quote: escaped for itself, then the quote is escaped on its own
        Assert.assertEquals("'O\\\\\\'Reilly'", MAX_COMPUTE.literal("O\\'Reilly", "p"));
        Assert.assertEquals("'a\\\\\\'b'", MAX_COMPUTE.literal("a\\'b", "p"));
    }

    @Test
    public void maxComputePlacesItsEscapedLiteralsInOrder() {
        String sql = MAX_COMPUTE.inline("select * from t where a = ? and b = ? and a > ?",
                values(1L, "x'y", null), names("a", "b", "c"));
        Assert.assertEquals("select * from t where a = 1 and b = 'x\\'y' and a > NULL", sql);
    }

    @Test
    public void maxComputeRefusesWhatTheStandardInlinerRefuses() {
        try {
            MAX_COMPUTE.literal(Double.NaN, "ratio");
            Assert.fail("expected ParameterInliningException");
        } catch (ParameterInliningException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("ratio"));
        }
        try {
            MAX_COMPUTE.literal(Arrays.asList(1, 2), "ids");
            Assert.fail("expected ParameterInliningException");
        } catch (ParameterInliningException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("ids"));
        }
        assertRefused(MAX_COMPUTE, "select ?, ? from t", values("only-one"), names("a"), "more '?'");
        assertRefused(MAX_COMPUTE, "select ? from t", values("a", "b"), names("a", "b"), "1 '?'");
    }

    @Test
    public void bothSpellingsRefuseANulCharacterWithTheSameMessage() {
        for (SqlLiteralInliner inliner : Arrays.asList(STANDARD, MAX_COMPUTE)) {
            try {
                inliner.literal("a\0b", "payload");
                Assert.fail("expected ParameterInliningException from " + inliner.getClass().getSimpleName());
            } catch (ParameterInliningException e) {
                Assert.assertTrue(e.getMessage(), e.getMessage().contains("NUL"));
                Assert.assertEquals(STANDARD.getClass() + " vs " + inliner.getClass(),
                        "a parameter value carries a NUL character, which cannot be represented in a text statement",
                        e.getMessage());
            }
        }
    }

    @Test
    public void nonStringScalarsReadTheSameThroughBothInliners() {
        List<Object> scalars = Arrays.asList(null, Boolean.TRUE, Boolean.FALSE, new BigDecimal("1.50"),
                new BigInteger("123456789012345"), (byte) 7, (short) 300, 42, 42L, 1.5F, 1.0E10D);
        for (Object scalar : scalars) {
            Assert.assertEquals("scalar " + scalar, STANDARD.literal(scalar, "p"), MAX_COMPUTE.literal(scalar, "p"));
        }
        // the typed forms themselves
        Assert.assertEquals("123456789012345", STANDARD.literal(new BigInteger("123456789012345"), "p"));
        Assert.assertEquals("7", STANDARD.literal((byte) 7, "p"));
        Assert.assertEquals("300", STANDARD.literal((short) 300, "p"));
        Assert.assertEquals("42", STANDARD.literal(42, "p"));
        Assert.assertEquals("1.5", STANDARD.literal(1.5F, "p"));
    }

    // ------------------------------------------------------- the shared placeholder scan

    @Test
    public void questionMarksInsideQuotedTextAreNotPlaceholders() {
        Assert.assertEquals("select '?', 'v' from t",
                STANDARD.inline("select '?', ? from t", values("v"), names("v")));
        Assert.assertEquals("select 'it''s ?', 'v' from t",
                STANDARD.inline("select 'it''s ?', ? from t", values("v"), names("v")));
        Assert.assertEquals("select 'a\\' ? b', 'v' from t",
                STANDARD.inline("select 'a\\' ? b', ? from t", values("v"), names("v")));
        Assert.assertEquals("select 'a\\' ? b', 'v' from t",
                MAX_COMPUTE.inline("select 'a\\' ? b', ? from t", values("v"), names("v")));
        Assert.assertEquals("select `a?b`, 'v' from t",
                STANDARD.inline("select `a?b`, ? from t", values("v"), names("v")));
        Assert.assertEquals("select \"a?b\", 'v' from t",
                STANDARD.inline("select \"a?b\", ? from t", values("v"), names("v")));
    }

    @Test
    public void questionMarksInsideCommentsAreNotPlaceholders() {
        Assert.assertEquals("-- what?\nselect 'v' from t",
                STANDARD.inline("-- what?\nselect ? from t", values("v"), names("v")));
        Assert.assertEquals("/* ? */ select 'v' from t",
                STANDARD.inline("/* ? */ select ? from t", values("v"), names("v")));
    }

    @Test
    public void countMismatchIsRefusedInsteadOfGuessed() {
        assertRefused(STANDARD, "select ?, ? from t", values("only-one"), names("a"), "more '?'");
        assertRefused(STANDARD, "select ? from t", values("a", "b"), names("a", "b"), "1 '?'");
    }

    @Test
    public void statementsWithoutParametersPassThrough() {
        Assert.assertEquals("select 1", STANDARD.inline("select 1", Collections.emptyList(), null));
        Assert.assertEquals("select 1", STANDARD.inline("select 1", null, null));
        Assert.assertNull(STANDARD.inline(null, values("v"), null));
    }

    @Test
    public void minusAndSlashAreOnlyCommentsWhenDoubledOrStarred() {
        Assert.assertEquals("select 5 - 1", STANDARD.inline("select 5 - ?", values(1), names("a")));
        Assert.assertEquals("select 6 / 2", STANDARD.inline("select 6 / ?", values(2), names("a")));
        // a trailing '-' or '/' is one more ordinary character; the placeholder it swallows is missed
        assertRefused(STANDARD, "select 5 -", values(1), names("a"), "0 '?'");
        assertRefused(STANDARD, "select 5 /", values(1), names("a"), "0 '?'");
    }

    @Test
    public void infiniteFloatsAreRefusedLikeNaN() {
        try {
            STANDARD.literal(Float.POSITIVE_INFINITY, "ratio");
            Assert.fail("expected ParameterInliningException");
        } catch (ParameterInliningException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("ratio"));
        }
    }

    @Test
    public void missingNamesFallBackToPositionalNumbers() {
        // a null name list renders fine; names only appear in diagnostics
        Assert.assertEquals("select 'v'", STANDARD.inline("select ?", values("v"), null));
        Assert.assertEquals("select 'a', 'b'",
                STANDARD.inline("select ?, ?", values("a", "b"), names("only-first")));
        Assert.assertEquals("select 'a', 'b'", STANDARD.inline("select ?, ?", values("a", "b"), names("x", null)));
        // the positional fallback is what the error message shows
        try {
            STANDARD.inline("select ?, ?", values("a", Arrays.asList(1)), names("first"));
            Assert.fail("expected ParameterInliningException");
        } catch (ParameterInliningException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("#2"));
        }
    }

    @Test
    public void unbalancedQuotesSwallowTheirQuestionMarks() {
        // a quote that never closes takes the rest with it, so no placeholder is found
        assertRefused(STANDARD, "select 'a", values("v"), names("v"), "0 '?'");
        assertRefused(STANDARD, "select 'a", values("v"), names("v"), "unbalanced");
        // a closing quote as the very last character
        assertRefused(STANDARD, "select 'a'", values("v"), names("v"), "0 '?'");
        // a backslash as the very last character cannot escape anything
        assertRefused(STANDARD, "select 'a\\", values("v"), names("v"), "0 '?'");
    }

    @Test
    public void commentsRunningPastTheEndSwallowTheirQuestionMarks() {
        assertRefused(STANDARD, "-- tail ?", values("v"), names("v"), "0 '?'");
        assertRefused(STANDARD, "/* open ?", values("v"), names("v"), "0 '?'");
    }

    @Test
    public void blockCommentEdgeCharactersStayLiteral() {
        // '*' inside a block comment that is not the closing pair
        Assert.assertEquals("/* a*b ? */ select 'v' from t",
                STANDARD.inline("/* a*b ? */ select ? from t", values("v"), names("v")));
        // '*' as the very last character: no '/' can follow
        Assert.assertEquals("select 'v' /* *", STANDARD.inline("select ? /* *", values("v"), names("v")));
    }

    /** Inlining that must fail; the message is asserted to contain {@code fragment}. */
    private static void assertRefused(SqlLiteralInliner inliner, String sql, List<Object> values,
                                      List<String> names, String fragment) {
        try {
            inliner.inline(sql, values, names);
        } catch (ParameterInliningException e) {
            Assert.assertTrue("message: " + e.getMessage(), e.getMessage().contains(fragment));
            return;
        }
        throw new AssertionError("expected ParameterInliningException for: " + sql);
    }
}
