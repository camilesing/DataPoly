// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.executor.filter;

import com.cs.common.consts.Constants;
import com.cs.common.util.ClientAddressResolver;
import com.cs.common.util.InetUtils;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/**
 * The address judge of the lockout keys ({@code ClientAddressResolver}) and the two things it stands
 * on, IP-literal validation and trusted-address rules ({@code InetUtils}). All three live in common;
 * they are exercised from the package of the executor's gateway source check, which delegates to the
 * same rule matching and shares the executor's one trusted list with the token endpoint.
 */
public class ClientAddressResolverTest {

    private static final String PROXIES = "10.9.9.9, 192.0.2.0/24";

    private static String resolve(String remoteAddr, String header, String trustedProxies) {
        return ClientAddressResolver.resolve(remoteAddr,
                null == header ? Collections.emptyList() : Collections.singletonList(header), trustedProxies);
    }

    /* ---------------------------------- the judge ---------------------------------- */

    /** No request at all (a non-network caller) stays what it was: nothing to key on. */
    @Test
    public void noRequestStaysMissing() {
        assertNull(ClientAddressResolver.resolve(null, null, PROXIES));
    }

    /* ------------------------------ the servlet request ------------------------------ */

    private static HttpServletRequest request(final String remoteAddr, final java.util.Map<String, List<String>> headers) {
        return (HttpServletRequest) Proxy.newProxyInstance(ClientAddressResolverTest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (p, m, a) -> {
                    switch (m.getName()) {
                        case "getRemoteAddr":
                            return remoteAddr;
                        case "getHeaders":
                            List<String> values = headers.get(String.valueOf(a[0]));
                            return null == values ? Collections.emptyEnumeration() : Collections.enumeration(values);
                        case "getHeader":
                            List<String> single = headers.get(String.valueOf(a[0]));
                            return null == single || single.isEmpty() ? null : single.get(0);
                        default:
                            throw new AssertionError("the judge reads nothing but the peer and its one header: " + m.getName());
                    }
                });
    }

    private static java.util.Map<String, List<String>> header(String name, String... values) {
        return Collections.singletonMap(name, Arrays.asList(values));
    }

    @Test
    public void theRequestJudgeReadsTheClientIpHeaderOfATrustedPeerOnly() {
        assertEquals("203.0.113.5", ClientAddressResolver.resolve(
                request("10.9.9.9", header(Constants.REQUEST_HEADER_CLIENT_IP, "203.0.113.5")), PROXIES));
        // the classic forwarding headers are not consulted at all
        assertEquals("10.9.9.9", ClientAddressResolver.resolve(
                request("10.9.9.9", header("X-Forwarded-For", "203.0.113.5")), PROXIES));
        // repeated lines: no single client
        assertEquals("10.9.9.9", ClientAddressResolver.resolve(
                request("10.9.9.9", header(Constants.REQUEST_HEADER_CLIENT_IP, "203.0.113.5", "203.0.113.6")), PROXIES));
    }

    /** With no trusted proxies configured the header is not even looked at. */
    @Test
    public void withoutTrustedProxiesTheHeaderIsNeverRead() {
        HttpServletRequest request = (HttpServletRequest) Proxy.newProxyInstance(
                ClientAddressResolverTest.class.getClassLoader(), new Class<?>[]{HttpServletRequest.class},
                (p, m, a) -> {
                    if ("getRemoteAddr".equals(m.getName())) {
                        return "10.9.9.9";
                    }
                    throw new AssertionError("nothing but the peer address may be read, was asked for " + m.getName());
                });

        assertEquals("10.9.9.9", ClientAddressResolver.resolve(request, ""));
        assertEquals("10.9.9.9", ClientAddressResolver.resolve(request, null));
    }

    /* ------------------------------ IP literals ------------------------------ */

    /** IPv4 literals are the subset the gateway's IPv4 rules apply to. */
    @Test
    public void ipv4LiteralsAreJudgedOnTheirOwn() {
        assertTrue(InetUtils.isIpv4Literal("10.0.0.1"));
        assertFalse(InetUtils.isIpv4Literal("::1"));
        assertFalse(InetUtils.isIpv4Literal(null));
    }

    /* ------------------------------ trusted address rules ------------------------------ */

    /** The rule lists themselves are exercised in com.cs.common.util.TrustedListMatchingMatrixTest. */
    @Test
    public void theShippedDefaultTrustsLoopbackInBothSpellings() {
        assertEquals(GatewaySourceFilter.DEFAULT_TRUSTED_CIDRS, "127.0.0.1,::1");
    }

}
