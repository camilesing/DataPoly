// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.cache.redis;

import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * How the Redis backend stores a value: Java serialization behind a one-byte format marker.
 *
 * <p>A cache backend has to hand a value back as the type it was given, which is what the Hazelcast
 * backend does and this one did not. Values went through hutool JSON, which keeps the shape of a bean
 * but not the types inside it: a {@link java.sql.Timestamp}, a {@link java.util.Date} or a
 * {@link java.time.LocalDateTime} came back as a Long, a UUID as a String, a byte[] and every List as a
 * JSONArray (one that drops null elements), every Map as a JSONObject. One API answered from the Redis
 * cache returned differently shaped numbers and times than the same API answered from Hazelcast.
 *
 * <p>Java serialization is the codec because Hazelcast falls back to exactly it for the same values
 * (same payload to within one percent on a response holding all of the above), so the two backends now
 * agree; the classes involved ({@code ResultEntity}, {@code AccessToken} and the JDK value types a
 * result row is made of) are {@code Serializable} already. What it costs: the stored bytes are opaque —
 * no more reading a cached response with redis-cli — and a value is cached only if it is serializable.
 *
 * <p>Format: {@code 0x01} followed by the serialization stream. Keys and field names stay text, encoded
 * as Jedis' String commands encode them, so an entry written by the previous version is found where it
 * was put — and is not understood: that JSON text has no marker, so it is reported and read as a miss.
 */
@Slf4j
final class RedisCodec {

    /** First byte of every entry written here. The previous format (hutool JSON, plain text) cannot start with it. */
    static final byte FORMAT = 0x01;

    /** What a cached value is made of: the JDK's own value types, and this project's classes. */
    private static final List<String> VALUE_PACKAGES = Arrays.asList(
            "java.util.", "java.lang.", "java.math.", "java.sql.", "java.time.", "com.cs.");

    /**
     * Excluded from {@link #VALUE_PACKAGES}: {@code java.lang.invoke} carries {@code SerializedLambda},
     * which re-creates a lambda from the bytes instead of data.
     */
    private static final List<String> EXCLUDED_PACKAGES = Arrays.asList("java.lang.invoke.");

    /** Reasons already reported: a value that can never be cached says so once, not once per request. */
    private static final Set<String> REPORTED = ConcurrentHashMap.newKeySet();

    private RedisCodec() {
    }

    /**
     * The stored form of {@code value}, or null when it has none — it is not serializable — which is
     * reported once. The caller then caches nothing; the value itself is not the cache's to reject.
     *
     * @throws NullPointerException when the value is null (there is no null to store)
     */
    static byte[] toStored(Object value) {
        // ObjectOutputStream would serialize a null; read back it could only be a miss, so refuse it up front
        Objects.requireNonNull(value, "a null value has no stored form");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(value);
        } catch (IOException e) {
            report("a value is not serializable and is not cached: " + e);
            return null;
        }
        byte[] stream = bytes.toByteArray();
        byte[] stored = new byte[stream.length + 1];
        stored[0] = FORMAT;
        System.arraycopy(stream, 0, stored, 1, stream.length);
        return stored;
    }

    /**
     * The value in one stored entry, or null when there is no entry or it cannot be read: written by the
     * previous version, damaged, or planted with a class an entry may not name. Each reason for the
     * latter is reported once; the caller treats it as a miss and drops the entry.
     */
    static Object fromStored(byte[] stored) {
        if (null == stored) {
            return null;
        }
        if (0 == stored.length || FORMAT != stored[0]) {
            report("an entry is not in the current format (written by an earlier version) and is read as a miss");
            return null;
        }
        ClassFilter filter = new ClassFilter();
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(stored, 1, stored.length - 1))) {
            ObjectInputFilter global = ObjectInputFilter.Config.getSerialFilter();
            // a filter set on the stream replaces the JVM-wide one, so the operator's jdk.serialFilter is merged in
            in.setObjectInputFilter(null == global ? filter : ObjectInputFilter.merge(global, filter));
            return in.readObject();
        } catch (IOException | ClassNotFoundException | RuntimeException e) {
            report(null == filter.rejected
                    ? "an entry is unreadable and is read as a miss: " + e
                    : filter.rejected.getName() + " is not a class a cached value may hold; the entry is read as a miss");
            return null;
        }
    }

    /**
     * Key and field names as Jedis sends them for its String commands (UTF-8), so an entry stays under
     * the key the previous version wrote.
     */
    static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static void report(String reason) {
        if (REPORTED.add(reason)) {
            log.warn("Redis cache: {}", reason);
        }
    }

    private static boolean isValueClass(Class<?> clazz) {
        String name = clazz.getName();
        for (String excluded : EXCLUDED_PACKAGES) {
            if (name.startsWith(excluded)) {
                return false;
            }
        }
        for (String valuePackage : VALUE_PACKAGES) {
            if (name.startsWith(valuePackage)) {
                return true;
            }
        }
        return false;
    }

    /**
     * What deserialization may instantiate. It instantiates whatever class the bytes name, so the bytes
     * are only as trustworthy as whoever can write to Redis — and every known gadget chain needs a class
     * from a library (collections, groovy, spring, the JDK's own internals) that no cached value is made
     * of. Defence in depth for a cache, not a sandbox: only what {@link #VALUE_PACKAGES} names gets
     * through. An array is judged by what it holds, and one of primitives holds no object at all.
     *
     * <p>One instance per stream, because it remembers the class it rejected for the report — the
     * exception the stream then raises does not name it.
     */
    private static final class ClassFilter implements ObjectInputFilter {

        private volatile Class<?> rejected;

        @Override
        public Status checkInput(FilterInfo info) {
            Class<?> clazz = info.serialClass();
            if (null == clazz) {
                return Status.UNDECIDED;
            }
            while (clazz.isArray()) {
                clazz = clazz.getComponentType();
            }
            if (clazz.isPrimitive() || isValueClass(clazz)) {
                return Status.UNDECIDED;
            }
            rejected = clazz;
            return Status.REJECTED;
        }
    }
}
