// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.cache.redis;

import cn.hutool.json.JSONUtil;
import org.junit.Before;
import org.junit.Test;

import java.util.*;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class RedisCacheMapTest {

    private RedisTestSupport.FakePool pool;
    private RedisCacheMap<Map<String, Object>> map;

    @Before
    public void setUp() {
        pool = new RedisTestSupport.FakePool();
        map = new RedisCacheMap<>("ht", new JedisClient(pool),
                (Class<Map<String, Object>>) (Class<?>) Map.class);
    }

    private Map<String, Object> row(String key, int value) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put(key, value);
        return row;
    }

    @Test
    public void testSizeAndEmptinessTrackBackingHash() {
        assertTrue(map.isEmpty());
        map.put("a", row("v", 1));
        assertEquals(1, map.size());
        assertFalse(map.isEmpty());
    }

    @Test
    public void testPutReturnsPreviousValueAndRoundTripsValues() {
        assertNull(map.put("a", row("v", 1)));
        assertEquals(row("v", 1), map.get("a"));
        assertEquals(row("v", 1), map.put("a", row("v", 2)));
        assertEquals(row("v", 2), map.get("a"));
    }

    @Test
    public void testContainsKeyAndContainsValue() {
        map.put("a", row("v", 1));
        assertTrue(map.containsKey("a"));
        assertFalse(map.containsKey("b"));
        assertTrue(map.containsValue(row("v", 1)));
        assertFalse(map.containsValue(row("v", 9)));
    }

    @Test
    public void testRemoveReturnsPreviousValue() {
        map.put("a", row("v", 1));
        assertEquals(row("v", 1), map.remove("a"));
        assertNull(map.get("a"));
        assertNull(map.remove("a"));
    }

    @Test
    public void testPutAllWritesThroughAndIgnoresEmptyInput() {
        Map<String, Map<String, Object>> batch = new LinkedHashMap<>();
        batch.put("a", row("v", 1));
        batch.put("b", row("v", 2));
        map.putAll(batch);
        assertEquals(2, map.size());

        map.putAll(null);
        map.putAll(new HashMap<String, Map<String, Object>>());
        assertEquals(2, map.size());
    }

    @Test
    public void testKeySetValuesEntrySetFromSnapshot() {
        map.put("a", row("v", 1));
        map.put("b", row("v", 2));
        assertEquals(new HashSet<>(Arrays.asList("a", "b")), map.keySet());
        assertEquals(2, map.values().size());
        assertTrue(map.values().contains(row("v", 1)));
        assertEquals(2, map.entrySet().size());
    }

    @Test
    public void testStringValuesRoundTripAsThemselves() {
        // a String is a value like any other: it goes through the codec and reads back as itself — it used
        // to be stored as bare text, so reading one had to skip the JSON parser or it threw
        RedisCacheMap<String> strings = new RedisCacheMap<>("ht-strings", new JedisClient(pool), String.class);
        assertNull(strings.get("k"));
        assertNull(strings.put("k", "abc"));
        assertArrayEquals(RedisCodec.toStored("abc"), pool.jedis.storedHashValue("ht-strings", "k"));
        assertEquals("abc", strings.get("k"));
        assertTrue(strings.containsValue("abc"));

        // text that happens to look like JSON is still text, byte for byte
        assertEquals("abc", strings.put("k", "{\"a\":1}"));
        assertEquals("{\"a\":1}", strings.get("k"));
        assertEquals(Collections.singleton("k"), strings.keySet());
        assertEquals(Collections.singletonList("{\"a\":1}"), new ArrayList<>(strings.values()));
        assertEquals(1, strings.entrySet().size());
        assertEquals("{\"a\":1}", strings.entrySet().iterator().next().getValue());

        assertEquals("{\"a\":1}", strings.remove("k"));
        assertNull(strings.get("k"));
        assertNull(strings.remove("k"));
    }

    @Test
    public void testValuesKeepTheirTypes() {
        // a hash value goes through the codec like a cache entry does, so it keeps its types as well
        Map<String, Object> row = RedisTestSupport.sampleRow();
        map.put("a", row);
        RedisTestSupport.assertSameRow("row", row, map.get("a"));
        RedisTestSupport.assertSameRow("row", row, map.values().iterator().next());
        // put answers the value it replaced, as its own type
        RedisTestSupport.assertSameRow("replaced value", row, map.put("a", RedisTestSupport.sampleRow()));
    }

    @Test
    public void testLegacyJsonEntryIsAMissAndIsRemoved() {
        // the token map was written as hutool JSON before the codec changed: such an entry is a miss, and
        // no later read trips over it either
        Map<String, Object> row = RedisTestSupport.sampleRow();
        pool.jedis.hashes.computeIfAbsent("ht", k -> new HashMap<String, String>()).put("a", JSONUtil.toJsonStr(row));
        pool.jedis.hashes.get("ht").put("b", JSONUtil.toJsonStr(row));

        assertNull(map.get("a"));
        assertFalse("dropped by the read that could not decode it", map.containsKey("a"));

        // a read over the whole hash drops it as well
        assertEquals(0, map.values().size());
        assertTrue(map.isEmpty());
    }

    @Test
    public void testNullValueIsRejected() {
        // a null has no stored form; it never reaches Redis (it used to fail inside Jedis, at hset / hmset)
        try {
            map.put("a", null);
            fail("a null value must be rejected");
        } catch (NullPointerException expected) {
        }
        assertFalse(map.containsKey("a"));
        try {
            map.putAll(Collections.<String, Map<String, Object>>singletonMap("a", null));
            fail("a null value must be rejected");
        } catch (NullPointerException expected) {
        }
        assertFalse(map.containsKey("a"));
    }

    @Test
    public void testClearDropsWholeHash() {
        map.put("a", row("v", 1));
        map.clear();
        assertTrue(map.isEmpty());
        assertFalse(pool.jedis.hashes.containsKey("ht"));
    }
}
