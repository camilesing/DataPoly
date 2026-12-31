// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.cache.redis;

import redis.clients.jedis.Jedis;

import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * A {@link Map} on one Redis hash: field names are the keys, and values go through {@link RedisCodec}
 * and come back as the type {@code V} they were given.
 */
public class RedisCacheMap<V> implements Map<String, V> {

    private final String hashTableKey;
    private final byte[] table;
    private final JedisClient jedisClient;
    private final Class<V> valueClazz;

    public RedisCacheMap(String hashTableKey, JedisClient jedisClient, Class<V> clazz) {
        this.hashTableKey = hashTableKey;
        this.table = RedisCodec.utf8(hashTableKey);
        this.jedisClient = jedisClient;
        this.valueClazz = clazz;
    }

    @Override
    public int size() {
        Long size = jedisClient.doAction(
                jedis -> jedis.hlen(hashTableKey)
        );
        return null == size ? 0 : size.intValue();
    }

    @Override
    public boolean isEmpty() {
        return 0 == size();
    }

    @Override
    public boolean containsKey(Object o) {
        return jedisClient.doAction(
                jedis -> jedis.hexists(hashTableKey, o.toString())
        );
    }

    @Override
    public boolean containsValue(Object o) {
        return snapshot().containsValue(o);
    }

    @Override
    public V get(Object o) {
        String field = o.toString();
        return jedisClient.doAction(jedis -> fromStored(jedis, field, jedis.hget(table, RedisCodec.utf8(field))));
    }

    @Override
    public V put(String k, V v) {
        byte[] stored = RedisCodec.toStored(v);
        return jedisClient.doAction(jedis -> {
            byte[] previous = jedis.hget(table, RedisCodec.utf8(k));
            if (null != stored) {
                // null: not serializable (reported by the codec), so nothing is written
                jedis.hset(table, RedisCodec.utf8(k), stored);
            }
            return fromStored(jedis, k, previous);
        });
    }

    @Override
    public V remove(Object o) {
        String field = o.toString();
        return jedisClient.doAction(jedis -> {
            byte[] previous = jedis.hget(table, RedisCodec.utf8(field));
            jedis.hdel(table, RedisCodec.utf8(field));
            return fromStored(jedis, field, previous);
        });
    }

    @Override
    public void putAll(Map<? extends String, ? extends V> map) {
        if (null == map || map.isEmpty()) {
            // HMSET with zero pairs is a protocol error on the Redis side
            return;
        }
        Map<byte[], byte[]> values = new HashMap<>();
        map.forEach((k, v) -> {
            byte[] stored = RedisCodec.toStored(v);
            if (null != stored) {
                values.put(RedisCodec.utf8(k), stored);
            }
        });
        if (values.isEmpty()) {
            return;
        }
        jedisClient.doConsume(
                jedis -> jedis.hmset(table, values)
        );
    }

    @Override
    public void clear() {
        jedisClient.doConsume(
                jedis -> jedis.del(hashTableKey)
        );
    }

    @Override
    public Set<String> keySet() {
        return jedisClient.doAction(
                jedis -> jedis.hkeys(hashTableKey)
        );
    }

    @Override
    public Collection<V> values() {
        return snapshot().values();
    }

    @Override
    public Set<Entry<String, V>> entrySet() {
        return snapshot().entrySet();
    }

    /**
     * Full in-memory copy of the hash — backs the value-view operations that have no Redis-side shortcut.
     * A value that cannot be read is left out, as it is a miss everywhere else.
     */
    private Map<String, V> snapshot() {
        return jedisClient.doAction(jedis -> {
            Map<byte[], byte[]> raw = jedis.hgetAll(table);
            Map<String, V> result = new LinkedHashMap<>(null == raw ? 4 : raw.size());
            if (null != raw) {
                raw.forEach((field, stored) -> {
                    String key = new String(field, StandardCharsets.UTF_8);
                    V value = fromStored(jedis, key, stored);
                    if (null != value) {
                        result.put(key, value);
                    }
                });
            }
            return result;
        });
    }

    /**
     * A stored value as its type. One that cannot be read — see {@link RedisCodec#fromStored} — is a
     * miss, and is removed on the same connection so that no later read trips over it again.
     */
    private V fromStored(Jedis jedis, String field, byte[] stored) {
        Object value = RedisCodec.fromStored(stored);
        if (null == value) {
            if (null != stored) {
                jedis.hdel(table, RedisCodec.utf8(field));
            }
            return null;
        }
        return valueClazz.cast(value);
    }
}
