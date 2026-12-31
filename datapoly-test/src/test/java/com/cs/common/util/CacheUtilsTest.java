// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.util;

import org.junit.Test;

import static org.junit.Assert.*;

public class CacheUtilsTest {

    @Test
    public void testPutGetRemoveAndClearLifecycle() {
        CacheUtils.clear();
        assertNull(CacheUtils.get("missing"));

        CacheUtils.put("a", "value-a");
        CacheUtils.put("b", "value-b");
        assertEquals("value-a", CacheUtils.get("a"));

        CacheUtils.remove("a");
        assertNull(CacheUtils.get("a"));
        assertEquals(1, CacheUtils.getAll().size());
        assertTrue(CacheUtils.getAllValue().contains("value-b"));

        CacheUtils.clear();
        assertNull(CacheUtils.get("b"));
        assertTrue(CacheUtils.getAll().isEmpty());
    }

    @Test
    public void testUtilityConstructorIsCallable() throws Exception {
        // final utility class with the implicit default constructor: instantiate once
        assertNotNull(CacheUtils.class.getDeclaredConstructor().newInstance());
    }
}
