// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.template;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.math.BigDecimal;
import java.math.BigInteger;

/**
 * How a value becomes an SQL literal, in both spellings {@link SqlLiteralInliner} writes: the portable
 * one (a quote is doubled, a backslash is an ordinary character) and the MaxCompute one (a backslash
 * escapes itself and a quote). One row per value, with what each spelling makes of it.
 */
@RunWith(Parameterized.class)
public class SqlLiteralInlinerMatrixTest {

    private static final SqlLiteralInliner STANDARD = new SqlLiteralInliner();
    private static final SqlLiteralInliner MAX_COMPUTE = new SqlLiteralInliner.MaxCompute();

    @Parameterized.Parameters(name = "{0}")
    public static Object[][] values() {
        return new Object[][]{
                // null and the typed scalars read the same through both
                {"null", null, "NULL", "NULL"},
                {"a long", 42L, "42", "42"},
                {"true", Boolean.TRUE, "TRUE", "TRUE"},
                {"false", Boolean.FALSE, "FALSE", "FALSE"},
                {"a decimal kept as written", new BigDecimal("1.50"), "1.50", "1.50"},
                {"a double in exponent notation", 1.0E10D, "10000000000", "10000000000"},
                {"a BigInteger", new BigInteger("123456789012345"), "123456789012345", "123456789012345"},
                {"a byte", (byte) 7, "7", "7"},
                {"a short", (short) 300, "300", "300"},
                {"an int", 42, "42", "42"},
                {"a float", 1.5F, "1.5", "1.5"},
                // strings: the quote and the backslash are where the spellings part
                {"a plain string", "abc", "'abc'", "'abc'"},
                {"an empty string", "", "''", "''"},
                {"a non-ASCII string", "导出", "'导出'", "'导出'"},
                {"a quote inside the value", "O'Brien", "'O''Brien'", "'O\\'Brien'"},
                {"several quotes", "it's 'twice'", "'it''s ''twice'''", "'it\\'s \\'twice\\''"},
                {"an apostrophe at both ends", "'quoted'", "'''quoted'''", "'\\'quoted\\''"},
                {"a backslash in the value", "a\\b", "'a\\b'", "'a\\\\b'"},
                {"a Windows path", "C:\\new\\dir", "'C:\\new\\dir'", "'C:\\\\new\\\\dir'"},
                {"two backslashes", "a\\\\b", "'a\\\\b'", "'a\\\\\\\\b'"},
                {"a trailing backslash", "trailing\\", "'trailing\\'", "'trailing\\\\'"},
                {"a LIKE pattern ending in a backslash", "%_\\", "'%_\\'", "'%_\\\\'"},
                {"a backslash before a quote", "a\\'b", "'a\\''b'", "'a\\\\\\'b'"},
                {"a backslash before a quote in a name", "O\\'Reilly", "'O\\''Reilly'", "'O\\\\\\'Reilly'"},
        };
    }

    private final String name;
    private final Object value;
    private final String standard;
    private final String maxCompute;

    public SqlLiteralInlinerMatrixTest(String name, Object value, String standard, String maxCompute) {
        this.name = name;
        this.value = value;
        this.standard = standard;
        this.maxCompute = maxCompute;
    }

    @Test
    public void standardSpellingDoublesTheQuoteAndKeepsTheBackslash() {
        Assert.assertEquals(name, standard, STANDARD.literal(value, "p"));
    }

    @Test
    public void maxComputeSpellingEscapesTheBackslashAndTheQuote() {
        Assert.assertEquals(name, maxCompute, MAX_COMPUTE.literal(value, "p"));
    }
}
