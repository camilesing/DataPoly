// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.cache;

import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONUtil;
import com.cs.cache.hazelcast.HazelcastDistributedCache;
import com.cs.cache.redis.JedisClient;
import com.cs.cache.redis.RedisCacheMap;
import com.cs.cache.redis.RedisDistributedCache;
import com.cs.cache.redis.RedisTestSupport;
import com.cs.common.dto.AccessToken;
import com.cs.common.dto.ResultEntity;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.internal.serialization.Data;
import com.hazelcast.internal.serialization.SerializationService;
import com.hazelcast.internal.serialization.impl.DefaultSerializationServiceBuilder;
import com.hazelcast.map.IMap;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

/**
 * The two cache backends must hand a value back the same way: which backend a deployment enables is a
 * configuration choice, so it must not show in the answer — not in a number's type, not in a time's.
 *
 * <p>The Hazelcast side runs on Hazelcast's own serialization, the way a member handles a map in the
 * default BINARY format (the value is serialized on put and rebuilt on get), so the comparison is
 * between two serializers and not between two object references.
 */
public class CacheBackendConsistencyTest {

    private static final String CACHE = "response_result";

    private static RedisDistributedCache redis(RedisTestSupport.FakePool pool) {
        return new RedisDistributedCache(CACHE, new JedisClient(pool));
    }

    /** One Hazelcast member's worth of map, values kept in their serialized form. */
    private static <K, V> IMap<K, V> serializedMap() {
        SerializationService serialization = new DefaultSerializationServiceBuilder().build();
        Map<Object, Data> store = new HashMap<>();
        return (IMap<K, V>) Proxy.newProxyInstance(CacheBackendConsistencyTest.class.getClassLoader(),
                new Class<?>[]{IMap.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "get": {
                            Data stored = store.get(args[0]);
                            return null == stored ? null : serialization.toObject(stored);
                        }
                        case "put": {
                            // (key, value) and (key, value, ttl, unit) alike: the ttl is not this test's subject
                            Data previous = store.put(args[0], serialization.toData(args[1]));
                            return null == previous ? null : serialization.toObject(previous);
                        }
                        case "remove": {
                            Data removed = store.remove(args[0]);
                            return null == removed ? null : serialization.toObject(removed);
                        }
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        default:
                            return null;
                    }
                });
    }

    private static HazelcastDistributedCache hazelcast() {
        IMap<Object, Object> map = serializedMap();
        HazelcastInstance instance = (HazelcastInstance) Proxy.newProxyInstance(
                CacheBackendConsistencyTest.class.getClassLoader(), new Class<?>[]{HazelcastInstance.class},
                (proxy, method, args) -> {
                    if ("getMap".equals(method.getName())) {
                        return map;
                    }
                    if ("hashCode".equals(method.getName())) {
                        return System.identityHashCode(proxy);
                    }
                    if ("equals".equals(method.getName())) {
                        return proxy == args[0];
                    }
                    return null;
                });
        return new HazelcastDistributedCache(instance, CACHE);
    }

    @Test
    public void aResponseComesBackTheSameFromBothBackends() {
        HazelcastDistributedCache hazelcast = hazelcast();
        RedisDistributedCache redis = redis(new RedisTestSupport.FakePool());
        ResultEntity<Object> original = RedisTestSupport.sampleResponse();

        hazelcast.put("k", original, 0, TimeUnit.SECONDS);
        redis.put("k", original, 0, TimeUnit.SECONDS);

        ResultEntity<Object> fromHazelcast = hazelcast.get("k", ResultEntity.class);
        ResultEntity<Object> fromRedis = redis.get("k", ResultEntity.class);
        // each backend against what was put in, and against each other: same types, same values
        RedisTestSupport.assertSameResponse("Hazelcast", original, fromHazelcast);
        RedisTestSupport.assertSameResponse("Redis", original, fromRedis);
        RedisTestSupport.assertSameResponse("Redis against Hazelcast", fromHazelcast, fromRedis);
    }

    @Test
    public void aScriptVariableComesBackTheSameFromBothBackends() {
        // the script cache (cache.put / cache.get) stores plain strings
        HazelcastDistributedCache hazelcast = hazelcast();
        RedisDistributedCache redis = redis(new RedisTestSupport.FakePool());

        hazelcast.put("v", "abc", 0, TimeUnit.SECONDS);
        redis.put("v", "abc", 0, TimeUnit.SECONDS);
        assertEquals("abc", redis.get("v", String.class));
        assertEquals(hazelcast.get("v", String.class), redis.get("v", String.class));
        assertEquals(String.class, redis.get("v", String.class).getClass());
    }

    @Test
    public void aTokenComesBackTheSameFromBothBackends() {
        // the client token map: a Hazelcast IMap on one side, the Redis hash on the other
        AccessToken token = AccessToken.builder().realName("app").appKey("key").accessToken("token")
                .createTimestamp(1700000000L).expireSeconds(-1L).build();
        Map<String, AccessToken> hazelcastTokens = serializedMap();
        Map<String, AccessToken> redisTokens = new RedisCacheMap<>("token_client",
                new JedisClient(new RedisTestSupport.FakePool()), AccessToken.class);

        assertNull(hazelcastTokens.put("token", token));
        assertNull(redisTokens.put("token", token));
        assertEquals(AccessToken.class, redisTokens.get("token").getClass());
        assertEquals(hazelcastTokens.get("token"), redisTokens.get("token"));
        assertEquals(token, redisTokens.get("token"));
    }

    @Test
    public void aLegacyJsonEntryIsACleanMiss() {
        RedisTestSupport.FakePool pool = new RedisTestSupport.FakePool();
        RedisDistributedCache redis = redis(pool);
        String json = JSONUtil.toJsonStr(RedisTestSupport.sampleResponse());
        pool.jedis.strings.put(CACHE + "#k", json);

        // not an exception into the request path, not a value of a different shape: a miss
        assertNull(redis.get("k", ResultEntity.class));
        assertFalse("dropped, so that the next put replaces it", pool.jedis.strings.containsKey(CACHE + "#k"));

        // and no loss either: read the way the previous version read it, the entry was not the response —
        // the rows came back as a JSONArray, the Timestamp inside as a Long
        ResultEntity<?> legacy = JSONUtil.toBean(json, ResultEntity.class, true);
        assertTrue(legacy.getData() instanceof JSONArray);
    }

    @Test
    public void anEntryOfAnotherTypeIsRejectedTheSameWayByBoth() {
        // a readable entry of the wrong type is not an unreadable one: that is one cache used for two
        // things at once, and both backends leave it to the caller rather than hiding it as a miss
        HazelcastDistributedCache hazelcast = hazelcast();
        RedisDistributedCache redis = redis(new RedisTestSupport.FakePool());
        ResultEntity<Object> response = ResultEntity.success(new ArrayList<String>());
        hazelcast.put("k", response, 0, TimeUnit.SECONDS);
        redis.put("k", response, 0, TimeUnit.SECONDS);

        try {
            hazelcast.get("k", String.class);
            fail("Hazelcast must refuse to hand a ResultEntity out as a String");
        } catch (ClassCastException expected) {
        }
        try {
            redis.get("k", String.class);
            fail("Redis must refuse to hand a ResultEntity out as a String");
        } catch (ClassCastException expected) {
        }
    }
}
