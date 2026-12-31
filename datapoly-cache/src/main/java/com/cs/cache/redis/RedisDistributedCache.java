// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.cache.redis;

import com.cs.cache.DistributedCache;

import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * The {@link DistributedCache} on Redis: one string entry per key, under {@code name#key}. Values go
 * through {@link RedisCodec}, which hands them back as the types they were given.
 */
public class RedisDistributedCache implements DistributedCache {

    private static final String FORMAT = "%s#%s";

    private final String name;
    private final JedisClient client;

    public RedisDistributedCache(String name, JedisClient client) {
        this.name = Objects.requireNonNull(name, "cache name must not be null");
        this.client = Objects.requireNonNull(client, "client must not be null");
    }

    @Override
    public String getName() {
        return this.name;
    }

    @Override
    public <T> T get(String key, Class<T> type) {
        byte[] redisKey = redisKey(key);
        byte[] stored = client.doAction(jedis -> jedis.get(redisKey));
        if (null == stored) {
            return null;
        }
        Object value = RedisCodec.fromStored(stored);
        if (null == value) {
            // there, but not readable (see RedisCodec.fromStored): a miss — and dropped right here,
            // because nothing else would ever remove it
            evict(key);
            return null;
        }
        return type.cast(value);
    }

    @Override
    public void put(String key, Object value, long expire, TimeUnit unit) {
        if (null == value) {
            // nothing to store — the Hazelcast backend reads a null value back as a miss too
            evict(key);
            return;
        }
        byte[] redisVal = RedisCodec.toStored(value);
        if (null == redisVal) {
            // not serializable (reported by the codec): the response is still answered, only not cached
            return;
        }
        byte[] redisKey = redisKey(key);
        client.doConsume(jedis -> {
            if (expire > 0) {
                // one atomic SET with EX: a crash between SET and EXPIRE used to leave the
                // key forever; sub-second TTLs round up to 1s instead of truncating to 0
                long seconds = Math.max(1L, unit.toSeconds(expire));
                jedis.setex(redisKey, seconds, redisVal);
            } else {
                jedis.set(redisKey, redisVal);
            }
        });
    }

    @Override
    public void evict(String key) {
        byte[] redisKey = redisKey(key);
        client.doConsume(jedis -> {
            jedis.del(redisKey);
        });
    }

    /**
     * A stored value is binary, so the commands are the byte[] ones. The key is encoded exactly as the
     * String commands encode it, which keeps every entry where the previous version put it.
     */
    private byte[] redisKey(String key) {
        return RedisCodec.utf8(String.format(FORMAT, name, key));
    }
}
