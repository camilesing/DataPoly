// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.executor.filter;

import com.cs.common.consts.Constants;
import com.cs.testing.ServletTestSupport;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.Before;
import org.junit.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;
import static com.cs.testing.ReflectionTestSupport.setField;

/**
 * Tests for the gateway source check (S2): static address matching plus the {@code doFilter}
 * behavior — enable switch, trusted-address pass-through, optional shared-secret header with
 * constant-time comparison, and fail-closed 403 rejection.
 */
public class GatewaySourceFilterTest {

    private GatewaySourceFilter filter;
    private final AtomicInteger chainCalls = new AtomicInteger();
    /** What the filter answered: status, headers and body are read back from it. */
    private MockHttpServletResponse response;

    @Before
    public void setUp() {
        filter = new GatewaySourceFilter();
        chainCalls.set(0);
        response = ServletTestSupport.response();
    }

    /** A GET /api/demo from {@code remoteAddr} carrying {@code headers}. */
    private HttpServletRequest request(String remoteAddr, Map<String, String> headers) {
        MockHttpServletRequest request = ServletTestSupport.request("GET", "/api/demo");
        request.setRemoteAddr(remoteAddr);
        headers.forEach(request::addHeader);
        return request;
    }

    private FilterChain chain() {
        return (req, resp) -> chainCalls.incrementAndGet();
    }

    private void configure(boolean enabled, String cidrs, String authToken) throws Exception {
        setField(filter, "enabled", enabled);
        setField(filter, "trustedCidrs", cidrs);
        setField(filter, "authToken", authToken);
    }

    /* ------------------------------ static matching ------------------------------ */

    // The static matching moved to com.cs.common.util.AddressMatchingMatrixTest, which runs every
    // rule through InetUtils.matches and through GatewaySourceFilter.matches side by side.

    /* -------------------------------- doFilter -------------------------------- */

    @Test
    public void disabledFilterPassesEverythingThrough() throws Exception {
        configure(false, "127.0.0.1,::1", "");
        filter.doFilter(request("8.8.8.8", new HashMap<>()), response, chain());
        assertEquals(1, chainCalls.get());
        assertTrue(ServletTestSupport.body(response).isEmpty());
    }

    @Test
    public void trustedLoopbackWithoutTokenPasses() throws Exception {
        configure(true, "127.0.0.1,::1", "");
        filter.doFilter(request("127.0.0.1", new HashMap<>()), response, chain());
        assertEquals(1, chainCalls.get());
    }

    @Test
    public void loopbackAliasIpv6FormPassesWithDefaults() throws Exception {
        configure(true, "127.0.0.1,::1", "");
        filter.doFilter(request("0:0:0:0:0:0:0:1", new HashMap<>()), response, chain());
        assertEquals(1, chainCalls.get());
    }

    @Test
    public void untrustedAddressIsRejectedWith403() throws Exception {
        configure(true, "127.0.0.1,::1", "");
        filter.doFilter(request("8.8.8.8", new HashMap<>()), response, chain());
        assertEquals("untrusted source must not reach the chain", 0, chainCalls.get());
        assertEquals(403, response.getStatus());
        assertTrue("application/json", String.valueOf(response.getContentType()).startsWith("application/json"));
        assertEquals("UTF-8", response.getCharacterEncoding());
        assertTrue("403 body must be a ResultEntity JSON, was: " + ServletTestSupport.body(response),
                ServletTestSupport.body(response).contains("\"code\":403"));
    }

    /**
     * Access control reads the peer address only. The client-IP header the gateway stamps for the lockout
     * keys is not a source of trust: an untrusted peer that sends it — or any of the classic forwarding
     * headers — is rejected exactly like one that sends nothing.
     */
    @Test
    public void forwardedClientAddressesDoNotMakeAnUntrustedSourceTrusted() throws Exception {
        configure(true, "127.0.0.1,::1", "");
        Map<String, String> headers = new HashMap<>();
        headers.put("X-Forwarded-For", "127.0.0.1");
        headers.put(Constants.REQUEST_HEADER_CLIENT_IP, "127.0.0.1");

        filter.doFilter(request("8.8.8.8", headers), response, chain());

        assertEquals("a forged source must not reach the chain", 0, chainCalls.get());
        assertEquals(403, response.getStatus());
        assertTrue(ServletTestSupport.body(response).contains("\"code\":403"));
    }

    @Test
    public void anEmptyTrustedListAdmitsNobody() throws Exception {
        configure(true, " , ", "");
        filter.doFilter(request("127.0.0.1", new HashMap<>()), response, chain());
        assertEquals(0, chainCalls.get());
        assertTrue(ServletTestSupport.body(response).contains("\"code\":403"));
    }

    @Test
    public void blankRemoteAddrIsRejectedFailClosed() throws Exception {
        configure(true, "127.0.0.1,::1", "");
        filter.doFilter(request("", new HashMap<>()), response, chain());
        assertEquals(0, chainCalls.get());
        assertTrue(ServletTestSupport.body(response).contains("\"code\":403"));
    }

    @Test
    public void customCidrListWithSpacesAndMultipleEntries() throws Exception {
        configure(true, "10.0.0.0/8, 192.168.0.0/16", "");
        filter.doFilter(request("10.1.2.3", new HashMap<>()), response, chain());
        assertEquals(1, chainCalls.get());
        filter.doFilter(request("192.168.5.6", new HashMap<>()), response, chain());
        assertEquals(2, chainCalls.get());
        filter.doFilter(request("11.0.0.1", new HashMap<>()), response, chain());
        assertEquals("address outside every configured CIDR is rejected", 2, chainCalls.get());
        assertTrue(ServletTestSupport.body(response).contains("\"code\":403"));
    }

    @Test
    public void matchingGatewayTokenPasses() throws Exception {
        configure(true, "127.0.0.1,::1", "s3cr3t-token");
        Map<String, String> headers = new HashMap<>();
        headers.put(GatewaySourceFilter.GATEWAY_TOKEN_HEADER, "s3cr3t-token");
        filter.doFilter(request("127.0.0.1", headers), response, chain());
        assertEquals(1, chainCalls.get());
    }

    @Test
    public void missingGatewayTokenIsRejected() throws Exception {
        configure(true, "127.0.0.1,::1", "s3cr3t-token");
        filter.doFilter(request("127.0.0.1", new HashMap<>()), response, chain());
        assertEquals(0, chainCalls.get());
        assertTrue(ServletTestSupport.body(response).contains("\"code\":403"));
    }

    @Test
    public void blankGatewayTokenIsRejected() throws Exception {
        configure(true, "127.0.0.1,::1", "s3cr3t-token");
        Map<String, String> headers = new HashMap<>();
        headers.put(GatewaySourceFilter.GATEWAY_TOKEN_HEADER, " ");
        filter.doFilter(request("127.0.0.1", headers), response, chain());
        assertEquals(0, chainCalls.get());
        assertTrue(ServletTestSupport.body(response).contains("\"code\":403"));
    }

    @Test
    public void wrongGatewayTokenIsRejected() throws Exception {
        configure(true, "127.0.0.1,::1", "s3cr3t-token");
        Map<String, String> headers = new HashMap<>();
        headers.put(GatewaySourceFilter.GATEWAY_TOKEN_HEADER, "wrong-token");
        filter.doFilter(request("127.0.0.1", headers), response, chain());
        assertEquals(0, chainCalls.get());
        assertTrue(ServletTestSupport.body(response).contains("\"code\":403"));
    }
}
