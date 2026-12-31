// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.util;

import com.cs.testing.ServletTestSupport;
import org.junit.After;
import org.junit.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;

public class ServletUtilsTest {

    /**
     * A request whose {@code getRequestURL()} reads back as {@code url} (the mock rebuilds it from
     * scheme, server and port, so those come from the URL) for the path {@code uri}, from
     * {@code remoteAddr} (null: the default peer) carrying {@code headers}.
     */
    private HttpServletRequest fakeRequest(String url, String uri, String remoteAddr, Map<String, String> headers) {
        java.net.URI parsed = java.net.URI.create(url);
        MockHttpServletRequest request = ServletTestSupport.request("GET", uri);
        request.setScheme(parsed.getScheme());
        request.setServerName(parsed.getHost());
        request.setServerPort(parsed.getPort() >= 0 ? parsed.getPort()
                : "https".equals(parsed.getScheme()) ? 443 : 80);
        if (null != remoteAddr) {
            request.setRemoteAddr(remoteAddr);
        }
        headers.forEach(request::addHeader);
        return request;
    }

    /** Same request, but every header lookup blows up: getIpAddr must fall back to 0.0.0.0. */
    private HttpServletRequest throwingHeaderRequest(String remoteAddr) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/x") {
            @Override
            public String getHeader(String name) {
                throw new IllegalStateException("header access exploded");
            }
        };
        request.setRemoteAddr(remoteAddr);
        return request;
    }

    private void bind(HttpServletRequest request) {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    private static Map<String, String> headers(String... pairs) {
        Map<String, String> map = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put(pairs[i], pairs[i + 1]);
        }
        return map;
    }

    @After
    public void unbind() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    public void testCurrentRequestResolvedFromHolder() {
        HttpServletRequest request = fakeRequest("http://h/x", "/x", null, new HashMap<String, String>());
        bind(request);
        assertSame(request, ServletUtils.getHttpServletRequest());
    }

    @Test
    public void testUserAgent() {
        Map<String, String> headers = new HashMap<>();
        headers.put("user-agent", "ua-1");
        bind(fakeRequest("http://api.example.com/svc/a", "/svc/a", null, headers));
        assertEquals("ua-1", ServletUtils.getUserAgent());
    }

    @Test
    public void testIpAddrHeaderFallbackChain() {
        Map<String, String> headers = new HashMap<>();
        headers.put("x-forwarded-for", "unknown");
        headers.put("WL-Proxy-Client-IP", "8.8.4.4");
        bind(fakeRequest("http://h/x", "/x", "10.0.0.1", headers));
        assertEquals("8.8.4.4", ServletUtils.getIpAddr());
    }

    @Test
    public void testForwardedChainIsRecordedAsItsFirstAddress() {
        // the audit record shows the client, not the proxies behind it
        bind(fakeRequest("http://h/x", "/x", "10.0.0.9", headers("x-forwarded-for", " 1.2.3.4 , 10.0.0.1, 10.0.0.2")));
        assertEquals("1.2.3.4", ServletUtils.getIpAddr());
    }

    @Test
    public void testIpAddrFallsBackToRemoteAddr() {
        bind(fakeRequest("http://h/x", "/x", "10.0.0.2", new HashMap<String, String>()));
        assertEquals("10.0.0.2", ServletUtils.getIpAddr());
    }

    @Test
    public void testFirstValidHeaderWins() {
        // a real x-forwarded-for short-circuits the whole chain
        bind(fakeRequest("http://h/x", "/x", "10.0.0.3", headers("x-forwarded-for", "1.2.3.4")));
        assertEquals("1.2.3.4", ServletUtils.getIpAddr());

        // empty x-forwarded-for falls through to Proxy-Client-IP, which then wins
        bind(fakeRequest("http://h/x", "/x", "10.0.0.3", headers("x-forwarded-for", "", "Proxy-Client-IP", "5.6.7.8")));
        assertEquals("5.6.7.8", ServletUtils.getIpAddr());
    }

    @Test
    public void testUnknownProxyClientIpFallsThroughToWlProxy() {
        bind(fakeRequest("http://h/x", "/x", "10.0.0.4", headers(
                "x-forwarded-for", "unknown",
                "Proxy-Client-IP", "unknown",
                "WL-Proxy-Client-IP", "7.7.7.7")));
        assertEquals("7.7.7.7", ServletUtils.getIpAddr());
    }

    @Test
    public void testHttpClientIpHeaderUsedWhenEarlierOnesUnknown() {
        bind(fakeRequest("http://h/x", "/x", "10.0.0.5", headers(
                "x-forwarded-for", "unknown",
                "Proxy-Client-IP", "unknown",
                "WL-Proxy-Client-IP", "unknown",
                "HTTP_CLIENT_IP", "9.9.9.9")));
        assertEquals("9.9.9.9", ServletUtils.getIpAddr());
    }

    @Test
    public void testHttpXForwardedForHeaderUsedLast() {
        bind(fakeRequest("http://h/x", "/x", "10.0.0.6", headers(
                "x-forwarded-for", "unknown",
                "Proxy-Client-IP", "unknown",
                "WL-Proxy-Client-IP", "unknown",
                "HTTP_CLIENT_IP", "unknown",
                "HTTP_X_FORWARDED_FOR", "11.11.11.11")));
        assertEquals("11.11.11.11", ServletUtils.getIpAddr());
    }

    @Test
    public void testAllHeadersUnknownFallsBackToRemoteAddr() {
        bind(fakeRequest("http://h/x", "/x", "10.0.0.7", headers(
                "x-forwarded-for", "unknown",
                "Proxy-Client-IP", "unknown",
                "WL-Proxy-Client-IP", "unknown",
                "HTTP_CLIENT_IP", "unknown",
                "HTTP_X_FORWARDED_FOR", "unknown")));
        assertEquals("10.0.0.7", ServletUtils.getIpAddr());
    }

    @Test
    public void testHeaderExplosionYieldsDefaultIp() {
        bind(throwingHeaderRequest("10.0.0.8"));
        assertEquals("0.0.0.0", ServletUtils.getIpAddr());
    }
}
