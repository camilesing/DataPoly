// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.enums;

import org.junit.Test;

import static org.junit.Assert.*;

public class HttpMethodEnumTest {

    @Test
    public void testBodyCapability() {
        assertFalse(HttpMethodEnum.GET.isHasBody());
        assertFalse(HttpMethodEnum.HEAD.isHasBody());
        assertTrue(HttpMethodEnum.POST.isHasBody());
        assertTrue(HttpMethodEnum.PUT.isHasBody());
        assertTrue(HttpMethodEnum.DELETE.isHasBody());
    }

    @Test
    public void testExistsIsCaseSensitiveOnEnumName() {
        assertTrue(HttpMethodEnum.exists("GET"));
        assertTrue(HttpMethodEnum.exists("POST"));
        assertFalse(HttpMethodEnum.exists("get"));
        assertFalse(HttpMethodEnum.exists("PATCH"));
        assertFalse(HttpMethodEnum.exists(null));
    }

    @Test
    public void testOfMatchesExistsAndReturnsNullForUnknown() {
        for (HttpMethodEnum method : HttpMethodEnum.values()) {
            assertTrue(HttpMethodEnum.exists(method.name()));
            assertSame(method, HttpMethodEnum.of(method.name()));
        }
        assertNull(HttpMethodEnum.of("get"));
        assertNull(HttpMethodEnum.of("PATCH"));
        assertNull(HttpMethodEnum.of(null));
        assertNull(HttpMethodEnum.of(""));
    }
}
