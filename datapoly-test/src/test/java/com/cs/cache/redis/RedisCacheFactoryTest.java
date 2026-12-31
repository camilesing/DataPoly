// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.cache.redis;

import com.cs.cache.DistributedCache;
import com.cs.core.datatask.DataTaskTestSupport;
import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class RedisCacheFactoryTest {

    private RedisCacheFactory factory;
    private RedisTestSupport.FakePool pool;

    @Before
    public void setUp() {
        pool = new RedisTestSupport.FakePool();
        factory = new RedisCacheFactory();
        DataTaskTestSupport.setField(factory, "jedisClient", new JedisClient(pool));
    }

    @Test
    public void testCacheMapWritesThroughToJedis() {
        // a value is stored in the codec's format, and comes back as the type it was given
        Map<String, Map<String, Object>> cacheMap =
                factory.getCacheMap("ht", (Class<Map<String, Object>>) (Class<?>) Map.class);
        Map<String, Object> value = new java.util.LinkedHashMap<>();
        value.put("f", 1);
        cacheMap.put("k", value);
        assertTrue(Arrays.equals(RedisCodec.toStored(value), pool.jedis.storedHashValue("ht", "k")));
        assertEquals(value, cacheMap.get("k"));
    }

    @Test
    public void testCacheMapRoundTripsStringValues() {
        Map<String, String> cacheMap = factory.getCacheMap("ht-strings", String.class);
        cacheMap.put("k", "abc");
        assertTrue(Arrays.equals(RedisCodec.toStored("abc"), pool.jedis.storedHashValue("ht-strings", "k")));
        assertEquals("abc", cacheMap.get("k"));
    }

    @Test
    public void testDistributedCacheCachedByName() {
        DistributedCache first = factory.getDistributedCache("cache-a");
        DistributedCache second = factory.getDistributedCache("cache-a");
        assertSame(first, second);
        assertNotSame(first, factory.getDistributedCache("cache-b"));
        assertEquals("cache-a", first.getName());

        first.put("k", "v", 5, TimeUnit.SECONDS);
        assertTrue(pool.jedis.strings.containsKey("cache-a#k"));
    }
}
