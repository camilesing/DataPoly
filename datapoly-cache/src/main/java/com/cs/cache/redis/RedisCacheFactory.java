// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.cache.redis;

import com.cs.cache.*;

import jakarta.annotation.Resource;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class RedisCacheFactory implements CacheFactory {

    private Map<String, RedisDistributedCache> cacheMap = new ConcurrentHashMap<>();

    @Resource
    private JedisClient jedisClient;

    @Override
    public <T> Map<String, T> getCacheMap(String key, Class<T> clazz) {
        return new RedisCacheMap<>(key, jedisClient, clazz);
    }

    @Override
    public DistributedCache getDistributedCache(String name) {
        return cacheMap.computeIfAbsent(name, key -> new RedisDistributedCache(key, jedisClient));
    }
}
