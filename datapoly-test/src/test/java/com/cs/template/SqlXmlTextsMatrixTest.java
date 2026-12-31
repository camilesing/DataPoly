// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.template;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

/**
 * What {@link SqlXmlTexts#toXmlSafe} makes of a template text, one row per rule: a comparison or an
 * ampersand becomes an entity, dynamic tags stay markup, blocks and entity references are the
 * parser's and go through untouched, and whatever cannot be markup is escaped like any text.
 */
@RunWith(Parameterized.class)
public class SqlXmlTextsMatrixTest {

    @Parameterized.Parameters(name = "{0}")
    public static Object[][] texts() {
        return new Object[][]{
                // comparisons are written as in SQL
                {"a <= 1", "where a <= 1", "where a &lt;= 1"},
                {"a < 1", "where a < 1", "where a &lt; 1"},
                {"a <> 1", "where a <> 1", "where a &lt;> 1"},
                {"a >= 1 is already XML-safe", "where a >= 1", "where a >= 1"},
                {"a > 1 is already XML-safe", "where a > 1", "where a > 1"},
                {"'<' glued to the operands is a comparison, never a tag", "where a<b and c>d", "where a&lt;b and c>d"},
                {"'<' glued to a number", "where count<10", "where count&lt;10"},
                {"'<' glued to a string literal", "where dt<'2020-01-01'", "where dt&lt;'2020-01-01'"},
                {"'<' before a parenthesis", "where a < (select b)", "where a &lt; (select b)"},
                // the ampersand
                {"'&' inside a string literal", "like 'A&B%'", "like 'A&amp;B%'"},
                {"'&' between operands", "a & b", "a &amp; b"},
                {"a lone '&' is not an entity reference", "a &amp b", "a &amp;amp b"},
                {"an existing &lt;= is the parser's", "a &lt;= b", "a &lt;= b"},
                {"an existing &gt;= is the parser's", "a &gt;= b", "a &gt;= b"},
                {"an existing &amp; is the parser's", "a &amp; b", "a &amp; b"},
                {"an existing decimal reference is the parser's", "a &#60; b", "a &#60; b"},
                {"an existing hex reference is the parser's", "a &#x3c; b", "a &#x3c; b"},
                {"an unknown entity name is data", "a &nbsp; b", "a &amp;nbsp; b"},
                // the CDATA tail is the one bare '>' XML forbids
                {"]]&gt; is the CDATA tail", "like ']]>'", "like ']]&gt;'"},
                {"]] with a space is not the tail", "a ]] > b", "a ]] > b"},
                {"a '>' after one ']' is ordinary text", "]> x", "]> x"},
                {">= is not the tail", ">=", ">="},
                // dynamic tags stay markup
                {"where and if", "<where><if test='id != null'>id = #{id}</if></where>",
                        "<where><if test='id != null'>id = #{id}</if></where>"},
                {"a lone closing tag", "</if>", "</if>"},
                {"a self-closing bind", "<bind name='x' value='1'/>", "<bind name='x' value='1'/>"},
                {"a foreach", "<foreach collection='ids' item='i'>#{i}</foreach>", "<foreach collection='ids' item='i'>#{i}</foreach>"},
                {"a self-closing if", "<if/>", "<if/>"},
                {"set", "<set></set>", "<set></set>"},
                {"an unterminated tag is copied as far as it goes", "select 1 <if", "select 1 <if"},
                {"an unterminated tag with its spacing", "select 1 <if ", "select 1 <if "},
                // operators inside a tag
                {"'<' inside a quoted attribute is escaped in place", "<if test='a <= 1 and b >= 2'>x</if>",
                        "<if test='a &lt;= 1 and b >= 2'>x</if>"},
                {"'<' inside a double-quoted attribute", "<if test=\"a < b\">x</if>", "<if test=\"a &lt; b\">x</if>"},
                {"a '>' inside an attribute value does not end the tag", "<if test='a > 1'>x</if>", "<if test='a > 1'>x</if>"},
                {"quotes inside an attribute are tracked", "<if test=\"name == &quot;x&quot; and a <> 1\">x</if>",
                        "<if test=\"name == &quot;x&quot; and a &lt;> 1\">x</if>"},
                {"'<' after the quoted attribute value is escaped too", "<if test='a != null' and b < c>x</if>",
                        "<if test='a != null' and b &lt; c>x</if>"},
                {"'&' after the quoted attribute value is escaped too", "<if test='a != null' and b & c>x</if>",
                        "<if test='a != null' and b &amp; c>x</if>"},
                // tag names are exact
                {"a longer identifier that starts with a tag name is an operand", "where if_id<if_x", "where if_id&lt;if_x"},
                {"a longer name that starts with 'if'", "where a<iffy", "where a&lt;iffy"},
                {"'if' before a parenthesis is an operand", "where a<if(1)", "where a&lt;if(1)"},
                {"an unknown name with a delimiter is literal text", "select <iff test='a != null'>x",
                        "select &lt;iff test='a != null'>x"},
                {"names with '-' and '.' are operands", "a<x-y.z<b", "a&lt;x-y.z&lt;b"},
                // blocks are copied verbatim
                {"CDATA block", "where a <![CDATA[ <= ]]> 1", "where a <![CDATA[ <= ]]> 1"},
                {"XML comment", "<!-- a < b -->select 1", "<!-- a < b -->select 1"},
                {"an unterminated CDATA block is copied to the end", "where a <![CDATA[ x", "where a <![CDATA[ x"},
                {"an unterminated comment is copied to the end", "<!-- x", "<!-- x"},
                {"a SQL comment is plain text", "-- a < b & c\nselect 1", "-- a &lt; b &amp; c\nselect 1"},
                // '</' with nothing nameable
                {"'</' with a regex after it is not a tag", "select regexp_replace(c, '</?[a-z]+>', '') from t",
                        "select regexp_replace(c, '&lt;/?[a-z]+>', '') from t"},
                {"'</' with a space", "a </ b", "a &lt;/ b"},
                {"'</' at the end", "a </", "a &lt;/"},
                {"an '&lt;/' entity reads back as the literal", "select regexp_replace(c, '&lt;/p>', '') from t",
                        "select regexp_replace(c, '&lt;/p>', '') from t"},
                // incomplete entity references are data
                {"'&' as the last character", "a &", "a &amp;"},
                {"'&#' at the end", "a &#", "a &amp;#"},
                {"an entity name running to the end without ';'", "a &amp", "a &amp;amp"},
                {"decimal digits that never reach ';'", "a &#60", "a &amp;#60"},
                {"hex digits that never reach ';'", "a &#x3c", "a &amp;#x3c"},
                {"decimal digits followed by a space", "a &#60 b", "a &amp;#60 b"},
                {"hex digits followed by a space", "a &#x3c b", "a &amp;#x3c b"},
                // empty entity bodies
                {"no name between '&' and ';'", "a &; b", "a &amp;; b"},
                {"no digits between '&#' and ';'", "a &#; b", "a &amp;#; b"},
                {"no digits between '&#x' and ';'", "a &#x; b", "a &amp;#x; b"},
                {"'#' is not a hex digit", "a &#x#; b", "a &amp;#x#; b"},
                {"'g' is not a hex digit", "a &#xg; b", "a &amp;#xg; b"},
                // hex references
                {"hex references accept both letter cases", "a &#xAb09F; b", "a &#xAb09F; b"},
                {"an uppercase 'X' marker is kept verbatim for the parser to reject", "a &#X3c; b", "a &#X3c; b"},
                // nothing in, nothing out
                {"null", null, null},
                {"empty", "", ""},
        };
    }

    private final String text;

    public SqlXmlTextsMatrixTest(String name, String text, String expected) {
        this.text = text;
        this.expected = expected;
    }

    private final String expected;

    @Test
    public void textIsMadeXmlSafe() {
        Assert.assertEquals(expected, SqlXmlTexts.toXmlSafe(text));
    }
}
