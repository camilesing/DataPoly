// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import com.cs.cache.*;
import com.cs.common.consts.Constants;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.common.service.VarModuleInterface;
import com.cs.core.exec.annotation.*;
import com.cs.core.exec.annotation.Module;
import groovy.lang.Closure;
import org.springframework.stereotype.Service;

import jakarta.annotation.Resource;
import java.util.concurrent.TimeUnit;

/**
 * The script-facing cache: values under keys, in one fixed distributed cache. A value is anything the backend
 * keeps and hands back as the type it was given — a String, a number, a Map, a List. The Redis backend stores
 * through {@code RedisCodec}, whose class filter admits the JDK's value packages and this project's own only,
 * and reads a planted or undecodable entry as a miss; a value outside that filter (a GString, a groovy.json
 * container) or one that is not serializable would therefore vanish silently: {@link #put} reads the entry back
 * and makes such a value an argument error naming its class instead.
 */
@Service
@Module(CacheVarModule.VAR_NAME)
public class CacheVarModule implements VarModuleInterface {

    protected static final String VAR_NAME = "cache";

    @Resource
    private CacheFactory cacheFactory;

    @Override
    public String getVarModuleName() {
        return VAR_NAME;
    }

    private DistributedCache getDistributedCache() {
        return cacheFactory.getDistributedCache(Constants.CACHE_NAME_API_VAR);
    }

    /** The value under the key as it was stored, whatever its type; null when there is none. */
    @Comment("comment.cache.get")
    public Object get(@Comment("comment.param.key") String key) {
        DistributedCache cache = getDistributedCache();
        return cache.get(key, Object.class);
    }

    /**
     * Stores the value under the key for ttl seconds, then reads it back: a value the backend did not keep —
     * not serializable, or a class its filter does not admit — is an argument error naming the class, here and
     * now, instead of a miss on the next get. A null value is refused the same way: there is no null to store.
     */
    @Comment("comment.cache.put")
    public void put(@Comment("comment.param.key") String key, @Comment("comment.param.paramValue") Object value, @Comment("comment.param.ttl") long ttl) {
        if (null == value) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "cache.put: a null value cannot be cached [" + key + "]");
        }
        DistributedCache cache = getDistributedCache();
        cache.put(key, value, ttl, TimeUnit.SECONDS);
        if (null == cache.get(key, Object.class)) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "cache.put: a value of class " + value.getClass().getName()
                            + " cannot be cached (not serializable, or a class the cache does not admit) [" + key + "]");
        }
    }

    /**
     * The value under the key, loading it when there is none: the closure runs, its answer is stored for
     * ttlSeconds (the same rule as {@link #put}) and returned. No single-flight — concurrent misses on one key
     * may each run the closure, so it must be safe to run more than once. An answer of null stores nothing
     * (there is no null to store) and the next call asks the closure again.
     */
    @Comment("comment.cache.getOrLoad")
    public Object getOrLoad(@Comment("comment.param.key") String key, @Comment("comment.param.ttl") long ttlSeconds,
                            @Comment("comment.param.loader") Closure loader) {
        if (null == loader) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "cache.getOrLoad: a loader closure is required [" + key + "]");
        }
        Object cached = get(key);
        if (null != cached) {
            return cached;
        }
        Object loaded = loader.call();
        if (null != loaded) {
            put(key, loaded, ttlSeconds);
        }
        return loaded;
    }

    @Comment("comment.cache.evict")
    public void evict(@Comment("comment.param.key") String key) {
        DistributedCache cache = getDistributedCache();
        cache.evict(key);
    }
}
