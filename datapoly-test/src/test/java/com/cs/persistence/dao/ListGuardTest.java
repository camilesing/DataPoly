// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.dao;

import com.cs.manager.WarnLogCapture;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class ListGuardTest {

    /** At the bound the guard warns (results may be truncated); one row below, it says nothing. */
    @Test
    public void warnIfHitWarnsAtTheBoundOnly() {
        WarnLogCapture captured = WarnLogCapture.attach(ListGuard.class);
        try {
            ListGuard.warnIfHit("api online", ListGuard.MAX_ROWS - 1);
            assertTrue("below the bound nothing is warned: " + captured.messages(), captured.messages().isEmpty());
            ListGuard.warnIfHit("api online", ListGuard.MAX_ROWS);
            List<String> warnings = captured.messages();
            assertEquals(1, warnings.size());
            assertTrue(warnings.get(0), warnings.get(0).contains("api online") && warnings.get(0).contains("10000"));
        } finally {
            captured.detach();
        }
    }
}
