// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.template;

import org.apache.ibatis.builder.BuilderException;
import org.junit.Assert;
import org.junit.Test;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The rules of {@link SqlXmlTexts} that end in a report: a misspelled tag, an unknown closing tag
 * and the way out it names, the literal entity reading back as typed, and every dynamic tag having a
 * handler. What a text is turned into is the matrix in {@link SqlXmlTextsMatrixTest}.
 */
public class SqlXmlTextsTest {

    @Test
    public void misspelledTagNamesAreReported() {
        try {
            SqlXmlTexts.toXmlSafe("select 1 <if test='a != null'>x</iff>");
            Assert.fail("expected a misspelled closing tag to be reported");
        } catch (BuilderException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("</iff>"));
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("foreach"));
        }
        // tag names are case sensitive, like XML
        try {
            SqlXmlTexts.toXmlSafe("select 1 <IF test='a != null'>x</IF>");
            Assert.fail("expected a wrongly cased tag to be reported");
        } catch (BuilderException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("<IF>"));
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("<if>"));
        }
        // a wrongly cased closing tag names the lowercase spelling too
        try {
            SqlXmlTexts.toXmlSafe("select 1 <if>x</IF>");
            Assert.fail("expected a wrongly cased closing tag to be reported");
        } catch (BuilderException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("</IF>"));
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("</if>"));
        }
    }

    @Test
    public void closingTagInAStringLiteralIsRejectedWithTheWayOut() {
        try {
            SqlXmlTexts.toXmlSafe("select regexp_replace(c, '</p>', '') from t");
            Assert.fail("expected an unknown closing tag to be reported");
        } catch (BuilderException e) {
            // the rejection is unchanged — a BuilderException naming the element — and now says how a
            // literal is written instead
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("Unknown element </p>"));
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("string literal"));
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("&lt;/"));
        }
    }

    @Test
    public void aLiteralIsWrittenWithTheEntityAndReadsBackAsTyped() {
        // '&lt;/' is an entity reference: copied verbatim, and decoded by the XML parser — so the
        // statement handed on carries the '</' the author meant
        String escaped = "select regexp_replace(c, '&lt;/p>', '') from t";
        SqlMeta meta = new XmlSqlTemplate(escaped).process(new HashMap<String, Object>());
        Assert.assertTrue(meta.getSql(), meta.getSql().contains("'</p>'"));
    }

    @Test
    public void everyDynamicTagIsMarkupAndHasAHandler() {
        Map<String, String> samples = new LinkedHashMap<>();
        samples.put("trim", "<trim></trim>");
        samples.put("where", "<where></where>");
        samples.put("set", "<set></set>");
        samples.put("foreach", "<foreach collection='ids' item='i'></foreach>");
        samples.put("if", "<if test='a != null'></if>");
        samples.put("choose", "<choose></choose>");
        samples.put("when", "<when test='a != null'></when>");
        samples.put("otherwise", "<otherwise></otherwise>");
        samples.put("bind", "<bind name='x' value='1'/>");
        Assert.assertEquals(XmlScriptBuilder.DYNAMIC_TAGS, samples.keySet());
        for (Map.Entry<String, String> sample : samples.entrySet()) {
            String markup = sample.getValue();
            Assert.assertEquals(markup, SqlXmlTexts.toXmlSafe(markup));
            // the constructor only parses XML: getParameterNames() is what runs the builder, and
            // the builder rejects a dynamic tag that has no handler
            new XmlSqlTemplate("select 1 " + markup).getParameterNames();
        }
    }

}