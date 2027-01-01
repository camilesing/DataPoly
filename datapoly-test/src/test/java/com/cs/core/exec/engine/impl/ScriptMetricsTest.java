// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine.impl;

import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.codehaus.groovy.control.CompilationFailedException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.concurrent.TimeUnit;

import static com.cs.testing.ReflectionTestSupport.setStatic;
import static org.junit.Assert.*;

/**
 * The script engine's Micrometer metrics: compilations by result through the compile cache, the execution
 * timer, the pool rejection and the timeout counters — and nothing recorded, nothing failing, without a registry.
 */
public class ScriptMetricsTest {

    private SimpleMeterRegistry registry;

    @Before
    public void setUp() {
        registry = new SimpleMeterRegistry();
        setStatic(ScriptMetrics.class, "registry", registry);
    }

    @After
    public void tearDown() {
        setStatic(ScriptMetrics.class, "registry", null);
        registry.close();
    }

    private double compilations(String result) {
        return registry.counter(ScriptMetrics.COMPILE, ScriptMetrics.RESULT_TAG, result).count();
    }

    private double count(String name) {
        return registry.counter(name).count();
    }

    @Test
    public void compilationsAreCountedByResult() throws Exception {
        ScriptClassCache cache = new ScriptClassCache(2);
        cache.compile("return 1");
        assertEquals("the first compile of a text is a miss", 1D, compilations(ScriptMetrics.MISS), 0D);
        assertEquals(0D, compilations(ScriptMetrics.HIT), 0D);
        cache.compile("return 1");
        assertEquals("the second is served by the cache", 1D, compilations(ScriptMetrics.HIT), 0D);
        assertEquals(1D, compilations(ScriptMetrics.MISS), 0D);
        try {
            cache.compile("def broken = (");
            fail("a text that does not compile must fail");
        } catch (CompilationFailedException expected) {
            // counted as refused, never cached
        }
        assertEquals(1D, compilations(ScriptMetrics.REFUSED), 0D);
        assertEquals(1, cache.size());
        // the cache off: every compile is a miss
        new ScriptClassCache(0).compile("return 2");
        assertEquals(2D, compilations(ScriptMetrics.MISS), 0D);
        // and nothing else moved: the other meters belong to the executor's paths
        assertEquals(0D, registry.timer(ScriptMetrics.EXECUTE).count(), 0D);
        assertEquals(0D, count(ScriptMetrics.REJECTED), 0D);
        assertEquals(0D, count(ScriptMetrics.TIMEOUT), 0D);
    }

    @Test
    public void theExecutionTimerTheRejectionAndTheTimeoutAreCounted() {
        Timer.Sample sample = ScriptMetrics.startExecute();
        ScriptMetrics.executed(sample);
        assertEquals(1D, registry.timer(ScriptMetrics.EXECUTE).count(), 0D);
        assertTrue(registry.timer(ScriptMetrics.EXECUTE).totalTime(TimeUnit.NANOSECONDS) >= 0D);
        // a sample that was never started records nothing
        ScriptMetrics.executed(null);
        assertEquals(1D, registry.timer(ScriptMetrics.EXECUTE).count(), 0D);
        ScriptMetrics.rejected();
        ScriptMetrics.timedOut();
        assertEquals(1D, count(ScriptMetrics.REJECTED), 0D);
        assertEquals(1D, count(ScriptMetrics.TIMEOUT), 0D);
    }

    @Test
    public void withoutARegistryNothingIsRecordedAndNothingFails() throws Exception {
        // no context either: the lookup finds nothing, and every path stays a no-op
        setStatic(ScriptMetrics.class, "registry", null);
        ScriptMetrics.compiled();
        ScriptMetrics.cacheHit();
        ScriptMetrics.compileRefused();
        ScriptMetrics.rejected();
        ScriptMetrics.timedOut();
        ScriptMetrics.executed(ScriptMetrics.startExecute());
        assertNotNull(new ScriptClassCache(2).compile("return 1"));
        assertTrue(registry.getMeters().isEmpty());
    }
}
