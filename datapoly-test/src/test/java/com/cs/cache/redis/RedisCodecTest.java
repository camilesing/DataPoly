// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.cache.redis;

import com.cs.common.dto.ResultEntity;
import org.junit.Test;

import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.Assert.*;

/**
 * The stored form itself: what an entry looks like, what it may contain, and what is refused.
 */
public class RedisCodecTest {

    @Test
    public void anEntryIsAMarkerFollowedByTheSerializationStream() {
        byte[] stored = RedisCodec.toStored("abc");

        assertEquals((byte) RedisCodec.FORMAT, stored[0]);
        // AC ED 00 05: the header ObjectOutputStream writes, right after the marker
        assertEquals((byte) 0xAC, stored[1]);
        assertEquals((byte) 0xED, stored[2]);
        assertEquals("abc", RedisCodec.fromStored(stored));
    }

    @Test
    public void roundTripsWhatAResultIsMadeOf() {
        // JDK value types, in their packages and sub-packages, in arrays of every kind; this project's own
        Map<String, Object> value = RedisTestSupport.sampleRow();
        value.put("concurrent", new ConcurrentHashMap<String, Object>());
        value.put("matrix", new int[][]{{1}, {2, 3}});
        value.put("typed", new Timestamp[]{Timestamp.valueOf("2024-01-01 00:00:00")});
        value.put("result", ResultEntity.success("ok"));

        Map<?, ?> read = (Map<?, ?>) readable(value);
        RedisTestSupport.assertSameRow("value", value, read);
    }

    @Test
    public void refusesClassesACachedValueIsNotMadeOf() throws Exception {
        // deserialization instantiates whatever the bytes name; none of these is instantiated
        assertNull(readable(new java.io.File("/etc/hosts")));
        assertNull(readable(new java.net.URL("http://example.invalid/")));
        // nor through an array, nor as a value inside something allowed
        assertNull(readable(new Object[]{"ok", new java.io.File("/etc/hosts")}));
        Map<String, Object> holder = new HashMap<>();
        holder.put("file", new java.io.File("/etc/hosts"));
        assertNull(readable(holder));
        // a serializable lambda is a SerializedLambda (java.lang.invoke): code re-created from the bytes,
        // not data — so an otherwise allowed collection holding one is refused as well
        Comparator<String> byLength = (Serializable & Comparator<String>) (a, b) -> a.length() - b.length();
        PriorityQueue<String> queue = new PriorityQueue<>(byLength);
        queue.add("a");
        assertNotNull("the stream itself is well formed", RedisCodec.toStored(queue));
        assertNull(readable(queue));
    }

    @Test
    public void nothingStoredIsNothingRead() {
        assertNull(RedisCodec.fromStored(null));
        assertNull(RedisCodec.fromStored(new byte[0]));
        // the previous version's format, text
        assertNull(RedisCodec.fromStored("{\"code\":0}".getBytes(StandardCharsets.UTF_8)));
        assertNull(RedisCodec.fromStored("abc".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    public void keysAreEncodedAsUtf8() {
        // a non-ASCII key: the ASCII round trip held for any ASCII-compatible charset and proved nothing
        // (the cache#key layout itself is covered by RedisDistributedCacheTest)
        String key = "演示#键";
        assertArrayEquals(key.getBytes(StandardCharsets.UTF_8), RedisCodec.utf8(key));
        assertEquals(key, new String(RedisCodec.utf8(key), StandardCharsets.UTF_8));
    }

    @Test
    public void aNullHasNoStoredForm() {
        try {
            RedisCodec.toStored(null);
            fail("a null value must be refused up front: serialized, it could only ever be read as a miss");
        } catch (NullPointerException expected) {
        }
    }

    @Test
    public void aValueWithNoStoredFormIsNotStored() {
        // Object has no serialization; the codec reports it and answers null instead of throwing
        assertNull(RedisCodec.toStored(new Object()));
    }

    private static Object readable(Object value) {
        return RedisCodec.fromStored(RedisCodec.toStored(value));
    }
}
