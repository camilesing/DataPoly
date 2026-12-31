// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.cache;

import com.cs.cache.hazelcast.HazelcastCacheFactory;
import com.cs.cache.redis.*;
import com.cs.common.consts.Constants;
import com.hazelcast.config.Config;
import com.hazelcast.eureka.one.EurekaOneDiscoveryStrategyFactory;
import com.netflix.discovery.EurekaClient;
import org.apache.commons.collections4.CollectionUtils;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;
import redis.clients.jedis.*;
import redis.clients.jedis.util.Pool;

import java.util.*;
import java.util.stream.Collectors;

@Configuration
public class DataPolyCacheConfiguration {

    @Configuration
    @ConditionalOnProperty(value = "datapoly.cache.hazelcast.enabled", havingValue = "true")
    static class HazelcastCacheConfig {

        @Bean
        public Config hazelcastCacheConfigFromEureka(EurekaClient eurekaClient) {
            EurekaOneDiscoveryStrategyFactory.setEurekaClient(eurekaClient);
            Config config = new Config();
            config.getNetworkConfig().getJoin().getMulticastConfig().setEnabled(false);
            config.getNetworkConfig().getJoin().getEurekaConfig()
                    .setEnabled(true)
                    .setProperty("self-registration", "true")
                    .setProperty("namespace", "hazelcast")
                    .setProperty("use-metadata-for-host-and-port", "true")
                    .setProperty("skip-eureka-registration-verification", "true");
            config.getMapConfig(Constants.CACHE_KEY_TOKEN_CLIENT)
                    .setTimeToLiveSeconds(Constants.CLIENT_TOKEN_DURATION_SECONDS.intValue());
            return config;
        }

        @Bean
        public CacheFactory hazelcastCacheFactory() {
            return new HazelcastCacheFactory();
        }
    }

    @Configuration
    @EnableConfigurationProperties(RedisProperties.class)
    @ConditionalOnProperty(value = "datapoly.cache.redis.enabled", havingValue = "true")
    static class RedisCacheConfig {

        @Bean
        public Pool<Jedis> jedisPool(RedisProperties properties) {
            RedisProperties.Pool pool = properties.getPool();
            JedisPoolConfig poolConfig = new JedisPoolConfig();
            poolConfig.setMaxTotal(pool.getMaxActive());
            poolConfig.setMaxIdle(pool.getMaxIdle());
            poolConfig.setMinIdle(pool.getMinIdle());
            if (pool.getTimeBetweenEvictionRuns() != null) {
                poolConfig.setTimeBetweenEvictionRunsMillis(pool.getTimeBetweenEvictionRuns().toMillis());
            }
            if (pool.getMaxWait() != null) {
                poolConfig.setMaxWaitMillis(pool.getMaxWait().toMillis());
            }

            // connect-timeout is the budget for establishing the TCP connection, timeout the one for a read;
            // both used to get the single 'timeout' value, so connect-timeout was never applied. An unset
            // connect-timeout follows timeout (RedisProperties.getConnectTimeout()): a deployment that had
            // raised only timeout keeps the connect budget it tuned, instead of falling back to one second
            int connectionTimeout = (int) properties.getConnectTimeout().toMillis();
            int soTimeout = (int) properties.getTimeout().toMillis();
            Set<String> sentinels = Optional.ofNullable(properties.getSentinel())
                    .map(
                            s -> Optional.ofNullable(s.getNodes())
                                    .orElseGet(ArrayList::new)
                                    .stream().collect(Collectors.toSet())
                    ).orElseGet(HashSet::new);
            if (CollectionUtils.isNotEmpty(sentinels)) {
                return new JedisSentinelPool(
                        properties.getSentinel().getMaster(),
                        sentinels.stream().map(HostAndPort::from).collect(Collectors.toSet()),
                        poolConfig,
                        // the data connections: ssl applies to them too (the constructor that takes plain values
                        // has no ssl parameter)
                        DefaultJedisClientConfig.builder()
                                .connectionTimeoutMillis(connectionTimeout)
                                .socketTimeoutMillis(soTimeout)
                                .user(properties.getUsername())
                                .password(properties.getPassword())
                                .database(properties.getDatabase())
                                .clientName(properties.getClientName())
                                .ssl(properties.isSsl())
                                .build(),
                        // the link to the sentinels themselves keeps the library defaults, as before
                        DefaultJedisClientConfig.builder().build());
            } else {
                return new JedisPool(
                        poolConfig,
                        properties.getHost(),
                        properties.getPort(),
                        connectionTimeout,
                        soTimeout,
                        properties.getUsername(),
                        properties.getPassword(),
                        properties.getDatabase(),
                        properties.getClientName(),
                        properties.isSsl());
            }
        }

        @Bean
        public JedisClient jedisClient(Pool<Jedis> jedisPool) {
            return new JedisClient(jedisPool);
        }

        @Bean
        public CacheFactory redisCacheFactory() {
            return new RedisCacheFactory();
        }
    }

}
