// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.util;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.*;

/** The one judge of what a trace id is. */
public class TraceIdUtilsTest {

    @Test
    public void generatedIdsAreCanonicalUuidsAndNeverRepeat() {
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            String id = TraceIdUtils.generate();
            assertEquals(36, id.length());
            assertEquals("canonical lower-case form", UUID.fromString(id).toString(), id);
            assertTrue(TraceIdUtils.isWellFormed(id));
            ids.add(id);
        }
        assertEquals(1000, ids.size());
    }

    @Test
    public void aWellFormedValueIsKeptAsIs() {
        assertEquals("6f1c2b3e-4d5a-4b6c-8d7e-9f0a1b2c3d4e", TraceIdUtils.resolve("6f1c2b3e-4d5a-4b6c-8d7e-9f0a1b2c3d4e"));
        assertEquals("SkyWalking-style ids stay correlatable with the tracer", "1.2.1700000000000.1",
                TraceIdUtils.resolve("1.2.1700000000000.1"));
        assertEquals("the longest accepted", "x".repeat(TraceIdUtils.MAX_LENGTH),
                TraceIdUtils.resolve("x".repeat(TraceIdUtils.MAX_LENGTH)));
        assertEquals("a value with the HTTP optional whitespace around it is trimmed", "abc", TraceIdUtils.resolve(" abc "));
    }

    @Test
    public void anythingElseIsReplacedByAFreshId() {
        for (String value : new String[]{null, "", "   ", "x".repeat(TraceIdUtils.MAX_LENGTH + 1), "line\nbreak",
                "[traceId]", "a b", "日志", "%0d%0a"}) {
            String resolved = TraceIdUtils.resolve(value);
            assertNotEquals(String.valueOf(value), value, resolved);
            assertEquals(value + " → " + resolved, 36, resolved.length());
            assertTrue(TraceIdUtils.isWellFormed(resolved));
        }
    }

    @Test
    public void wellFormedIsTheSameJudgeForNullAndTheEdges() {
        assertFalse(TraceIdUtils.isWellFormed(null));
        assertFalse(TraceIdUtils.isWellFormed(""));
        assertTrue(TraceIdUtils.isWellFormed("a"));
        assertFalse(TraceIdUtils.isWellFormed("a".repeat(TraceIdUtils.MAX_LENGTH + 1)));
    }
}
