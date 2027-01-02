// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import groovy.lang.GString;
import org.junit.Assert;
import org.junit.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The yaml module (round 3, A4): the values as the safe constructor makes them with decimals as BigDecimal from their
 * text, ordered maps, aliases as copies, several documents as a list; the refusals — duplicate keys, global tags, the
 * anchor bomb, depth, size, text that is not YAML; and the compact stringify.
 */
public class YamlVarModuleTest {

    private final YamlVarModule yaml = new YamlVarModule();

    @Test
    public void varModuleNameIsYamlAndNullTextAnswersNull() {
        Assert.assertEquals("yaml", yaml.getVarModuleName());
        Assert.assertNull(yaml.parse(null));
    }

    @Test
    public void aDocumentBecomesOrderedMapsWithBigDecimalDecimalsAndTheSafeConstructorsOtherValues() {
        Map<?, ?> doc = (Map<?, ?>) yaml.parse(String.join("\n",
                "name: Ann",
                "age: 30",
                "big: 9223372036854775807",
                "huge: 9223372036854775808",
                "score: 9.50",
                "exp: 1.2e3",
                "ratio: 0.1",
                "tags: [a, b]",
                "nested: {k: v}",
                "nothing: ~",
                "flag: yes",
                "quoted: \"true\"",
                "born: 2027-01-02"));
        Assert.assertEquals(LinkedHashMap.class, doc.getClass());
        Assert.assertEquals("the document's order is kept",
                Arrays.asList("name", "age", "big", "huge", "score", "exp", "ratio", "tags", "nested", "nothing", "flag", "quoted", "born"),
                new ArrayList<>(doc.keySet()));
        Assert.assertEquals("Ann", doc.get("name"));
        Assert.assertEquals(Integer.valueOf(30), doc.get("age"));
        Assert.assertEquals(Long.valueOf(Long.MAX_VALUE), doc.get("big"));
        Assert.assertEquals(new BigInteger("9223372036854775808"), doc.get("huge"));
        Assert.assertEquals("decimals are BigDecimal from the text, scale kept", new BigDecimal("9.50"), doc.get("score"));
        Assert.assertEquals(new BigDecimal("1.2e3"), doc.get("exp"));
        Assert.assertEquals("never a Double's noise", new BigDecimal("0.1"), doc.get("ratio"));
        Assert.assertEquals(Arrays.asList("a", "b"), doc.get("tags"));
        Assert.assertEquals(Collections.singletonMap("k", "v"), doc.get("nested"));
        Assert.assertNull(doc.get("nothing"));
        Assert.assertEquals("YAML 1.1: yes is true", Boolean.TRUE, doc.get("flag"));
        Assert.assertEquals("a quoted scalar stays a string", "true", doc.get("quoted"));
        Assert.assertTrue("a timestamp is a Date", doc.get("born") instanceof Date);
        // a list as the root document, and a scalar
        Assert.assertEquals(Arrays.asList(1, 2, 3), yaml.parse("[1, 2, 3]"));
        Assert.assertEquals("plain", yaml.parse("plain"));
    }

    @Test
    public void aliasesAnswerCopiesAndSeveralDocumentsAnswerAList() {
        Map<?, ?> doc = (Map<?, ?>) yaml.parse("a: &x {k: 1}\nb: *x");
        @SuppressWarnings("unchecked")
        Map<String, Object> a = (Map<String, Object>) doc.get("a");
        Map<?, ?> b = (Map<?, ?>) doc.get("b");
        Assert.assertEquals(a, b);
        Assert.assertNotSame("an alias is a copy, not the same container under two names", a, b);
        a.put("k", 2);
        Assert.assertEquals(1, b.get("k"));
        // two documents in one stream
        Object both = yaml.parse("---\na: 1\n---\nb: 2\n");
        Assert.assertEquals(Arrays.asList(Collections.singletonMap("a", 1), Collections.singletonMap("b", 2)), both);
        // an explicit document with nothing in it
        Assert.assertNull(yaml.parse("---\n"));
    }

    @Test
    public void emptyMalformedDuplicateGlobalTaggedBombDeepAndOversizedTextsAreArgumentErrors() {
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < YamlVarModule.MAX_DEPTH + 1; i++) {
            deep.append("[");
        }
        deep.append("1");
        for (int i = 0; i < YamlVarModule.MAX_DEPTH + 1; i++) {
            deep.append("]");
        }
        String bomb = "&a [*a,*a,*a,*a,*a,*a,*a,*a,*a,*a]\n";
        StringBuilder bombs = new StringBuilder("---\n");
        for (int i = 0; i < 7; i++) {
            bombs.append(bomb);
        }
        char[] big = new char[YamlVarModule.MAX_CHARS + 1];
        java.util.Arrays.fill(big, ' ');
        big[0] = 'a';
        big[1] = ':';
        for (String bad : Arrays.asList("", "   ", "a: [1", "a: 1\na: 2", "x: !!java.lang.String 'p'",
                "x: !!javax.script.ScriptEngineManager {}", deep.toString(), bombs.toString(), new String(big))) {
            try {
                yaml.parse(bad);
                Assert.fail("must be refused: [" + bad.substring(0, Math.min(40, bad.length())) + "]");
            } catch (CommonException e) {
                Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
                Assert.assertTrue(e.getMessage(), e.getMessage().startsWith("yaml.parse:"));
            }
        }
    }

    @Test
    public void stringifyWritesCompactFlowYamlAndRoundTrips() {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("a", 1);
        value.put("b", Arrays.asList("x", new BigDecimal("2.50")));
        value.put("c", null);
        value.put("g", new GString(new Object[]{1}) {
            @Override
            public String[] getStrings() {
                return new String[]{"n=", ""};
            }
        });
        value.put("set", new java.util.LinkedHashSet<>(Arrays.asList(1, 2)));
        Assert.assertEquals("{a: 1, b: [x, 2.50], c: null, g: n=1, set: [1, 2]}", yaml.stringify(value));
        Assert.assertEquals("[1, true, null]", yaml.stringify(Arrays.asList(1, true, null)));
        Assert.assertEquals("plain", yaml.stringify("plain"));
        Assert.assertEquals("null", yaml.stringify(null));
        Map<?, ?> back = (Map<?, ?>) yaml.parse(yaml.stringify(value));
        Assert.assertEquals(new BigDecimal("2.50"), ((List<?>) back.get("b")).get(1));
        Assert.assertEquals("n=1", back.get("g"));
    }
}
