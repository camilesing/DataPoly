// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import org.junit.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * The script-facing {@code json} module: parse answers plain JDK containers at every level (never the slurper's
 * LazyMap) with the numbers as the slurper made them, text that is not JSON is an argument error, and stringify
 * writes the compact form of a value — the two directions being each other's inverse.
 */
public class JsonVarModuleTest {

    private final JsonVarModule module = new JsonVarModule();

    /** Whether every container in the value is the JDK's own: nothing of groovy.json is reachable from the answer. */
    private static boolean holdsOnlyJdkValues(Object value) {
        if (value instanceof Map) {
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                if (!holdsOnlyJdkValues(entry.getKey()) || !holdsOnlyJdkValues(entry.getValue())) {
                    return false;
                }
            }
            return value.getClass() == HashMap.class;
        }
        if (value instanceof List) {
            for (Object item : (List<?>) value) {
                if (!holdsOnlyJdkValues(item)) {
                    return false;
                }
            }
            return value.getClass() == ArrayList.class;
        }
        return null == value || !value.getClass().getName().startsWith("groovy.json.");
    }

    @Test
    public void varModuleNameIsJson() {
        assertEquals("json", module.getVarModuleName());
    }

    @Test
    public void parseAnswersPlainJdkContainersAtEveryLevel() {
        Object parsed = module.parse("{\"a\": {\"b\": [1, \"x\", true, null]}, \"c\": [{\"d\": 2}], \"e\": \"{}\"}");
        assertTrue("a HashMap, not the slurper's LazyMap: " + parsed.getClass(), parsed instanceof HashMap);
        Map<?, ?> root = (Map<?, ?>) parsed;
        assertTrue(root.get("a") instanceof HashMap);
        assertTrue(root.get("c") instanceof ArrayList);
        assertTrue(((List<?>) root.get("c")).get(0) instanceof HashMap);
        assertTrue("nothing of groovy.json in the answer", holdsOnlyJdkValues(parsed));
        Map<?, ?> a = (Map<?, ?>) root.get("a");
        assertEquals(Arrays.asList(1, "x", true, null), a.get("b"));
        assertEquals("{}", root.get("e"));
    }

    @Test
    public void parseKeepsTheNumbersAsTheSlurperMadeThem() {
        Map<?, ?> parsed = (Map<?, ?>) module.parse(
                "{\"dec\": 1.25, \"i\": 2, \"l\": 12345678901, \"neg\": -3.5e2}");
        assertEquals("a decimal is a BigDecimal", new BigDecimal("1.25"), parsed.get("dec"));
        assertEquals(Integer.valueOf(2), parsed.get("i"));
        assertEquals(Long.valueOf(12345678901L), parsed.get("l"));
        assertEquals(0, new BigDecimal("-350").compareTo((BigDecimal) parsed.get("neg")));
    }

    /** The slurper's own reading, pinned so a change of it is noticed: no widening past Long, trailing text ignored. */
    @Test
    public void anIntegerPastTheLongRangeOverflowsAsTheSlurperReadsIt() {
        Map<?, ?> parsed = (Map<?, ?>) module.parse("{\"max\": 9223372036854775807, \"huge\": 123456789012345678901234567890}");
        assertEquals(Long.valueOf(Long.MAX_VALUE), parsed.get("max"));
        Object huge = parsed.get("huge");
        assertTrue("a Long that wrapped, never a BigInteger: " + huge.getClass(), huge instanceof Long);
        assertNotEquals(new BigInteger("123456789012345678901234567890"), huge);
    }

    @Test
    public void textAfterTheFirstValueIsIgnoredAsTheSlurperReadsIt() {
        Map<?, ?> parsed = (Map<?, ?>) module.parse("{\"a\": 1} trailing text");
        assertEquals(Integer.valueOf(1), parsed.get("a"));
    }

    @Test
    public void parseOfAnArrayAnswersAList() {
        Object parsed = module.parse("[{\"a\": 1}, [2, 3], \"s\"]");
        assertTrue(parsed instanceof ArrayList);
        List<?> list = (List<?>) parsed;
        assertEquals(3, list.size());
        assertTrue(list.get(0) instanceof HashMap);
        assertTrue(list.get(1) instanceof ArrayList);
        assertEquals("s", list.get(2));
    }

    @Test
    public void parseOfNullTextIsNull() {
        assertNull(module.parse(null));
    }

    @Test
    public void textThatIsNotJsonIsAnArgumentError() {
        for (String text : Arrays.asList("", "not json", "{\"a\": }", "[1, 2", "nul")) {
            try {
                module.parse(text);
                fail("must be refused: [" + text + "]");
            } catch (CommonException e) {
                assertEquals("[" + text + "]", ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
                assertTrue("the message names the operation: " + e.getMessage(), e.getMessage().startsWith("json.parse"));
            }
        }
    }

    @Test
    public void stringifyWritesTheCompactJsonOfAValue() {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("a", 1);
        value.put("b", Arrays.asList(1, 2));
        value.put("c", "x");
        value.put("d", new BigDecimal("1.25"));
        value.put("e", null);
        assertEquals("{\"a\":1,\"b\":[1,2],\"c\":\"x\",\"d\":1.25,\"e\":null}", module.stringify(value));
        assertEquals("[1,\"a\",null]", module.stringify(Arrays.asList(1, "a", null)));
        assertEquals("\"s\"", module.stringify("s"));
        assertEquals("null", module.stringify(null));
        assertEquals("1.5", module.stringify(new BigDecimal("1.5")));
        assertEquals("true", module.stringify(Boolean.TRUE));
    }

    @Test
    public void theTwoDirectionsAreEachOthersInverse() {
        String text = "{\"a\":[1,2.5,\"x\",true,null],\"b\":{\"c\":{}}}";
        assertEquals(text, module.stringify(module.parse(text)));
    }
}
