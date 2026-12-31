// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.config;

import com.cs.common.exception.*;
import com.cs.common.util.ClientAddressResolver;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Login endpoint protection: fixed-window rate limiting per username+IP plus consecutive-failure lockout.
 *
 * <p>In-memory implementation (no external dependencies), reset on restart; lockout key is username+IP.
 * The IP is the client address of the request as far as it can be known ({@link #clientAddress}): the
 * peer address ({@code getRemoteAddr()}), or — when the peer is a trusted gateway / reverse proxy, see
 * {@code datapoly.security.trusted-proxy-cidrs} — the client address that proxy passes in
 * {@code X-DATAPOLY-Client-IP}. With no trusted proxies configured (the default) the peer address is
 * used exactly as before, which behind a gateway means the gateway's own address: every client of a
 * username then shares one bucket. Same-source brute force with rotating usernames is still
 * constrained by the fixed-window rate limit.
 */
@Slf4j
@Service
public class LoginGuard {

    private static final long WINDOW_MILLIS = 60 * 1000L;

    /**
     * Callers choose their own username and the log patterns print {@code %msg} unescaped, so a name
     * with CR/LF in it could forge extra log lines. This is the longest value that still reaches the log.
     */
    private static final int LOG_VALUE_MAX_LENGTH = 64;

    private static final Pattern LINE_BREAK = Pattern.compile("[\\r\\n]");

    @Value("${datapoly.manager.login.rate-limit-per-minute:10}")
    int rateLimitPerMinute = 10;

    @Value("${datapoly.manager.login.fail-lock-threshold:5}")
    int failLockThreshold = 5;

    @Value("${datapoly.manager.login.fail-lock-seconds:300}")
    long failLockSeconds = 300;

    @Value("${datapoly.manager.login.max-track-size:10000}")
    int maxTrackSize = 10000;

    /**
     * Peers (the gateway, a reverse proxy) whose {@code X-DATAPOLY-Client-IP} header the lockout key
     * may trust: comma-separated IPv4 CIDRs / single addresses. Empty by default — nobody is trusted
     * and the peer address is used, which is the behavior before the property existed.
     */
    @Value("${datapoly.security.trusted-proxy-cidrs:}")
    String trustedProxyCidrs;

    private final ConcurrentHashMap<String, RateWindow> rateWindows = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, FailState> failStates = new ConcurrentHashMap<>();

    /**
     * The address dimension of the lockout key for {@code request}: the client address a trusted
     * gateway / proxy passed through, else the request's peer address. Every guarded endpoint passes
     * the result to {@link #checkAllowed}, {@link #recordFailure} and {@link #recordSuccess} — through
     * {@link ClientAddressResolver}, the one judge, so no caller grows its own reading of the header.
     */
    public String clientAddress(HttpServletRequest request) {
        return ClientAddressResolver.resolve(request, trustedProxyCidrs);
    }

    /**
     * Throws {@link CommonException} (code=429) when over the limit.
     *
     * @param remoteAddr the client address of the request, as {@link #clientAddress} resolved it
     */
    public void checkAllowed(String username, String remoteAddr) {
        long now = System.currentTimeMillis();
        pruneStale(now);

        String key = buildKey(username, remoteAddr);
        FailState state = failStates.get(key);
        if (null != state && state.isLocked(now)) {
            throw new CommonException(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS, "token.rate.limited");
        }

        RateWindow window = rateWindows.compute(key, (k, w) -> {
            if (null == w || !w.isInWindow(now)) {
                return new RateWindow(now);
            }
            return w;
        });
        if (window.incrementAndGet() > rateLimitPerMinute) {
            log.warn("Login rate limited, key:{}", logKey(username, remoteAddr));
            throw new CommonException(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS, "token.rate.limited");
        }
    }

    public void recordFailure(String username, String remoteAddr) {
        long now = System.currentTimeMillis();
        String key = buildKey(username, remoteAddr);
        // Single compute so concurrent failures cannot lose counts or double-lock
        failStates.compute(key, (k, s) -> {
            FailState state = (null == s) ? new FailState() : s;
            state.recordFail(now);
            if (state.getFails() >= failLockThreshold) {
                state.lockUntil(now + failLockSeconds * 1000L);
                state.resetFails();
                log.warn("Login locked for [{}] seconds, key:{}", failLockSeconds, logKey(username, remoteAddr));
            }
            return state;
        });
    }

    public void recordSuccess(String username, String remoteAddr) {
        failStates.remove(buildKey(username, remoteAddr));
    }

    /** The lockout key built from log-safe parts: what the log shows cannot break the line. */
    private String logKey(String username, String remoteAddr) {
        return buildKey(logSafe(username), logSafe(remoteAddr));
    }

    /**
     * Log-safe form of a caller-supplied value: line breaks removed, the rest cut to
     * {@value #LOG_VALUE_MAX_LENGTH} characters. {@code null} stays {@code null}.
     *
     * <p>Public because every login-failure log site applies it — the guard's own two and the one
     * in {@code AuthenticationController}, which sits in another package.
     */
    public static String logSafe(String value) {
        if (null == value) {
            return null;
        }
        String cleaned = LINE_BREAK.matcher(value).replaceAll("");
        return cleaned.length() > LOG_VALUE_MAX_LENGTH ? cleaned.substring(0, LOG_VALUE_MAX_LENGTH) : cleaned;
    }

    private String buildKey(String username, String remoteAddr) {
        return String.format("%s@%s",
                StringUtils.isBlank(username) ? "-" : fold(username),
                StringUtils.isBlank(remoteAddr) ? "-" : remoteAddr);
    }

    /**
     * Folds a username the way the account lookup compares it. That lookup is a plain
     * {@code username = ?}, and MySQL's default collation matches it case-insensitively,
     * accent-insensitively and ignores trailing spaces: Admin, aDmin, "admin " and "admín"
     * are one account, so they have to be one bucket — otherwise every spelling of a
     * name gets a lockout budget of its own.
     */
    private static String fold(String username) {
        return Normalizer.normalize(username.trim(), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT);
    }

    private void pruneStale(long now) {
        if (rateWindows.size() <= maxTrackSize && failStates.size() <= maxTrackSize) {
            return;
        }
        for (Iterator<Map.Entry<String, RateWindow>> it = rateWindows.entrySet().iterator(); it.hasNext(); ) {
            if (!it.next().getValue().isInWindow(now)) {
                it.remove();
            }
        }
        for (Iterator<Map.Entry<String, FailState>> it = failStates.entrySet().iterator(); it.hasNext(); ) {
            if (it.next().getValue().isExpired(now, failLockSeconds * 1000L)) {
                it.remove();
            }
        }
    }

    /**
     * Package-visible: the tests of this package plant crafted windows and failure states straight
     * into the guard's maps, where they used to reach these classes by name through reflection.
     */
    static final class RateWindow {

        final long windowStart;
        private final AtomicInteger count = new AtomicInteger(0);

        RateWindow(long now) {
            this.windowStart = now;
        }

        private boolean isInWindow(long now) {
            return now - windowStart < WINDOW_MILLIS;
        }

        private int incrementAndGet() {
            return count.incrementAndGet();
        }
    }

    static final class FailState {

        private final AtomicInteger fails = new AtomicInteger(0);
        volatile long lockedUntilMs = 0L;
        volatile long lastFailAtMs = 0L;

        private void recordFail(long now) {
            lastFailAtMs = now;
            fails.incrementAndGet();
        }

        private int getFails() {
            return fails.get();
        }

        private void resetFails() {
            fails.set(0);
        }

        private void lockUntil(long timestamp) {
            lockedUntilMs = timestamp;
        }

        private boolean isLocked(long now) {
            return now < lockedUntilMs;
        }

        /**
         * Expired once the lock is over AND no failure arrived within the lock window —
         * sub-threshold entries (1..threshold-1 failures) also expire after the quiet window.
         */
        private boolean isExpired(long now, long windowMillis) {
            return now >= lockedUntilMs && now - lastFailAtMs >= windowMillis;
        }
    }

}
