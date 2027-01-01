// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import com.cs.cache.CacheFactory;
import com.cs.cache.DistributedCache;
import com.cs.cache.redis.JedisClient;
import com.cs.cache.redis.RedisDistributedCache;
import com.cs.cache.redis.RedisTestSupport;
import com.cs.common.consts.Constants;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.datatask.DataTaskTestSupport;
import groovy.lang.Closure;
import groovy.lang.GString;
import groovy.lang.GroovyShell;
import org.junit.Before;
import org.junit.Test;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * The script-facing {@code cache} module maps get/put/evict onto the API-var distributed
 * cache — one fixed cache name, keys and TTL passed through verbatim — with values of any
 * type the backend keeps, getOrLoad on top of get/put, and the read-back that turns a value
 * the backend cannot keep into an argument error (the Redis backend over the hand-written
 * jedis fake, where a GString is stored and then refused by the codec's class filter).
 */
public class CacheVarModuleTest {

    private static class FakeCache implements DistributedCache {
        final Map<String, Object> store = new LinkedHashMap<>();
        Long putTtl;
        TimeUnit putUnit;
        int evictCalls;

        @Override
        public String getName() {
            return Constants.CACHE_NAME_API_VAR;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T get(String key, Class<T> type) {
            return (T) store.get(key);
        }

        @Override
        public void put(String key, Object value, long expire, TimeUnit unit) {
            putTtl = expire;
            putUnit = unit;
            store.put(key, value);
        }

        @Override
        public void evict(String key) {
            evictCalls++;
            store.remove(key);
        }
    }

    private static CacheFactory factoryOf(DistributedCache cache) {
        return new CacheFactory() {
            @Override
            public <T> Map<String, T> getCacheMap(String key, Class<T> clazz) {
                throw new UnsupportedOperationException("not used by CacheVarModule");
            }

            @Override
            public DistributedCache getDistributedCache(String name) {
                return Constants.CACHE_NAME_API_VAR.equals(name) ? cache : null;
            }
        };
    }

    /** A loader closure as a script writes it: counts its runs, answers what the test wants. */
    private static Closure<Object> loader(AtomicInteger runs, Object answer) {
        return new Closure<Object>(null) {
            public Object doCall() {
                runs.incrementAndGet();
                return answer;
            }
        };
    }

    private FakeCache cache;
    private CacheVarModule module;

    @Before
    public void setUp() {
        cache = new FakeCache();
        module = new CacheVarModule();
        DataTaskTestSupport.setField(module, "cacheFactory", factoryOf(cache));
    }

    @Test
    public void varModuleNameIsCache() {
        assertEquals("cache", module.getVarModuleName());
    }

    @Test
    public void getReturnsCachedString() {
        cache.store.put("greeting", "hello");
        assertEquals("hello", module.get("greeting"));
        assertNull(module.get("missing"));
    }

    @Test
    public void putStoresValueWithSecondBasedTtl() {
        module.put("greeting", "hello", 120);
        assertEquals("hello", cache.store.get("greeting"));
        assertEquals(Long.valueOf(120), cache.putTtl);
        assertEquals(TimeUnit.SECONDS, cache.putUnit);
        // round trip through the same module
        assertEquals("hello", module.get("greeting"));
    }

    @Test
    public void evictRemovesTheKey() {
        module.put("greeting", "hello", 60);
        module.evict("greeting");
        assertEquals(1, cache.evictCalls);
        assertTrue(cache.store.isEmpty());
        assertNull(module.get("greeting"));
    }

    // ----------------------------------------------------------- typed values and getOrLoad (C5)

    @Test
    public void getAnswersTheValueAsTheTypePutWrote() {
        module.put("n", 42, 60);
        module.put("dec", new BigDecimal("1.25"), 60);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("a", 1);
        module.put("row", row, 60);
        assertEquals(42, module.get("n"));
        assertEquals(new BigDecimal("1.25"), module.get("dec"));
        // the fake keeps references: the very map comes back, a real backend the equal one
        assertSame(row, module.get("row"));
    }

    @Test
    public void putRefusesANullValue() {
        try {
            module.put("nothing", null, 60);
            fail("there is no null to store");
        } catch (CommonException e) {
            assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            assertTrue(e.getMessage(), e.getMessage().contains("null"));
        }
        assertTrue(cache.store.isEmpty());
    }

    @Test
    public void getOrLoadRunsTheLoaderOnceAndStoresItsAnswer() {
        AtomicInteger runs = new AtomicInteger();
        Object first = module.getOrLoad("k", 90, loader(runs, "v"));
        assertEquals("v", first);
        assertEquals(1, runs.get());
        // stored for the given TTL, like a put
        assertEquals("v", cache.store.get("k"));
        assertEquals(Long.valueOf(90), cache.putTtl);
        assertEquals(TimeUnit.SECONDS, cache.putUnit);
        // the second call is served from the cache: the loader does not run again
        assertEquals("v", module.getOrLoad("k", 90, loader(runs, "other")));
        assertEquals(1, runs.get());
    }

    @Test
    public void aLoaderAnsweringNullStoresNothingAndIsAskedAgain() {
        AtomicInteger runs = new AtomicInteger();
        assertNull(module.getOrLoad("n", 60, loader(runs, null)));
        assertTrue(cache.store.isEmpty());
        assertNull(module.getOrLoad("n", 60, loader(runs, null)));
        assertEquals(2, runs.get());
    }

    @Test
    public void getOrLoadWithoutALoaderIsAnArgumentError() {
        try {
            module.getOrLoad("k", 60, null);
            fail("a loader is required");
        } catch (CommonException e) {
            assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    /**
     * The reason put reads back: on the Redis backend a GString is serializable, so it is written, and then the
     * codec's class filter refuses groovy.lang on the way out — the entry became a miss. A non-serializable value
     * was never written. Both are argument errors now, naming the class; a JDK value is kept and read back whole.
     */
    @Test
    public void aValueTheRedisBackendCannotKeepIsAnArgumentError() {
        RedisTestSupport.FakePool pool = new RedisTestSupport.FakePool();
        CacheVarModule redisBacked = new CacheVarModule();
        DataTaskTestSupport.setField(redisBacked, "cacheFactory", factoryOf(
                new RedisDistributedCache(Constants.CACHE_NAME_API_VAR, new JedisClient(pool))));
        String prefix = Constants.CACHE_NAME_API_VAR + "#";

        GString gstring = (GString) new GroovyShell().evaluate("\"user-${1}\"");
        try {
            redisBacked.put("g", gstring, 60);
            fail("a GString is a miss on the Redis backend and must be refused");
        } catch (CommonException e) {
            assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            // the class the script made: GStringImpl, in the Groovy runtime's package, nowhere near the codec's list
            assertTrue(e.getMessage(), e.getMessage().contains("GString"));
        }
        // the refused entry is gone, as the codec's own eviction leaves it
        assertFalse(pool.jedis.strings.containsKey(prefix + "g"));
        try {
            redisBacked.put("o", new Object(), 60);
            fail("a value that is not serializable must be refused");
        } catch (CommonException e) {
            assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            assertTrue(e.getMessage(), e.getMessage().contains("java.lang.Object"));
        }
        assertFalse(pool.jedis.strings.containsKey(prefix + "o"));

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("a", 1);
        row.put("d", new BigDecimal("1.25"));
        redisBacked.put("row", row, 60);
        Map<?, ?> back = (Map<?, ?>) redisBacked.get("row");
        assertEquals(new BigDecimal("1.25"), back.get("d"));
        AtomicInteger runs = new AtomicInteger();
        assertEquals("loaded", redisBacked.getOrLoad("fresh", 60, loader(runs, "loaded")));
        assertEquals("loaded", redisBacked.getOrLoad("fresh", 60, loader(runs, "other")));
        assertEquals(1, runs.get());
    }
}
