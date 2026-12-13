// Use of this source code is governed by a BSD-style license
package com.cs.executor.filter;

import com.cs.common.consts.Constants;
import com.cs.common.util.ClientAddressResolver;
import com.cs.common.util.InetUtils;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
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

    @Test
    public void aTrustedProxyPassesTheClientAddressThrough() {
        assertEquals("203.0.113.5", resolve("10.9.9.9", "203.0.113.5", PROXIES));
        // a member of a trusted network, not only the listed address itself
        assertEquals("203.0.113.5", resolve("192.0.2.77", "203.0.113.5", PROXIES));
        // the client may well be on IPv6
        assertEquals("2001:db8::1", resolve("10.9.9.9", "2001:db8::1", PROXIES));
    }

    @Test
    public void anUntrustedPeerCannotChooseItsOwnAddress() {
        assertEquals("the header is the caller's claim, the peer address is the fact",
                "198.51.100.1", resolve("198.51.100.1", "203.0.113.5", PROXIES));
        assertEquals("198.51.100.1", resolve("198.51.100.1", "10.9.9.9", PROXIES));
    }

    @Test
    public void withoutTrustedProxiesNobodyIsTrusted() {
        // blank / empty list = the property's default: the shipped behavior before it existed
        assertEquals("10.9.9.9", resolve("10.9.9.9", "203.0.113.5", ""));
        assertEquals("10.9.9.9", resolve("10.9.9.9", "203.0.113.5", "  "));
        assertEquals("10.9.9.9", resolve("10.9.9.9", "203.0.113.5", null));
    }

    @Test
    public void noHeaderMeansThePeerAddress() {
        assertEquals("10.9.9.9", resolve("10.9.9.9", null, PROXIES));
        assertEquals("10.9.9.9", resolve("10.9.9.9", "", PROXIES));
    }

    /**
     * Only an IP literal counts. Anything that names no single client address — a hostname, a
     * {@code host:port} pair, the proxies' {@code unknown}, a joined chain of addresses, text that
     * would break a log line — leaves the key on the peer address.
     */
    @Test
    public void aHeaderThatIsNoIpLiteralIsIgnored() {
        String[] malformed = {
                "unknown", "client.example", "203.0.113.5:8080", "203.0.113.5, 203.0.113.6",
                "203.0.113.5 203.0.113.6", " 203.0.113.5", "203.0.113.5 ", "\u00a0203.0.113.5",
                "203.0.113.5\r\nX-Forwarded-For: 127.0.0.1", "203.0.113.256", "1.2.3", "1.2.3.4.5",
                "999.1.1.1", "-1.2.3.4", "1.2.3.+4", "0x7f.0.0.1", "2130706433",
                "fe80::1%eth0", "[::1]", "[2001:db8::1]:8080",
                "1:2:3:4:5:6:7", "1:2:3:4:5:6:7:8:9", "1::2::3", ":", ":::", "12345::", "g::1",
                "1:2:3:4:5:1.2.3.4", "1:2:3:4:5:6:7:1.2.3.4", "1.2.3.4:80", "::ffff:1.2.3.4:80",
                "203.0.113.5,", ",203.0.113.5", String.join("", Collections.nCopies(80, "a")),
                String.join("", Collections.nCopies(70, "1:")) + "1"};
        for (String header : malformed) {
            assertEquals("a trusted proxy would never pass [" + header + "]", "10.9.9.9",
                    resolve("10.9.9.9", header, PROXIES));
        }
        // longer than any IP literal can be written, even when every character of it is legal
        String tooLong = String.join(":", Collections.nCopies(40, "abcd"));
        assertEquals("10.9.9.9", resolve("10.9.9.9", tooLong, PROXIES));
    }

    @Test
    public void severalHeaderValuesNameNoSingleClient() {
        // two lines, or a chain of proxies that appended: one bucket cannot be keyed on a list
        assertEquals("10.9.9.9", ClientAddressResolver.resolve("10.9.9.9",
                Arrays.asList("203.0.113.5", "203.0.113.6"), PROXIES));
        assertEquals("10.9.9.9", ClientAddressResolver.resolve("10.9.9.9", new ArrayList<>(), PROXIES));
        assertEquals("10.9.9.9", ClientAddressResolver.resolve("10.9.9.9", null, PROXIES));
    }

    /** Dual-stack listeners report an IPv4 peer in its IPv4-mapped form; a loopback rule must still cover it. */
    @Test
    public void anIpv4MappedPeerStillMatchesTheIpv4Rule() {
        assertEquals("203.0.113.5", resolve("::ffff:10.9.9.9", "203.0.113.5", PROXIES));
        assertEquals("203.0.113.5", resolve("::ffff:127.0.0.1", "203.0.113.5", "127.0.0.1"));
        assertEquals("203.0.113.5", resolve("0:0:0:0:0:0:0:1", "203.0.113.5", "127.0.0.1"));
    }

    /** No peer address at all (a non-network request) stays what it was: nothing to key on, no header to trust. */
    @Test
    public void aMissingPeerAddressStaysMissing() {
        assertNull(resolve(null, "203.0.113.5", PROXIES));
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

    @Test
    public void ipLiteralsAreRecognizedAndNothingElseIs() throws Exception {
        String[] literals = {"1.2.3.4", "0.0.0.0", "255.255.255.255", "127.0.0.1",
                "::", "::1", "1::", "1:2:3:4:5:6:7:8", "0:0:0:0:0:0:0:1", "1:2:3:4:5:6:7::", "1::8",
                "::ffff:192.0.2.1", "::ffff:abc", "1:2:3:4:5:6:1.2.3.4", "1:2:3:4:5::1.2.3.4",
                "2001:db8:0:0:0:0:2:1", "2001:db8::2:1", "fe80::", "0:0:0:0:0:0:0:0"};
        for (String literal : literals) {
            assertTrue("an IP literal: " + literal, InetUtils.isIpLiteral(literal));
            // what is accepted must also be what the JDK parses as an address, never a name to look up
            assertTrue("the JDK must see an address in " + literal, InetAddress.getByName(literal) != null);
        }

        String[] notLiterals = {"", "1.2.3", "1.2.3.4.5", "256.0.0.1", "1.2.3.4 ", " 1.2.3.4", "localhost",
                "1.2.3.4:80", "[::1]", "fe80::1%eth0", "1:2:3:4:5:6:7", "1:2:3:4:5:6:7:8:9", "1::2::3", ":::",
                "1:2:3:4:5:6:1.2.3.4:7", "unknown", "a.b.c.d", "1.2.3.4,5.6.7.8", "1.2.3.4\n5.6.7.8", "::ffff:1.2.3.256"};
        for (String value : notLiterals) {
            assertFalse("not an IP literal: [" + value + "]", InetUtils.isIpLiteral(value));
        }
        assertFalse(InetUtils.isIpLiteral(null));
        assertFalse(InetUtils.isIpLiteral(String.join("", Collections.nCopies(65, "1"))));
        // within the length bound, but still not an address
        assertFalse(InetUtils.isIpLiteral(String.join("", Collections.nCopies(64, "1"))));
        assertTrue(InetUtils.isIpLiteral("0000:0000:0000:0000:0000:ffff:255.255.255.255"));

        assertTrue(InetUtils.isIpv4Literal("10.0.0.1"));
        assertFalse(InetUtils.isIpv4Literal("::1"));
        assertFalse(InetUtils.isIpv4Literal(null));
    }

    /* ------------------------------ trusted address rules ------------------------------ */

    @Test
    public void aRuleListMatchesAnyOfItsEntriesAndForgivesSpaces() {
        assertTrue(InetUtils.matchesAny(PROXIES, "10.9.9.9"));
        assertTrue(InetUtils.matchesAny(PROXIES, "192.0.2.200"));
        assertTrue(InetUtils.matchesAny("::1,127.0.0.1", "0:0:0:0:0:0:0:1"));
        assertFalse(InetUtils.matchesAny(PROXIES, "192.0.3.200"));
        assertFalse(InetUtils.matchesAny(PROXIES, "203.0.113.5"));
    }

    /** One mistyped entry must not disable the list — nor must it admit anything. */
    @Test
    public void aMalformedEntryIsSkippedWhileTheOthersKeepWorking() {
        assertTrue(InetUtils.matchesAny("10.0.0.0/, 10.9.9.9", "10.9.9.9"));
        assertFalse(InetUtils.matchesAny("10.0.0.0/, 10.9.9.9", "10.0.0.1"));
        assertTrue("an empty entry is nothing", InetUtils.matchesAny("10.9.9.9,,::1", "::1"));
    }

    /** No rules at all means nobody is trusted: an unset list fails closed instead of matching everything. */
    @Test
    public void anEmptyRuleListMatchesNothing() {
        assertFalse(InetUtils.matchesAny("", "10.9.9.9"));
        assertFalse(InetUtils.matchesAny("   ", "10.9.9.9"));
        assertFalse(InetUtils.matchesAny(null, "10.9.9.9"));
        assertFalse(InetUtils.matchesAny(",", "10.9.9.9"));
    }

    @Test
    public void aMissingAddressMatchesNoRule() {
        assertFalse(InetUtils.matchesAny("0.0.0.0/0", null));
        assertFalse(InetUtils.matchesAny("0.0.0.0/0", ""));
        assertFalse(InetUtils.matches("0.0.0.0/0", " "));
    }

    /** The filter's own face of the matching is the shared one, entry for entry. */
    @Test
    public void theGatewaySourceFilterDelegatesToTheSharedMatching() {
        assertTrue(GatewaySourceFilter.matches("172.28.0.0/24", "172.28.0.40"));
        assertTrue(GatewaySourceFilter.matches("127.0.0.1", "::ffff:127.0.0.1"));
        assertFalse(GatewaySourceFilter.matches("10.0.0.0/", "10.0.0.1"));
        assertEquals(GatewaySourceFilter.DEFAULT_TRUSTED_CIDRS, "127.0.0.1,::1");
        assertTrue("the shipped default is a well-formed list",
                InetUtils.matchesAny(GatewaySourceFilter.DEFAULT_TRUSTED_CIDRS, "127.0.0.1"));
        assertTrue(InetUtils.matchesAny(GatewaySourceFilter.DEFAULT_TRUSTED_CIDRS, "0:0:0:0:0:0:0:1"));
    }
}
