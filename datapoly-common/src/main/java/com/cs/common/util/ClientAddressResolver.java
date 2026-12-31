// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.util;

import com.cs.common.consts.Constants;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.commons.lang3.StringUtils;

import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/**
 * The one judge of which address identifies the client in a rate-limit / lockout key
 * ({@code LoginGuard}, {@code ClientTokenGuard}).
 *
 * <p>Every request that matters reaches the service through the gateway, and the manager usually
 * sits behind a gateway or reverse proxy too, so the peer address ({@code getRemoteAddr()}) is the
 * proxy's: the key degenerates to {@code clientId@gateway} / {@code username@proxy}, and whoever
 * knows a clientId or a username can lock that client or the administrator out by failing a few
 * times — from anywhere. So when the peer is a trusted proxy, the client address that proxy
 * passes along is used instead.</p>
 *
 * <p>This is deliberately narrow: the header counts only when the peer matches one of the
 * configured trusted-proxy rules, and only when it is exactly one valid IP literal. Otherwise the
 * peer address is used, exactly as before. It is the caller's job to name the rules — the gateway
 * sets the header over whatever the client sent, a client that talks to the service directly is
 * not a trusted peer, so a forged header never splits a key.</p>
 *
 * <p>Access control is not decided here: {@code GatewaySourceFilter}, the firewall and every other
 * source judgment keep reading {@code getRemoteAddr()} only.</p>
 */
public final class ClientAddressResolver {

    private ClientAddressResolver() {
    }

    /**
     * The client address of {@code request} for a lockout key.
     *
     * @param trustedProxyCidrs comma-separated IPv4 CIDRs / single addresses of the proxies whose
     *                          {@value Constants#REQUEST_HEADER_CLIENT_IP} header is trusted; blank
     *                          or empty trusts nobody (the header is never even read)
     */
    public static String resolve(HttpServletRequest request, String trustedProxyCidrs) {
        String remoteAddr = request.getRemoteAddr();
        if (StringUtils.isBlank(trustedProxyCidrs)) {
            return remoteAddr;
        }
        Enumeration<String> values = request.getHeaders(Constants.REQUEST_HEADER_CLIENT_IP);
        return resolve(remoteAddr, (null == values) ? Collections.emptyList() : Collections.list(values),
                trustedProxyCidrs);
    }

    /**
     * The address to key on: {@code clientAddresses} holds exactly one valid IP literal and the
     * peer {@code remoteAddr} is a trusted proxy — then that literal; any other case, the peer.
     */
    public static String resolve(String remoteAddr, List<String> clientAddresses, String trustedProxyCidrs) {
        if (StringUtils.isBlank(trustedProxyCidrs) || null == clientAddresses || 1 != clientAddresses.size()) {
            return remoteAddr;
        }
        String clientAddress = clientAddresses.get(0);
        // A hostname, "host:port", "unknown", a joined list of proxies: names no single client,
        // so the peer address stays the key's dimension
        if (!InetUtils.isIpLiteral(clientAddress)) {
            return remoteAddr;
        }
        // Only what a trusted proxy passes along counts; from anybody else the header is the caller's claim
        if (!InetUtils.matchesAny(trustedProxyCidrs, remoteAddr)) {
            return remoteAddr;
        }
        return clientAddress;
    }
}
