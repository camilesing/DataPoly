// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.template;

import org.junit.*;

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
    public void aBackslashAndAQuoteInOneValueAreHandledIndependentlyWhenInlined() {
        // the value is backslash + n + quote: one backslash stays, the quote is doubled, the literal closes
        Assert.assertEquals("x = '\n'''",
                STANDARD.inline("x = ?", values("\n'"), names("v")));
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
