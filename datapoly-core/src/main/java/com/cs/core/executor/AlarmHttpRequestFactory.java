// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.executor;

import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.DefaultRedirectStrategy;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.HttpRequest;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.util.Timeout;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;

import jakarta.annotation.PreDestroy;

import com.cs.core.util.AlarmEndpointGuard;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * Outbound HTTP client on Apache HttpClient 5 (Spring 6 requires client5), with the JVM default TLS
 * trust store and hostname verification — payloads carry business data and must not be interceptable
 * via a trust-all socket factory. Two flavors:
 * <ul>
 *   <li>{@link #forWebhook()} — the alarm webhook, an operator-configured third-party endpoint. Its
 *       connection manager resolves the host through {@link GuardedDnsResolver}: every address the
 *       name resolves to has to pass the endpoint guard (loopback, private and link-local answers are
 *       refused), and redirects are followed only to a host the guard admits.</li>
 *   <li>{@link #AlarmHttpRequestFactory()} — the same timeouts and redirect rule without the address
 *       judge, for callers that talk to their own cluster (the node metrics probes) or to a target
 *       their own guard already admitted (the script {@code http} module): an intranet address is the
 *       normal case there, and this judge would refuse every one of them.</li>
 * </ul>
 */
@Slf4j
public class AlarmHttpRequestFactory extends HttpComponentsClientHttpRequestFactory {

    /** The defaults: two seconds to connect, sixty to answer, sixty to get a pooled connection. */
    static final int DEFAULT_CONNECT_TIMEOUT = 2 * 1000;
    static final int DEFAULT_RESPONSE_TIMEOUT = 60 * 1000;

    private final int connectTimeout;
    private final int socketTimeout;
    private final int connectionRequestTimeout = 60 * 1000;
    private final int maxConnectionSize = 20;
    private final int maxPerRoute = 2;

    public AlarmHttpRequestFactory() {
        this(false);
    }

    private AlarmHttpRequestFactory(boolean judgeResolvedAddresses) {
        this(judgeResolvedAddresses, DEFAULT_CONNECT_TIMEOUT, DEFAULT_RESPONSE_TIMEOUT);
    }

    private AlarmHttpRequestFactory(boolean judgeResolvedAddresses, int connectTimeout, int responseTimeout) {
        super();
        this.connectTimeout = connectTimeout;
        this.socketTimeout = responseTimeout;
        init(judgeResolvedAddresses);
    }

    /** The client of the alarm webhook: the endpoint guard also judges the addresses a hostname resolves to. */
    public static AlarmHttpRequestFactory forWebhook() {
        return new AlarmHttpRequestFactory(true);
    }

    /**
     * The client of a script's {@code http} module with the timeouts the script named
     * ({@code http.timeout(connectMs, readMs)}): the same client as the default one otherwise — JVM TLS trust,
     * redirect rule, pool sizes. Each factory owns a connection pool, so the module keeps one per timeout pair.
     */
    public static AlarmHttpRequestFactory withTimeouts(int connectTimeoutMs, int responseTimeoutMs) {
        return new AlarmHttpRequestFactory(false, connectTimeoutMs, responseTimeoutMs);
    }

    private void init(boolean judgeResolvedAddresses) {
        RequestConfig requestConfig = RequestConfig.custom()
                .setConnectTimeout(Timeout.ofMilliseconds(connectTimeout))
                .setResponseTimeout(Timeout.ofMilliseconds(socketTimeout))
                .setConnectionRequestTimeout(Timeout.ofMilliseconds(connectionRequestTimeout))
                .build();
        PoolingHttpClientConnectionManagerBuilder connectionManager = PoolingHttpClientConnectionManagerBuilder.create()
                .setMaxConnTotal(maxConnectionSize)
                .setMaxConnPerRoute(maxPerRoute);
        if (judgeResolvedAddresses) {
            connectionManager.setDnsResolver(new GuardedDnsResolver());
        }
        CloseableHttpClient httpClient = HttpClients.custom()
                .setConnectionManager(connectionManager.build())
                .setDefaultRequestConfig(requestConfig)
                .setRedirectStrategy(new GuardedRedirectStrategy())
                .build();
        setHttpClient(httpClient);
    }

    /**
     * Follows a redirect only to a host the endpoint guard admits. The guard judges the configured
     * URL once, before the request leaves; a public webhook can still answer "302 → intranet" and the
     * alarm POST (and the response logged afterwards) would follow. A redirect that stays on the very
     * host and port already requested adds nothing to judge.
     */
    private static final class GuardedRedirectStrategy extends DefaultRedirectStrategy {

        @Override
        public boolean isRedirectAllowed(HttpHost redirect, HttpHost target, HttpRequest request,
                                         HttpContext context) {
            if (!redirect.equals(target) && !AlarmEndpointGuard.isEndpointHostAllowed(redirect.getHostName())) {
                log.warn("Alarm webhook redirect to a disallowed host is not followed: {}", redirect.getHostName());
                return false;
            }
            return super.isRedirectAllowed(redirect, target, request, context);
        }
    }

    /**
     * Resolves the webhook host and judges every address it resolves to with the endpoint guard's
     * policy, in the one resolution the connection then uses — so the address that was validated is
     * the address that is connected to. The save-time guard judges address literals only; without
     * this step a plain hostname that answers with loopback, an intranet or a cloud metadata address
     * (or a DNS-rebinding answer) walked past it. A refused host surfaces as an
     * {@code UnknownHostException}, which the trigger path logs like any other delivery failure.
     */
    static final class GuardedDnsResolver implements DnsResolver {

        private final DnsResolver delegate;

        GuardedDnsResolver() {
            this(new SystemDefaultDnsResolver());
        }

        GuardedDnsResolver(DnsResolver delegate) {
            this.delegate = delegate;
        }

        @Override
        public InetAddress[] resolve(String host) throws UnknownHostException {
            InetAddress[] addresses = delegate.resolve(host);
            for (InetAddress address : addresses) {
                if (!AlarmEndpointGuard.isAddressAllowed(address)) {
                    // the address itself is not logged: an intranet topology is nobody's business in the log
                    log.warn("Alarm webhook host [{}] resolves to a disallowed address, connection refused", host);
                    throw new UnknownHostException("Alarm webhook host resolves to a disallowed address: " + host);
                }
            }
            return addresses;
        }

        @Override
        public String resolveCanonicalHostname(String host) throws UnknownHostException {
            return delegate.resolveCanonicalHostname(host);
        }
    }

    /**
     * Releases the pooled connections of the wrapped client. The factory is instantiated
     * inline in several places; for Spring-managed instances (and any holder that honors
     * {@code @PreDestroy}) this closes the pool on shutdown instead of leaking it —
     * static holders live until JVM exit either way.
     */
    @PreDestroy
    public void close() {
        if (getHttpClient() instanceof CloseableHttpClient closeable) {
            try {
                closeable.close();
            } catch (Exception e) {
                log.warn("Failed to close alarm http client: {}", e.getMessage());
            }
        }
    }

}
