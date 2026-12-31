// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.util;

import org.junit.Test;

import static org.junit.Assert.*;

public class ApiPathUtilsTest {

    @Test
    public void testLeadingSlashIsNormalised() {
        assertEquals("/api/user/list", ApiPathUtils.getFullPath("/user/list"));
        assertEquals("/api/user/list", ApiPathUtils.getFullPath("user/list"));
    }

    @Test
    public void testPrefixAlwaysPresent() {
        assertTrue(ApiPathUtils.getFullPath("x").startsWith("/api/"));
    }
}
