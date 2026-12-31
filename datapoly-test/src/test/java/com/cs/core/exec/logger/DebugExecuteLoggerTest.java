// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.logger;

import com.cs.common.service.DisplayRecord;
import org.junit.After;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class DebugExecuteLoggerTest {

    @After
    public void cleanUp() {
        DebugExecuteLogger.clear();
    }

    @Test
    public void testWithoutInitAddsAreIgnored() {
        DebugExecuteLogger.add("sql", Collections.emptyList(), 1L);
        DebugExecuteLogger.add("text");
        assertTrue(DebugExecuteLogger.get().isEmpty());
    }

    @Test
    public void testRecordsSqlAndScriptEntriesInOrder() {
        DebugExecuteLogger.init();
        DebugExecuteLogger.add("SELECT 1", Arrays.asList("p1", 2), 42L);
        DebugExecuteLogger.add("script output");
        assertEquals(2, DebugExecuteLogger.get().size());
        DisplayRecord first = DebugExecuteLogger.get().get(0);
        assertTrue(first instanceof com.cs.core.dto.ExecuteSqlRecord);
        DisplayRecord second = DebugExecuteLogger.get().get(1);
        assertTrue(second instanceof com.cs.core.dto.ScripDebugRecord);
    }

    @Test
    public void testClearResetsThreadLocal() {
        DebugExecuteLogger.init();
        DebugExecuteLogger.add("SELECT 1", Collections.emptyList(), 1L);
        DebugExecuteLogger.clear();
        assertTrue(DebugExecuteLogger.get().isEmpty());
        // after clear, adds are ignored again until re-init
        DebugExecuteLogger.add("SELECT 2", Collections.emptyList(), 1L);
        assertTrue(DebugExecuteLogger.get().isEmpty());
    }

    @Test
    public void testCurrentExposesTheRawBindingAndAdoptHandsItToAnotherThread() {
        // without init there is nothing to hand over to a worker thread
        assertNull(DebugExecuteLogger.current());

        DebugExecuteLogger.init();
        List<DisplayRecord> requestThreadList = DebugExecuteLogger.current();
        assertNotNull(requestThreadList);
        // a list stays safe to walk while the abandoned script thread keeps appending to it
        assertTrue(DebugExecuteLogger.current() instanceof java.util.concurrent.CopyOnWriteArrayList);

        // the worker thread adopts the very same instance: its records land in the caller's list
        final List<DisplayRecord> captured = DebugExecuteLogger.current();
        DebugExecuteLogger.clear(); // stands for the worker thread, which never called init()
        assertNull(DebugExecuteLogger.current());
        DebugExecuteLogger.add("dropped without a binding");
        DebugExecuteLogger.adopt(captured);
        DebugExecuteLogger.add("written on the worker");
        assertEquals(1, requestThreadList.size());

        // adopt(null) drops the binding again: nothing of the caller's list leaks into later work
        DebugExecuteLogger.adopt(null);
        assertNull(DebugExecuteLogger.current());
        DebugExecuteLogger.add("dropped after adopt(null)");
        assertEquals(1, requestThreadList.size());
    }

    @Test
    public void testAdoptOfAForeignListRoutesAddsThere() {
        List<DisplayRecord> foreign = new ArrayList<>();
        DebugExecuteLogger.adopt(foreign);
        DebugExecuteLogger.add("SELECT 3", Collections.emptyList(), 1L);
        assertEquals(1, foreign.size());
        assertTrue(foreign.get(0) instanceof com.cs.core.dto.ExecuteSqlRecord);
    }
}
