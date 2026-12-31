// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.cache.hazelcast;

import com.cs.cache.*;
import com.hazelcast.core.HazelcastInstance;

import jakarta.annotation.Resource;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class HazelcastCacheFactory implements CacheFactory {

    private Map<String, HazelcastDistributedCache> cacheMap = new ConcurrentHashMap<>();

    @Resource
    private HazelcastInstance hazelcastInstance;

    @Override
    public <T> Map<String, T> getCacheMap(String key, Class<T> clazz) {
        return hazelcastInstance.getMap(key);
    }

    @Override
    public DistributedCache getDistributedCache(String name) {
        return cacheMap.computeIfAbsent(name, key -> new HazelcastDistributedCache(hazelcastInstance, key));
    }
}
