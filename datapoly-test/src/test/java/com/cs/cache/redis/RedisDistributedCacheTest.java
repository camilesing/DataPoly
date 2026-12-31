// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.cache.redis;

import cn.hutool.json.JSONUtil;
import com.cs.common.dto.ResultEntity;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class RedisDistributedCacheTest {

    private RedisTestSupport.FakePool pool;

    @Before
    public void setUp() {
        pool = new RedisTestSupport.FakePool();
    }

    @Test
    public void testConstructorRejectsNulls() {
        try {
            new RedisDistributedCache(null, new JedisClient(pool));
            fail("null cache name must be rejected");
        } catch (NullPointerException expected) {
        }
        try {
            new RedisDistributedCache("name", null);
            fail("null client must be rejected");
        } catch (NullPointerException expected) {
        }
    }

    @Test
    public void testGetMissingKeyReturnsNull() {
        RedisDistributedCache cache = new RedisDistributedCache("demo", new JedisClient(pool));
        assertNull(cache.get("missing", String.class));
    }

    @Test
    public void testPutGetRoundTripUnderNamespacedKey() {
        RedisDistributedCache cache = new RedisDistributedCache("demo", new JedisClient(pool));
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("a", 1);
        cache.put("k", value, 0, TimeUnit.SECONDS);
        // stored under "demo#k", in the codec's format rather than as JSON text
        assertTrue(pool.jedis.strings.containsKey("demo#k"));
        assertTrue(startsWithMarker(pool.jedis.storedString("demo#k")));
        @SuppressWarnings("unchecked")
        Map<String, Object> read = (Map<String, Object>) cache.get("k", Map.class);
        assertEquals(1, read.get("a"));
        assertEquals("demo", cache.getName());
    }

    @Test
    public void testPositiveExpiryUsesAtomicSetex() {
        RedisDistributedCache cache = new RedisDistributedCache("demo", new JedisClient(pool));
        cache.put("k", "v", 30, TimeUnit.SECONDS);
        // SET key value EX 30 in one round trip, no separate EXPIRE
        assertEquals(Collections.singletonList("demo#k:30"), pool.jedis.setexCalls);
        assertTrue(pool.jedis.expireCalls.isEmpty());
    }

    @Test
    public void testSubSecondExpiryRoundsUpToOneSecond() {
        RedisDistributedCache cache = new RedisDistributedCache("demo", new JedisClient(pool));
        cache.put("k", "v", 500, TimeUnit.MILLISECONDS);
        assertEquals(Collections.singletonList("demo#k:1"), pool.jedis.setexCalls);
    }

    @Test
    public void testStringValuesReadBackAsThemselves() {
        // a String is a value like any other: it goes through the codec and reads back as itself, whatever
        // it looks like (it used to be stored as bare text, which JSONUtil could not read back)
        RedisDistributedCache cache = new RedisDistributedCache("demo", new JedisClient(pool));
        for (String value : new String[]{"hello", "123", "true", "", "{\"a\":1}"}) {
            cache.put("k", value, 0, TimeUnit.SECONDS);
            assertEquals(value, cache.get("k", String.class));
        }
    }

    @Test
    public void testValueKeepsItsTypes() {
        // the reason for the codec: Hazelcast hands a value back as the type it was given, and so must this
        RedisDistributedCache cache = new RedisDistributedCache("demo", new JedisClient(pool));
        ResultEntity<Object> response = RedisTestSupport.sampleResponse();
        cache.put("k", response, 0, TimeUnit.SECONDS);

        ResultEntity<Object> read = cache.get("k", ResultEntity.class);
        RedisTestSupport.assertSameResponse("response", response, read);
    }

    @Test
    public void testLegacyJsonEntryIsAMissAndIsRemoved() {
        // an entry the previous version wrote (hutool JSON) can still be in Redis after an upgrade. It must
        // not reach the request path as an exception: it is a miss, and it is dropped, so the next put
        // replaces it instead of every read tripping over it again
        RedisDistributedCache cache = new RedisDistributedCache("demo", new JedisClient(pool));
        pool.jedis.strings.put("demo#k", JSONUtil.toJsonStr(RedisTestSupport.sampleResponse()));

        assertNull(cache.get("k", ResultEntity.class));
        assertFalse("an unreadable entry is dropped", pool.jedis.strings.containsKey("demo#k"));
    }

    @Test
    public void testLegacyPlainTextEntryIsAMissAndIsRemoved() {
        // the script cache (cache.put(key, value, ttl)) stored a String as bare text
        RedisDistributedCache cache = new RedisDistributedCache("demo", new JedisClient(pool));
        pool.jedis.strings.put("demo#k", "written by the previous version");

        assertNull(cache.get("k", String.class));
        assertFalse(pool.jedis.strings.containsKey("demo#k"));
    }

    @Test
    public void testDamagedEntryIsAMissAndIsRemoved() {
        RedisDistributedCache cache = new RedisDistributedCache("demo", new JedisClient(pool));
        pool.jedis.strings.put("demo#k", wrap(new byte[]{RedisCodec.FORMAT, 1, 2, 3}));

        assertNull(cache.get("k", ResultEntity.class));
        assertFalse(pool.jedis.strings.containsKey("demo#k"));
    }

    @Test
    public void testEntryOfAClassACachedValueMayNotHoldIsAMiss() throws IOException {
        // whoever can write to Redis can choose what deserialization instantiates; a class outside the
        // codec's list is not instantiated, and the entry is a miss like any other unreadable one
        RedisDistributedCache cache = new RedisDistributedCache("demo", new JedisClient(pool));
        pool.jedis.strings.put("demo#k", serialized(new java.io.File("/etc/hosts")));

        assertNull(cache.get("k", java.io.File.class));
        assertFalse(pool.jedis.strings.containsKey("demo#k"));
    }

    @Test
    public void testValueThatCannotBeSerializedIsNotCached() {
        // a value with no stored form is reported and skipped: it must not fail the response it belongs to
        RedisDistributedCache cache = new RedisDistributedCache("demo", new JedisClient(pool));
        cache.put("k", new Object(), 0, TimeUnit.SECONDS);
        assertFalse(pool.jedis.strings.containsKey("demo#k"));
    }

    @Test
    public void testPuttingNullClearsTheEntry() {
        // a null value has nothing to store; like on Hazelcast it reads back as a miss
        RedisDistributedCache cache = new RedisDistributedCache("demo", new JedisClient(pool));
        cache.put("k", "v", 0, TimeUnit.SECONDS);
        cache.put("k", null, 0, TimeUnit.SECONDS);
        assertNull(cache.get("k", String.class));
        assertFalse(pool.jedis.strings.containsKey("demo#k"));
    }

    @Test
    public void testEvictDeletesKey() {
        RedisDistributedCache cache = new RedisDistributedCache("demo", new JedisClient(pool));
        cache.put("k", "v", 0, TimeUnit.SECONDS);
        cache.evict("k");
        assertNull(cache.get("k", String.class));
    }

    private static boolean startsWithMarker(byte[] stored) {
        return null != stored && 0 < stored.length && RedisCodec.FORMAT == stored[0];
    }

    /** The bytes an entry holds, as the fake stores them (one char per byte). */
    private static String wrap(byte[] stored) {
        return new String(stored, StandardCharsets.ISO_8859_1);
    }

    /** {@code value} as an entry of the codec's format, serialized by hand — also for classes the codec refuses. */
    private static String serialized(Object value) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(value);
        }
        byte[] stream = bytes.toByteArray();
        byte[] stored = new byte[stream.length + 1];
        stored[0] = RedisCodec.FORMAT;
        System.arraycopy(stream, 0, stored, 1, stream.length);
        return wrap(stored);
    }
}
