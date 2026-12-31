// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.executor.filter;

import com.cs.common.exception.ResponseErrorCode;
import com.cs.common.util.InetUtils;
import com.cs.core.util.ResponseWriteUtils;
import com.google.common.base.Charsets;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.security.MessageDigest;

/**
 * Executor gateway source check filter (S2): rejects direct access that bypasses the gateway.
 *
 * <p>Two-layer validation:
 * <ol>
 *   <li>The TCP remote address must match the CIDR whitelist
 *       {@code datapoly.executor.gateway.trusted-cidrs} (IPv4 CIDR only; IPv6 exact match;
 *       IPv4-mapped IPv6 forms such as {@code ::ffff:127.0.0.1} are normalized to plain
 *       IPv4 first so dual-stack listeners still match IPv4 rules);</li>
 *   <li>Optional shared-secret header {@code X-DATAPOLY-Gateway-Token}: when
 *       {@code datapoly.executor.gateway.auth-token} is configured, it must match in constant time.</li>
 * </ol>
 * Note: no forwarded headers (X-Forwarded-For etc.) are trusted; only {@code getRemoteAddr()} is used.
 * The client address the gateway passes along ({@code X-DATAPOLY-Client-IP}) plays no part in this
 * decision — {@code ClientTokenController} reads it, for the lockout key only, through the shared
 * {@code ClientAddressResolver}, and only for a peer this filter admits.
 * Escape hatch: {@code datapoly.executor.gateway.enabled=false}.
 */
@Slf4j
@Component
public class GatewaySourceFilter implements Filter {

    public static final String GATEWAY_TOKEN_HEADER = "X-DATAPOLY-Gateway-Token";

    /** The shipped value of {@code datapoly.executor.gateway.trusted-cidrs}; read in one more place below. */
    public static final String DEFAULT_TRUSTED_CIDRS = "127.0.0.1,::1";

    @Value("${datapoly.executor.gateway.enabled:true}")
    private boolean enabled;

    @Value("${datapoly.executor.gateway.trusted-cidrs:" + DEFAULT_TRUSTED_CIDRS + "}")
    private String trustedCidrs;

    @Value("${datapoly.executor.gateway.auth-token:}")
    private String authToken;

    @Override
    public void doFilter(ServletRequest req, ServletResponse resp, FilterChain chain)
            throws IOException, ServletException {
        if (!enabled) {
            chain.doFilter(req, resp);
            return;
        }

        HttpServletRequest request = (HttpServletRequest) req;
        HttpServletResponse response = (HttpServletResponse) resp;
        String remoteAddr = request.getRemoteAddr();
        if (!isTrustedAddress(remoteAddr)) {
            reject(response, remoteAddr, "untrusted source address");
            return;
        }

        if (StringUtils.isNotBlank(authToken)) {
            String gatewayToken = request.getHeader(GATEWAY_TOKEN_HEADER);
            if (!isTokenMatched(gatewayToken)) {
                reject(response, remoteAddr, "missing or invalid gateway token");
                return;
            }
        }

        chain.doFilter(request, response);
    }

    private void reject(HttpServletResponse response, String remoteAddr, String reason)
            throws IOException {
        log.warn("Rejected direct access to executor from [{}]: {}", remoteAddr, reason);
        ResponseWriteUtils.writeError(response, HttpServletResponse.SC_FORBIDDEN,
                ResponseErrorCode.ERROR_ACCESS_FORBIDDEN, "Access denied");
    }

    private boolean isTokenMatched(String gatewayToken) {
        if (StringUtils.isBlank(gatewayToken)) {
            return false;
        }
        return MessageDigest.isEqual(
                authToken.getBytes(Charsets.UTF_8),
                gatewayToken.getBytes(Charsets.UTF_8));
    }

    private boolean isTrustedAddress(String remoteAddr) {
        return InetUtils.matchesAny(trustedCidrs, remoteAddr);
    }

    /**
     * One rule of the list against one address. Kept as the filter's public face of the matching,
     * which lives in {@link InetUtils} since the manager's trusted-proxy rules use the very same judge.
     */
    static boolean matches(String pattern, String addr) {
        return InetUtils.matches(pattern, addr);
    }

}
