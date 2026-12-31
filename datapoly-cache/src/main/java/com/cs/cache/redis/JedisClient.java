// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.cache.redis;

import redis.clients.jedis.Jedis;
import redis.clients.jedis.util.Pool;

import java.util.function.*;

public class JedisClient {

    private Pool<Jedis> jedisPool;

    public JedisClient(Pool<Jedis> jedisPool) {
        this.jedisPool = jedisPool;
    }

    private Jedis getJedis() {
        // no per-op PING: connection liveness is the pool's job (JedisPoolConfig defaults
        // testWhileIdle on), and a throwing ping here would leak the borrowed resource
        return this.jedisPool.getResource();
    }

    /**
     * Borrows a connection, runs the action and always gives the connection back exactly once. Written as
     * try-with-resources on purpose: when the action and the close() both fail — a broken connection fails
     * the command, then fails to be returned — the action's failure is the one propagated and the
     * cleanup's is kept as a suppressed exception. A plain try/finally used to replace the real cause
     * with the cleanup's.
     */
    public <T> T doAction(Function<Jedis, T> function) {
        try (Jedis jedis = getJedis()) {
            return function.apply(jedis);
        }
    }

    public void doConsume(Consumer<Jedis> action) {
        try (Jedis jedis = getJedis()) {
            action.accept(jedis);
        }
    }
}
