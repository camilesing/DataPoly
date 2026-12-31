// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.cache.redis;

import org.apache.commons.pool2.BasePooledObjectFactory;
import org.apache.commons.pool2.PooledObject;
import org.apache.commons.pool2.impl.DefaultPooledObject;
import org.junit.Before;
import org.junit.Test;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.exceptions.JedisException;
import redis.clients.jedis.util.Pool;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * {@link JedisClient} borrows one connection from the pool per action and hands it back exactly
 * once. A connection that is not returned is a leak (the pool runs dry and every later call times
 * out); one that is returned twice corrupts the pool's bookkeeping. JedisClient returns through the
 * connection's own {@code close()}, which gives a pooled connection back to the pool it came from —
 * never through the pool's return methods on top of it.
 */
public class JedisClientTest {

    /** The borrowed connection: counts its close() and can be told to fail it. */
    private static final class CountingJedis extends RedisTestSupport.FakeJedis {
        int closeCalls;
        boolean failClose;

        @Override
        public void close() {
            closeCalls++;
            if (failClose) {
                throw new IllegalStateException("returning the connection failed");
            }
        }
    }

    /** The pool: counts every borrow and every way of handing a connection back. */
    private static final class CountingPool extends Pool<Jedis> {
        final CountingJedis jedis = new CountingJedis();
        int borrows;
        int returnResourceCalls;
        int returnBrokenResourceCalls;
        boolean failBorrow;

        CountingPool() {
            // Jedis 6: Pool extends GenericObjectPool and needs a factory to be constructed.
            // getResource is overridden below, the factory is never asked for anything (as in
            // RedisTestSupport.FakePool).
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
            borrows++;
            if (failBorrow) {
                throw new JedisException("pool exhausted");
            }
            return jedis;
        }

        @Override
        public void returnResource(Jedis resource) {
            returnResourceCalls++;
        }

        @Override
        public void returnBrokenResource(Jedis resource) {
            returnBrokenResourceCalls++;
        }

        @Override
        public void close() {
            // holds no real resources
        }

        @Override
        public void destroy() {
            // holds no real resources
        }
    }

    private CountingPool pool;
    private JedisClient client;

    @Before
    public void setUp() {
        pool = new CountingPool();
        client = new JedisClient(pool);
    }

    /** One borrow, the action on that very connection, one return — through close() only. */
    @Test
    public void doActionBorrowsOnceAndGivesTheConnectionBackExactlyOnce() {
        AtomicReference<Jedis> seen = new AtomicReference<>();

        String answer = client.doAction(jedis -> {
            seen.set(jedis);
            return jedis.ping();
        });

        assertEquals("PONG", answer);
        assertSame("the action runs on the borrowed connection", pool.jedis, seen.get());
        assertEquals(1, pool.borrows);
        assertEquals("returned once, through the connection's own close()", 1, pool.jedis.closeCalls);
        assertEquals("not through the pool on top of it: that would be a second return",
                0, pool.returnResourceCalls);
        assertEquals(0, pool.returnBrokenResourceCalls);
    }

    /**
     * A failed action still returns its connection, and the caller gets the action's own exception:
     * the cleanup after it must neither swallow it nor replace it with something of its own.
     */
    @Test
    public void doActionGivesTheConnectionBackWhenTheActionThrows() {
        JedisException failure = new JedisException("command failed");
        try {
            client.doAction(jedis -> {
                throw failure;
            });
            fail("the action's failure must reach the caller");
        } catch (JedisException e) {
            assertSame("not wrapped, not replaced", failure, e);
        }
        assertEquals(1, pool.borrows);
        assertEquals("a failed action returns its connection all the same", 1, pool.jedis.closeCalls);
    }

    /** doConsume shares the borrow/return; it must not leak where doAction does not. */
    @Test
    public void doConsumeGivesTheConnectionBackOnSuccessAndOnFailure() {
        AtomicInteger consumed = new AtomicInteger();
        client.doConsume(jedis -> {
            assertSame(pool.jedis, jedis);
            consumed.incrementAndGet();
        });
        assertEquals(1, consumed.get());
        assertEquals(1, pool.jedis.closeCalls);

        RuntimeException failure = new IllegalStateException("consume failed");
        try {
            client.doConsume(jedis -> {
                throw failure;
            });
            fail("the action's failure must reach the caller");
        } catch (RuntimeException e) {
            assertSame(failure, e);
        }
        assertEquals(2, pool.borrows);
        assertEquals("one return per borrow, the failed one included", 2, pool.jedis.closeCalls);
    }

    /**
     * When the pool has nothing to give, there is nothing to give back either: the action never runs,
     * close() is never called on a connection that was not borrowed, and no NullPointerException
     * hides the pool's own reason.
     */
    @Test
    public void nothingBorrowedMeansNothingReturnedAndTheActionNeverRuns() {
        pool.failBorrow = true;
        AtomicInteger actionCalls = new AtomicInteger();

        try {
            client.doAction(jedis -> {
                actionCalls.incrementAndGet();
                return null;
            });
            fail("the pool's failure must reach the caller");
        } catch (JedisException e) {
            assertEquals("pool exhausted", e.getMessage());
        }
        assertEquals(0, actionCalls.get());
        assertEquals(0, pool.jedis.closeCalls);
        assertEquals(0, pool.returnResourceCalls);
    }

    /**
     * A connection that cannot be given back is not lost in silence: the failure of the return
     * reaches the caller (the action's return value does not), and there is no second attempt at
     * returning it.
     */
    @Test
    public void aConnectionThatCannotBeReturnedTakesItsFailureToTheCaller() {
        pool.jedis.failClose = true;

        try {
            client.doAction(jedis -> "done");
            fail("a failed return must not look like success");
        } catch (IllegalStateException e) {
            assertEquals("returning the connection failed", e.getMessage());
        }
        assertEquals("one attempt, by the one close()", 1, pool.jedis.closeCalls);
        assertEquals(1, pool.borrows);
    }

    /**
     * When both go wrong — the action fails and the connection cannot be given back afterwards — the
     * caller sees the failure of the ACTION, with the cleanup's failure attached as a suppressed
     * exception (try-with-resources semantics). The two failures tend to come together (a broken
     * connection fails the command, then fails to be returned); a plain try/finally used to replace
     * the real cause with the cleanup's.
     */
    @Test
    public void whenTheActionAndTheReturnBothFailTheActionsFailureIsKept() {
        pool.jedis.failClose = true;
        JedisException failure = new JedisException("connection reset by peer");

        RuntimeException escaped = null;
        try {
            client.doAction(jedis -> {
                throw failure;
            });
            fail("something must reach the caller");
        } catch (RuntimeException e) {
            escaped = e;
        }

        assertEquals("still returned exactly once", 1, pool.jedis.closeCalls);
        assertSame("the action's exception is the one propagated", failure, escaped);
        assertEquals("the cleanup's failure is kept as suppressed", 1, escaped.getSuppressed().length);
        assertEquals("returning the connection failed", escaped.getSuppressed()[0].getMessage());
    }
}
