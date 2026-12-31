// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.cache;

import com.cs.cache.redis.JedisClient;
import com.cs.cache.redis.RedisProperties;
import com.cs.cache.redis.RedisTestSupport;
import org.junit.Test;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySource;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import redis.clients.jedis.JedisClientConfig;
import redis.clients.jedis.JedisFactory;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;
import redis.clients.jedis.JedisSentinelPool;
import redis.clients.jedis.util.Pool;
import redis.clients.jedis.Jedis;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.Assert.*;

/**
 * RedisCacheConfig bean wiring: standalone JedisPool branch (pool settings and the two timeouts applied),
 * the sentinel branch (backed by a tiny in-test RESP sentinel that reports the master address),
 * and the JedisClient / RedisCacheFactory beans.
 */
public class RedisCacheConfigTest {

    /**
     * The client config the pool builds every connection from. Jedis 6 exposes no getter for it — only the
     * JedisFactory holds it — so the timeouts and the ssl flag, which decide every connection, are read here.
     */
    private static JedisClientConfig clientConfig(Pool<Jedis> pool) throws Exception {
        Object factory = pool.getFactory();
        assertTrue("the pool's connections must come from a JedisFactory", factory instanceof JedisFactory);
        Field clientConfig = JedisFactory.class.getDeclaredField("clientConfig");
        clientConfig.setAccessible(true);
        return (JedisClientConfig) clientConfig.get(factory);
    }

    @Test
    public void jedisPoolUsesStandaloneBranchWithDefaults() throws Exception {
        DataPolyCacheConfiguration.RedisCacheConfig config = new DataPolyCacheConfiguration.RedisCacheConfig();
        // defaults: timeBetweenEvictionRuns null, maxWait 2000ms, host 127.0.0.1, port 6379
        RedisProperties properties = new RedisProperties();

        Pool<Jedis> pool = config.jedisPool(properties);
        try {
            assertTrue("no sentinel nodes configured must build a standalone JedisPool",
                    pool instanceof JedisPool);
            // datapoly.cache.redis.pool.* defaults, read back from the pool itself
            assertEquals(8, pool.getMaxTotal());
            assertEquals(8, pool.getMaxIdle());
            assertEquals(0, pool.getMinIdle());
            // 2s: a borrow used to wait forever (-1) for a connection the pool could not hand out
            assertEquals(2000L, pool.getMaxWaitMillis());
            // nothing configured: the eviction interval stays what the library ships
            assertEquals(new JedisPoolConfig().getTimeBetweenEvictionRunsMillis(),
                    pool.getTimeBetweenEvictionRunsMillis());
            // neither key configured: one second to connect and one second to read (connect-timeout
            // follows timeout when it is not set), and the connection is not TLS
            JedisClientConfig clientConfig = clientConfig(pool);
            assertEquals(1000, clientConfig.getConnectionTimeoutMillis());
            assertEquals(1000, clientConfig.getSocketTimeoutMillis());
            assertFalse(clientConfig.isSsl());
        } finally {
            pool.close();
        }
    }

    @Test
    public void jedisPoolAppliesPoolSettingsAndTimeouts() throws Exception {
        DataPolyCacheConfiguration.RedisCacheConfig config = new DataPolyCacheConfiguration.RedisCacheConfig();
        RedisProperties properties = new RedisProperties();
        properties.setTimeout(java.time.Duration.ofMillis(1500));
        properties.getPool().setMinIdle(1);
        properties.getPool().setMaxActive(3);
        properties.getPool().setMaxIdle(2);
        properties.getPool().setTimeBetweenEvictionRuns(java.time.Duration.ofMillis(30_000L));
        properties.getPool().setMaxWait(java.time.Duration.ofMillis(500L));

        Pool<Jedis> pool = config.jedisPool(properties);
        try {
            assertTrue(pool instanceof JedisPool);
            // every datapoly.cache.redis.pool.* setting lands on the pool the connections are borrowed from
            assertEquals(3, pool.getMaxTotal());
            assertEquals(2, pool.getMaxIdle());
            assertEquals(1, pool.getMinIdle());
            assertEquals(500L, pool.getMaxWaitMillis());
            assertEquals(30_000L, pool.getTimeBetweenEvictionRunsMillis());
            JedisClientConfig clientConfig = clientConfig(pool);
            assertEquals(1500, clientConfig.getSocketTimeoutMillis());
            // 'timeout' is the read budget, and — connect-timeout not being configured — the connect budget too
            assertEquals(1500, clientConfig.getConnectionTimeoutMillis());
        } finally {
            pool.close();
        }
    }

    @Test
    public void jedisPoolAppliesConnectTimeoutSeparatelyAndSsl() throws Exception {
        DataPolyCacheConfiguration.RedisCacheConfig config = new DataPolyCacheConfiguration.RedisCacheConfig();
        RedisProperties properties = new RedisProperties();
        properties.setConnectTimeout(java.time.Duration.ofMillis(250L));
        properties.setTimeout(java.time.Duration.ofSeconds(3));
        properties.setUsername("app");
        properties.setPassword("secret");
        properties.setDatabase(4);
        properties.setClientName("cache-client");
        properties.setSsl(true);

        Pool<Jedis> pool = config.jedisPool(properties);
        try {
            // connect-timeout used to be read by nothing at all: both budgets got the single 'timeout'
            JedisClientConfig clientConfig = clientConfig(pool);
            assertEquals(250, clientConfig.getConnectionTimeoutMillis());
            assertEquals(3000, clientConfig.getSocketTimeoutMillis());
            assertTrue(clientConfig.isSsl());
            assertEquals("app", clientConfig.getUser());
            assertEquals("secret", clientConfig.getPassword());
            assertEquals(4, clientConfig.getDatabase());
            assertEquals("cache-client", clientConfig.getClientName());
        } finally {
            pool.close();
        }
    }

    @Test
    public void jedisPoolConnectTimeoutFollowsTimeoutWhenNotConfigured() throws Exception {
        DataPolyCacheConfiguration.RedisCacheConfig config = new DataPolyCacheConfiguration.RedisCacheConfig();
        RedisProperties properties = new RedisProperties();
        properties.setTimeout(java.time.Duration.ofSeconds(5));

        Pool<Jedis> pool = config.jedisPool(properties);
        try {
            JedisClientConfig clientConfig = clientConfig(pool);
            // a deployment that raised only 'timeout' keeps the connect budget it tuned: the two budgets
            // used to be one value, so that is what it had all along
            assertEquals(5000, clientConfig.getConnectionTimeoutMillis());
            assertEquals(5000, clientConfig.getSocketTimeoutMillis());
        } finally {
            pool.close();
        }
    }

    @Test
    public void jedisPoolConnectTimeoutConfiguredWinsOverTimeout() throws Exception {
        DataPolyCacheConfiguration.RedisCacheConfig config = new DataPolyCacheConfiguration.RedisCacheConfig();
        RedisProperties properties = new RedisProperties();
        properties.setConnectTimeout(java.time.Duration.ofSeconds(2));
        properties.setTimeout(java.time.Duration.ofSeconds(5));

        Pool<Jedis> pool = config.jedisPool(properties);
        try {
            JedisClientConfig clientConfig = clientConfig(pool);
            assertEquals(2000, clientConfig.getConnectionTimeoutMillis());
            assertEquals(5000, clientConfig.getSocketTimeoutMillis());
        } finally {
            pool.close();
        }
    }

    @Test
    public void jedisPoolMaxWaitLeftUnsetKeepsTheLibraryDefault() throws Exception {
        DataPolyCacheConfiguration.RedisCacheConfig config = new DataPolyCacheConfiguration.RedisCacheConfig();
        RedisProperties properties = new RedisProperties();
        // no value is still honoured: the pool then waits for a connection as long as it takes
        properties.getPool().setMaxWait(null);

        Pool<Jedis> pool = config.jedisPool(properties);
        try {
            assertEquals(-1L, pool.getMaxWaitMillis());
        } finally {
            pool.close();
        }
    }

    @Test
    public void boundPropertiesFollowTheDocumentedDefaults() {
        // the keys as a deployment writes them: what "not configured" means is decided by the binder
        RedisProperties defaults = bind(Collections.emptyMap());
        assertEquals(1000L, defaults.getTimeout().toMillis());
        assertEquals(1000L, defaults.getConnectTimeout().toMillis());
        assertEquals(2000L, defaults.getPool().getMaxWait().toMillis());

        RedisProperties raisedTimeout = bind(Collections.singletonMap("datapoly.cache.redis.timeout", "5s"));
        assertEquals(5000L, raisedTimeout.getTimeout().toMillis());
        assertEquals("connect-timeout not configured follows timeout", 5000L, raisedTimeout.getConnectTimeout().toMillis());

        Map<String, Object> both = new HashMap<>();
        both.put("datapoly.cache.redis.timeout", "5s");
        both.put("datapoly.cache.redis.connect-timeout", "2s");
        assertEquals(5000L, bind(both).getTimeout().toMillis());
        assertEquals("connect-timeout configured wins", 2000L, bind(both).getConnectTimeout().toMillis());
    }

    private static RedisProperties bind(Map<String, Object> properties) {
        ConfigurationPropertySource source = new MapConfigurationPropertySource(properties);
        // bound onto an instance, the way @ConfigurationProperties binds its bean: a key that is not
        // configured simply leaves the field alone. The result itself is empty when no key is configured
        // at all, so the instance is what is read
        RedisProperties bound = new RedisProperties();
        new Binder(Collections.singletonList(source), null, ApplicationConversionService.getSharedInstance())
                .bind("datapoly.cache.redis", Bindable.ofInstance(bound));
        return bound;
    }

    @Test
    public void jedisPoolUsesSentinelBranchWhenNodesConfigured() throws Exception {
        FakeSentinel sentinel = FakeSentinel.start();
        try {
            DataPolyCacheConfiguration.RedisCacheConfig config = new DataPolyCacheConfiguration.RedisCacheConfig();
            RedisProperties properties = new RedisProperties();
            properties.getSentinel().setMaster("mymaster");
            properties.getSentinel().setNodes(Collections.singletonList(
                    "127.0.0.1:" + sentinel.port()));

            Pool<Jedis> pool = config.jedisPool(properties);
            assertTrue("sentinel nodes configured must build a JedisSentinelPool", pool instanceof JedisSentinelPool);
            JedisSentinelPool sentinelPool = (JedisSentinelPool) pool;
            assertEquals("127.0.0.1", sentinelPool.getCurrentHostMaster().getHost());
            pool.close();
        } finally {
            sentinel.close();
        }
        assertTrue("the pool must have discovered the master through the sentinel",
                sentinel.sawDiscoveryCommand());
    }

    @Test
    public void jedisSentinelPoolAppliesTimeoutsAndSslToTheDataConnections() throws Exception {
        FakeSentinel sentinel = FakeSentinel.start();
        try {
            DataPolyCacheConfiguration.RedisCacheConfig config = new DataPolyCacheConfiguration.RedisCacheConfig();
            RedisProperties properties = new RedisProperties();
            properties.getSentinel().setMaster("mymaster");
            properties.getSentinel().setNodes(Collections.singletonList(
                    "127.0.0.1:" + sentinel.port()));
            properties.setConnectTimeout(java.time.Duration.ofMillis(250L));
            properties.setTimeout(java.time.Duration.ofSeconds(3));
            properties.setPassword("secret");
            properties.setSsl(true);

            Pool<Jedis> pool = config.jedisPool(properties);
            try {
                assertTrue("sentinel nodes configured must build a JedisSentinelPool", pool instanceof JedisSentinelPool);
                JedisClientConfig clientConfig = clientConfig(pool);
                // The constructor the sentinel branch used had no ssl parameter, so 'ssl: true' was silently
                // ignored there; the two timeouts are the data connections', as in the standalone branch
                assertEquals(250, clientConfig.getConnectionTimeoutMillis());
                assertEquals(3000, clientConfig.getSocketTimeoutMillis());
                assertTrue(clientConfig.isSsl());
                assertEquals("secret", clientConfig.getPassword());
            } finally {
                pool.close();
            }
        } finally {
            sentinel.close();
        }
    }

    @Test
    public void jedisSentinelPoolConnectTimeoutFollowsTimeoutWhenNotConfigured() throws Exception {
        FakeSentinel sentinel = FakeSentinel.start();
        try {
            DataPolyCacheConfiguration.RedisCacheConfig config = new DataPolyCacheConfiguration.RedisCacheConfig();
            RedisProperties properties = new RedisProperties();
            properties.getSentinel().setMaster("mymaster");
            properties.getSentinel().setNodes(Collections.singletonList(
                    "127.0.0.1:" + sentinel.port()));
            properties.setTimeout(java.time.Duration.ofSeconds(5));

            Pool<Jedis> pool = config.jedisPool(properties);
            try {
                assertTrue(pool instanceof JedisSentinelPool);
                // the data connections, as in the standalone branch
                JedisClientConfig clientConfig = clientConfig(pool);
                assertEquals(5000, clientConfig.getConnectionTimeoutMillis());
                assertEquals(5000, clientConfig.getSocketTimeoutMillis());
            } finally {
                pool.close();
            }
        } finally {
            sentinel.close();
        }
    }

    @Test
    public void jedisClientWrapsTheProvidedPool() {
        DataPolyCacheConfiguration.RedisCacheConfig config = new DataPolyCacheConfiguration.RedisCacheConfig();
        RedisTestSupport.FakePool pool = new RedisTestSupport.FakePool();
        JedisClient client = config.jedisClient(pool);
        assertNotNull(client);
        // sanity: the client really routes through the injected pool
        assertEquals("PONG", client.doAction(jedis -> jedis.ping()));
    }

    @Test
    public void redisCacheFactoryBeanIsRedisImplementation() {
        DataPolyCacheConfiguration.RedisCacheConfig config = new DataPolyCacheConfiguration.RedisCacheConfig();
        assertTrue(config.redisCacheFactory() instanceof com.cs.cache.redis.RedisCacheFactory);
    }

    /**
     * Minimal RESP-speaking sentinel: answers SENTINEL get-master-addr-by-name with
     * 127.0.0.1:6379 and acknowledges everything else, which is all JedisSentinelPool needs
     * during construction (master discovery + master-listener subscribe).
     */
    private static final class FakeSentinel implements Closeable {

        private final ServerSocket serverSocket;
        private final List<String> commands = new CopyOnWriteArrayList<>();
        private volatile boolean running = true;
        private final Thread acceptor;

        private FakeSentinel(ServerSocket serverSocket) {
            this.serverSocket = serverSocket;
            this.acceptor = new Thread(this::acceptLoop, "fake-sentinel");
            this.acceptor.setDaemon(true);
        }

        static FakeSentinel start() throws IOException {
            ServerSocket serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            FakeSentinel sentinel = new FakeSentinel(serverSocket);
            sentinel.acceptor.start();
            return sentinel;
        }

        int port() {
            return serverSocket.getLocalPort();
        }

        boolean sawDiscoveryCommand() {
            for (String command : commands) {
                if (command.contains("get-master-addr-by-name")) {
                    return true;
                }
            }
            return false;
        }

        private void acceptLoop() {
            while (running) {
                try {
                    Socket socket = serverSocket.accept();
                    Thread worker = new Thread(() -> serve(socket), "fake-sentinel-conn");
                    worker.setDaemon(true);
                    worker.start();
                } catch (IOException e) {
                    return;
                }
            }
        }

        private void serve(Socket socket) {
            try (Socket s = socket) {
                s.setTcpNoDelay(true);
                InputStream in = s.getInputStream();
                OutputStream out = s.getOutputStream();
                StringBuilder buffer = new StringBuilder();
                byte[] chunk = new byte[4096];
                while (running) {
                    int read = in.read(chunk);
                    if (read < 0) {
                        return;
                    }
                    buffer.append(new String(chunk, 0, read, StandardCharsets.US_ASCII));
                    List<String> command = takeCommand(buffer);
                    while (null != command) {
                        out.write(respond(command));
                        out.flush();
                        command = takeCommand(buffer);
                    }
                }
            } catch (IOException ignore) {
                // client closed the socket — fine
            }
        }

        /** Pops one complete RESP command (array of bulk strings) from the buffer. */
        private static List<String> takeCommand(StringBuilder buffer) {
            if (buffer.length() == 0 || buffer.charAt(0) != '*') {
                return null;
            }
            int elements = parseIntAfter(buffer, 0);
            if (elements < 0) {
                return null;
            }
            int pos = indexOfCrlf(buffer, 0) + 2;
            List<String> parts = new java.util.ArrayList<>(elements);
            for (int i = 0; i < elements; i++) {
                if (pos >= buffer.length() || buffer.charAt(pos) != '$') {
                    return null;
                }
                int length = parseIntAfter(buffer, pos);
                if (length < 0) {
                    return null;
                }
                int valueStart = indexOfCrlf(buffer, pos) + 2;
                int valueEnd = valueStart + length;
                if (buffer.length() < valueEnd + 2) {
                    return null;
                }
                parts.add(buffer.substring(valueStart, valueEnd));
                pos = valueEnd + 2;
            }
            buffer.delete(0, pos);
            return parts;
        }

        private static int parseIntAfter(StringBuilder buffer, int pos) {
            int end = indexOfCrlf(buffer, pos);
            if (end < 0) {
                return -1;
            }
            try {
                return Integer.parseInt(buffer.substring(pos + 1, end).trim());
            } catch (NumberFormatException e) {
                return -1;
            }
        }

        private static int indexOfCrlf(StringBuilder buffer, int from) {
            for (int i = from; i < buffer.length() - 1; i++) {
                if (buffer.charAt(i) == '\r' && buffer.charAt(i + 1) == '\n') {
                    return i;
                }
            }
            return -1;
        }

        private byte[] respond(List<String> command) {
            String joined = String.join(" ", command).toLowerCase(java.util.Locale.ROOT);
            commands.add(joined);
            if (joined.contains("get-master-addr-by-name")) {
                return "*2\r\n$9\r\n127.0.0.1\r\n$4\r\n6379\r\n".getBytes(StandardCharsets.US_ASCII);
            }
            if (joined.startsWith("subscribe") || joined.contains("subscribe")) {
                return "*3\r\n$9\r\nsubscribe\r\n$13\r\n+switch-master\r\n:1\r\n".getBytes(StandardCharsets.US_ASCII);
            }
            if (joined.contains("ping")) {
                return "+PONG\r\n".getBytes(StandardCharsets.US_ASCII);
            }
            return "+OK\r\n".getBytes(StandardCharsets.US_ASCII);
        }

        @Override
        public void close() throws IOException {
            running = false;
            try {
                serverSocket.close();
            } catch (IOException ignore) {
                // already closed
            }
            acceptor.interrupt();
        }
    }
}
