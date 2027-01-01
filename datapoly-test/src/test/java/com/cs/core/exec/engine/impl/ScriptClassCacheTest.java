// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine.impl;

import com.cs.testing.HutoolSpringStub;
import com.cs.testing.HutoolSpringStub.Registration;
import org.codehaus.groovy.control.CompilationFailedException;
import org.junit.Assert;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Callable;

import static com.cs.testing.ReflectionTestSupport.setStatic;
import static com.cs.testing.ReflectionTestSupport.staticValue;

/**
 * The compile cache: the same text is one class, a changed text another, the oldest entry goes at the limit,
 * a refused script never gets an entry, 0 disables it, and the size comes from the configuration once.
 */
public class ScriptClassCacheTest {

    private static final String KEY = "datapoly.executor.script.cache-size";

    @Test
    public void theSameTextYieldsTheSameClass() throws Exception {
        ScriptClassCache cache = new ScriptClassCache(4);
        Class<?> first = cache.compile("return 'once'");
        Assert.assertSame("compiled once, served afterwards", first, cache.compile("return 'once'"));
        Assert.assertEquals(1, cache.size());
    }

    @Test
    public void aChangedTextIsAnotherClass() throws Exception {
        ScriptClassCache cache = new ScriptClassCache(4);
        Class<?> one = cache.compile("return 1");
        Assert.assertNotSame("one character more is another script", one, cache.compile("return 11"));
        Assert.assertEquals(2, cache.size());
    }

    /** Guava evicts the least recently used entry once the bound is reached: A, B, A again, then C pushes out B. */
    @Test
    public void theLeastRecentlyUsedEntryIsEvictedAtTheLimit() throws Exception {
        ScriptClassCache cache = new ScriptClassCache(2);
        Class<?> a = cache.compile("return 'a'");
        Class<?> b = cache.compile("return 'b'");
        Assert.assertSame(a, cache.compile("return 'a'"));
        cache.compile("return 'c'");
        Assert.assertEquals(2, cache.size());
        Assert.assertSame("a was used recently and stays", a, cache.compile("return 'a'"));
        Assert.assertNotSame("b was evicted and is compiled again", b, cache.compile("return 'b'"));
    }

    @Test
    public void aRefusedScriptNeverGetsAnEntry() {
        ScriptClassCache cache = new ScriptClassCache(4);
        try {
            cache.compile("return System.exit(0)");
            Assert.fail("the sandbox refuses the script");
        } catch (CompilationFailedException expected) {
            // the refusal is the compiler's, handed through
        }
        Assert.assertEquals("a refused text leaves no entry", 0, cache.size());
    }

    @Test
    public void zeroDisablesTheCache() throws Exception {
        ScriptClassCache cache = new ScriptClassCache(0);
        Assert.assertNotSame("every execution compiles", cache.compile("return 1"), cache.compile("return 1"));
        Assert.assertEquals(0, cache.size());
        Assert.assertEquals(0, new ScriptClassCache(-1).maximumSize());
    }

    @Test
    public void theSizeComesFromTheConfigurationOnce() throws Exception {
        Map<String, String> configured = new HashMap<>();
        configured.put(KEY, " 7 ");
        try (Registration ignored = HutoolSpringStub.install(HutoolSpringStub.environment(configured))) {
            Assert.assertEquals(7L, ScriptClassCache.configuredSize());
        }
        Map<String, String> blank = new HashMap<>();
        blank.put(KEY, "   ");
        try (Registration ignored = HutoolSpringStub.install(HutoolSpringStub.environment(blank))) {
            Assert.assertEquals("blank falls back to the default", 256L, ScriptClassCache.configuredSize());
        }
        Map<String, String> garbage = new HashMap<>();
        garbage.put(KEY, "many");
        try (Registration ignored = HutoolSpringStub.install(HutoolSpringStub.environment(garbage))) {
            Assert.assertEquals("not a number falls back to the default", 256L, ScriptClassCache.configuredSize());
        }

        // the shared cache is built once: the size read at that moment is the one it keeps
        Object previous = staticValue(ScriptClassCache.class, "shared");
        setStatic(ScriptClassCache.class, "shared", null);
        try {
            ScriptClassCache built;
            try (Registration ignored = HutoolSpringStub.install(HutoolSpringStub.environment(configured))) {
                built = ScriptClassCache.shared();
            }
            Assert.assertEquals(7L, built.maximumSize());
            Assert.assertSame("a second call hands back the one cache", built, ScriptClassCache.shared());
            Assert.assertEquals("a changed configuration does not resize it", 7L, ScriptClassCache.shared().maximumSize());
        } finally {
            setStatic(ScriptClassCache.class, "shared", previous);
        }
    }

    /**
     * The inside-lock null check of the shared cache: a caller that passed the outer check while the monitor was
     * held, and waited while the cache was installed from outside, takes that one instead of building another.
     */
    @Test
    public void sharedCacheSecondLockCheckReusesTheCacheBuiltMeanwhile() throws Exception {
        Object previous = staticValue(ScriptClassCache.class, "shared");
        ScriptClassCache installed = new ScriptClassCache(3);
        setStatic(ScriptClassCache.class, "shared", null);
        try {
            ScriptClassCache[] observed = new ScriptClassCache[1];
            Throwable[] failure = new Throwable[1];
            Thread worker = new Thread(() -> {
                try {
                    observed[0] = ScriptClassCache.shared();
                } catch (Throwable t) {
                    failure[0] = t;
                }
            }, "cache-dcl-worker");
            synchronized (ScriptClassCache.class) {
                worker.start();
                long deadline = System.currentTimeMillis() + 5000L;
                while (worker.getState() != Thread.State.BLOCKED && System.currentTimeMillis() < deadline) {
                    Thread.sleep(10L);
                }
                Assert.assertEquals("worker must be parked on the class monitor", Thread.State.BLOCKED, worker.getState());
                setStatic(ScriptClassCache.class, "shared", installed);
            }
            worker.join(5000L);
            Assert.assertNull("worker must not fail: " + failure[0], failure[0]);
            Assert.assertSame("the cache installed meanwhile is reused", installed, observed[0]);
        } finally {
            setStatic(ScriptClassCache.class, "shared", previous);
        }
    }
}
