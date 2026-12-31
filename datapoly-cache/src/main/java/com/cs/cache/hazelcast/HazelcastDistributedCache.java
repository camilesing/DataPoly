// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.cache.hazelcast;

import com.cs.cache.DistributedCache;
import com.hazelcast.core.HazelcastInstance;

import java.util.*;
import java.util.concurrent.TimeUnit;

public class HazelcastDistributedCache implements DistributedCache {

    private final HazelcastInstance instance;
    private final String name;

    public HazelcastDistributedCache(HazelcastInstance instance, String name) {
        this.instance = Objects.requireNonNull(instance, "instance must not be null");
        this.name = Objects.requireNonNull(name, "cache name must not be null");
    }

    @Override
    public String getName() {
        return this.name;
    }

    @Override
    public <T> T get(String key, Class<T> type) {
        Object value = instance.getMap(name).get(key);
        return Optional.ofNullable(value).map(v -> type.cast(v)).orElse(null);
    }

    @Override
    public void put(String key, Object value, long expire, TimeUnit unit) {
        if (expire > 0) {
            instance.getMap(name).put(key, value, expire, unit);
        } else {
            instance.getMap(name).put(key, value);
        }
    }

    @Override
    public void evict(String key) {
        // remove() is cluster-wide invalidation; evict() would only clear this member's
        // entry and leave every other node serving the stale value
        instance.getMap(name).remove(key);
    }
}
