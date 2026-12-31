// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.util;

import org.junit.Test;

import static org.junit.Assert.*;

public class UuidUtilsTest {

    @Test
    public void testGenerateUuidIs32HexCharsWithoutDashes() {
        String uuid = UuidUtils.generateUuid();
        assertEquals(32, uuid.length());
        assertTrue(uuid.matches("[0-9a-f]{32}"));
        assertNotEquals(uuid, UuidUtils.generateUuid());
    }
}
