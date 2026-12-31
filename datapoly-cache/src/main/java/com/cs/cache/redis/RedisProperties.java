// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.cache.redis;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

@Data
@ConfigurationProperties(prefix = "datapoly.cache.redis")
public class RedisProperties {

    @Data
    public static class Pool {

        private int maxIdle = 8;
        private int minIdle = 0;
        private int maxActive = 8;
        /**
         * How long a borrow waits for a free connection. It used to be -1, i.e. forever: with the pool
         * exhausted or Redis slow, a request then waited indefinitely instead of failing.
         */
        private Duration maxWait = Duration.ofMillis(2000L);
        private Duration timeBetweenEvictionRuns;
    }

    @Data
    public static class Sentinel {

        private String master;
        private List<String> nodes;
    }

    private boolean enabled = false;
    private int database = 0;
    private String host = "127.0.0.1";
    private int port = 6379;
    private String username;
    private String password;
    private boolean ssl = false;
    /** The budget for one read on an established connection. */
    private Duration timeout = Duration.ofSeconds(1);

    /**
     * Null means the key was not configured; see {@link #getConnectTimeout()} for what that implies.
     */
    private Duration connectTimeout;
    private String clientName = "datapoly";
    private Pool pool = new Pool();
    private Sentinel sentinel = new Sentinel();

    /**
     * The budget for establishing a connection. Unset, it follows {@code timeout}: an operator who raised
     * {@code timeout} (say to 5s for a slow network) tuned that value, and keeps the connect budget that
     * went with it. The key used to carry a one-second default of its own — harmless while nothing read
     * it, but once it was applied such a deployment was left with a 1s connect budget and a pool that
     * could not initialise at startup. Configured explicitly, {@code connect-timeout} wins.
     */
    public Duration getConnectTimeout() {
        return null == connectTimeout ? timeout : connectTimeout;
    }
}
