// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.cache.redis;

import com.cs.common.dto.ResultEntity;
import org.apache.commons.pool2.BasePooledObjectFactory;
import org.apache.commons.pool2.PooledObject;
import org.apache.commons.pool2.impl.DefaultPooledObject;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.util.Pool;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.Assert.*;

/**
 * Hand-written jedis fakes: an in-memory Jedis subclass plus a Pool that hands it out,
 * so RedisCacheMap / RedisDistributedCache run their real lambda bodies without a server.
 * A loopback ServerSocket backs the Jedis constructor because Jedis 4+ may establish the
 * TCP connection eagerly; no Redis protocol is ever spoken (all commands are overridden).
 *
 * <p>Values are binary since the codec moved off JSON, so the byte[] commands are overridden as well.
 * Both views share one store: keys and values of a byte[] command are wrapped as Latin-1 (every byte
 * survives), which is also how a test plants an entry in the previous version's plain-text format.
 */
public final class RedisTestSupport {

    private static final ServerSocket DUMMY_SERVER = createDummyServer();

    private RedisTestSupport() {
    }

    private static ServerSocket createDummyServer() {
        try {
            return new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        } catch (Exception e) {
            throw new IllegalStateException("Cannot open dummy server socket for jedis fake", e);
        }
    }

    /**
     * A response as an engine hands it out: rows are LinkedHashMaps of whatever the JDBC driver returned.
     * The value types are the ones a JSON round trip did not survive — times came back as Longs, a small
     * Long as an Integer, a UUID as a String, every container as one of hutool's own — plus a null
     * element, which a JSONArray simply dropped.
     */
    public static ResultEntity<Object> sampleResponse() {
        return ResultEntity.success(new ArrayList<>(Collections.singletonList(sampleRow())));
    }

    /** One row of {@link #sampleResponse()}. */
    public static Map<String, Object> sampleRow() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("ts", Timestamp.valueOf("2023-11-15 06:13:20.123"));
        row.put("dec", new BigDecimal("1234567890.123456789"));
        row.put("bigLong", 9007199254740993L);
        row.put("smallLong", 7L);
        row.put("i", 42);
        row.put("ldt", LocalDateTime.of(2024, 1, 2, 3, 4, 5, 123456789));
        row.put("date", new Date(1700000000123L));
        row.put("list", new ArrayList<>(Arrays.asList("a", 1L, null)));
        row.put("nested", new LinkedHashMap<>(Collections.singletonMap("k", "v")));
        row.put("none", null);
        row.put("bytes", new byte[]{1, 2, (byte) 0xFF});
        row.put("uuid", UUID.fromString("00000000-0000-0000-0000-000000000001"));
        return row;
    }

    /** One value of the same kind as another: the same class, and equal — deep, so arrays and nulls count. */
    public static void assertSameValue(String what, Object expected, Object actual) {
        if (null == expected) {
            assertNull(what + " must stay null", actual);
            return;
        }
        assertNotNull(what + " must not be null", actual);
        assertEquals(what + " must keep its type", expected.getClass(), actual.getClass());
        assertTrue(what + " must keep its value, expected " + expected + " but got " + actual,
                Objects.deepEquals(expected, actual));
    }

    /**
     * Two maps of the same kind: the same class and key order, and each value of the same kind. Column by
     * column, because a Map's own equals cannot tell two equal byte[] apart.
     */
    public static void assertSameRow(String what, Map<?, ?> expected, Map<?, ?> actual) {
        assertEquals(what + " keeps its Map", expected.getClass(), actual.getClass());
        assertEquals(what + ": column order", new ArrayList<>(expected.keySet()), new ArrayList<>(actual.keySet()));
        for (Object column : expected.keySet()) {
            assertSameValue(what + ": " + column, expected.get(column), actual.get(column));
        }
    }

    /** {@link #sampleResponse()} as read back: every container its own class, every value its own type and value. */
    public static void assertSameResponse(String what, ResultEntity<?> expected, ResultEntity<?> actual) {
        assertEquals(what + ": status code", expected.getCode(), actual.getCode());
        assertEquals(what + ": message", expected.getMessage(), actual.getMessage());
        List<?> expectedRows = (List<?>) expected.getData();
        List<?> actualRows = (List<?>) actual.getData();
        assertEquals(what + ": the rows keep their List", expectedRows.getClass(), actualRows.getClass());
        assertEquals(what + ": row count", expectedRows.size(), actualRows.size());
        for (int i = 0; i < expectedRows.size(); i++) {
            assertSameRow(what + ": row " + i, (Map<?, ?>) expectedRows.get(i), (Map<?, ?>) actualRows.get(i));
        }
    }

    public static class FakeJedis extends Jedis {
        public final Map<String, Map<String, String>> hashes = new HashMap<>();
        public final Map<String, String> strings = new HashMap<>();
        public final List<String> expireCalls = new ArrayList<>();
        public final List<String> setexCalls = new ArrayList<>();

        public FakeJedis() {
            super("localhost", DUMMY_SERVER.getLocalPort());
        }

        @Override
        public String ping() {
            return "PONG";
        }

        @Override
        public void close() {
            // never touch the (dummy) connection
        }

        @Override
        public long hlen(String key) {
            Map<String, String> hash = hashes.get(key);
            return null == hash ? 0L : (long) hash.size();
        }

        @Override
        public boolean hexists(String key, String field) {
            Map<String, String> hash = hashes.get(key);
            return null != hash && hash.containsKey(field);
        }

        @Override
        public String hget(String key, String field) {
            Map<String, String> hash = hashes.get(key);
            return null == hash ? null : hash.get(field);
        }

        @Override
        public long hset(String key, String field, String value) {
            hashes.computeIfAbsent(key, k -> new HashMap<String, String>()).put(field, value);
            return 1L;
        }

        @Override
        public long hdel(String key, String... fields) {
            Map<String, String> hash = hashes.get(key);
            if (null == hash) {
                return 0L;
            }
            long removed = 0;
            for (String field : fields) {
                if (null != hash.remove(field)) {
                    removed++;
                }
            }
            return removed;
        }

        @Override
        public String hmset(String key, Map<String, String> map) {
            hashes.computeIfAbsent(key, k -> new HashMap<String, String>()).putAll(map);
            return "OK";
        }

        @Override
        public Set<String> hkeys(String key) {
            Map<String, String> hash = hashes.get(key);
            return null == hash ? new HashSet<String>() : new HashSet<>(hash.keySet());
        }

        @Override
        public Map<String, String> hgetAll(String key) {
            Map<String, String> hash = hashes.get(key);
            return null == hash ? new HashMap<String, String>() : new HashMap<>(hash);
        }

        @Override
        public String get(String key) {
            return strings.get(key);
        }

        @Override
        public String set(String key, String value) {
            strings.put(key, value);
            return "OK";
        }

        @Override
        public String setex(String key, long seconds, String value) {
            setexCalls.add(key + ":" + seconds);
            strings.put(key, value);
            return "OK";
        }

        // ---- the byte[] commands: same store, see the class comment ----

        /** Wraps stored bytes as text, one char per byte, so that both command views address the same entry. */
        private static String text(byte[] bytes) {
            return new String(bytes, StandardCharsets.ISO_8859_1);
        }

        private static byte[] bytes(String text) {
            return text.getBytes(StandardCharsets.ISO_8859_1);
        }

        private Map<String, String> hashForWriting(byte[] key) {
            return hashes.computeIfAbsent(text(key), k -> new HashMap<String, String>());
        }

        /** What a binary command stored under a String-command key; null when there is no entry. */
        public byte[] storedString(String key) {
            String value = strings.get(key);
            return null == value ? null : bytes(value);
        }

        /** What a binary command stored under a String-command key and field; null when there is no entry. */
        public byte[] storedHashValue(String key, String field) {
            Map<String, String> hash = hashes.get(key);
            String value = null == hash ? null : hash.get(field);
            return null == value ? null : bytes(value);
        }

        @Override
        public byte[] get(byte[] key) {
            String value = strings.get(text(key));
            return null == value ? null : bytes(value);
        }

        @Override
        public String set(byte[] key, byte[] value) {
            strings.put(text(key), text(value));
            return "OK";
        }

        @Override
        public String setex(byte[] key, long seconds, byte[] value) {
            setexCalls.add(text(key) + ":" + seconds);
            strings.put(text(key), text(value));
            return "OK";
        }

        @Override
        public long del(byte[] key) {
            return del(new String[]{text(key)});
        }

        @Override
        public byte[] hget(byte[] key, byte[] field) {
            Map<String, String> hash = hashes.get(text(key));
            String value = null == hash ? null : hash.get(text(field));
            return null == value ? null : bytes(value);
        }

        @Override
        public long hset(byte[] key, byte[] field, byte[] value) {
            hashForWriting(key).put(text(field), text(value));
            return 1L;
        }

        @Override
        public long hdel(byte[] key, byte[]... fields) {
            Map<String, String> hash = hashes.get(text(key));
            long removed = 0L;
            if (null != hash) {
                for (byte[] field : fields) {
                    if (null != hash.remove(text(field))) {
                        removed++;
                    }
                }
            }
            return removed;
        }

        @Override
        public String hmset(byte[] key, Map<byte[], byte[]> map) {
            Map<String, String> hash = hashForWriting(key);
            map.forEach((field, value) -> hash.put(text(field), text(value)));
            return "OK";
        }

        @Override
        public Map<byte[], byte[]> hgetAll(byte[] key) {
            Map<String, String> hash = hashes.get(text(key));
            Map<byte[], byte[]> copy = new HashMap<>();
            if (null != hash) {
                hash.forEach((field, value) -> copy.put(bytes(field), bytes(value)));
            }
            return copy;
        }

        @Override
        public long expire(String key, long seconds) {
            expireCalls.add(key + ":" + seconds);
            return 1L;
        }

        @Override
        public long del(String key) {
            return del(new String[]{key});
        }

        @Override
        public long del(String... keys) {
            long removed = 0;
            for (String key : keys) {
                if (null != hashes.remove(key)) {
                    removed++;
                }
                if (null != strings.remove(key)) {
                    removed++;
                }
            }
            return removed;
        }
    }

    public static class FakePool extends Pool<Jedis> {
        public final FakeJedis jedis = new FakeJedis();

        public FakePool() {
            // Jedis 6 的 Pool 直接继承 GenericObjectPool，构造必须给工厂；
            // getResource 已覆写为直接返回 fake，工厂永远不会被实际调用
            super(new BasePooledObjectFactory<Jedis>() {
                @Override
                public Jedis create() {
                    return null;
                }

                @Override
                public PooledObject<Jedis> wrap(Jedis value) {
                    return new DefaultPooledObject<>(value);
                }
            });
        }

        @Override
        public Jedis getResource() {
            return jedis;
        }

        @Override
        public void close() {
            // pool holds no real resources
        }

        @Override
        public void destroy() {
            // pool holds no real resources
        }
    }
}
