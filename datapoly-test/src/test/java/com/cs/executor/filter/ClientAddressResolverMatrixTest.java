// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.executor.filter;

import com.cs.common.util.ClientAddressResolver;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * The address judge of the lockout keys: what {@link ClientAddressResolver#resolve} keys on for a peer
 * address, the client-IP header values it was handed and the trusted proxies. A trusted peer passes a
 * single IP literal through; anything else — an untrusted peer, no header, a header that names no
 * single address, several header values, no trusted proxies — keys on the peer address.
 */
@RunWith(Parameterized.class)
public class ClientAddressResolverMatrixTest {

    private static final String PROXIES = "10.9.9.9, 192.0.2.0/24";

    @Parameterized.Parameters(name = "{0}")
    public static Object[][] cases() {
        List<String> none = Collections.emptyList();
        String peer = "10.9.9.9";
        Object[][] rows = new Object[][]{
                // a trusted proxy passes the client address through
                {"a listed proxy passes the header through", peer, values("203.0.113.5"), PROXIES, "203.0.113.5"},
                {"a member of a trusted network passes it through", "192.0.2.77", values("203.0.113.5"), PROXIES, "203.0.113.5"},
                {"the client may be on IPv6", peer, values("2001:db8::1"), PROXIES, "2001:db8::1"},
                // the header is the caller's claim, the peer address is the fact
                {"an untrusted peer cannot choose its own address", "198.51.100.1", values("203.0.113.5"), PROXIES, "198.51.100.1"},
                {"an untrusted peer claiming to be a proxy", "198.51.100.1", values("10.9.9.9"), PROXIES, "198.51.100.1"},
                // blank / empty list = the property's default: nobody is trusted
                {"an empty trusted list", peer, values("203.0.113.5"), "", peer},
                {"a blank trusted list", peer, values("203.0.113.5"), "  ", peer},
                {"a null trusted list", peer, values("203.0.113.5"), null, peer},
                // no header means the peer address
                {"no header values", peer, none, PROXIES, peer},
                {"an empty header value", peer, values(""), PROXIES, peer},
                {"a null header list", peer, null, PROXIES, peer},
                // two lines, or a chain of proxies that appended: one bucket cannot be keyed on a list
                {"two header values", peer, values("203.0.113.5", "203.0.113.6"), PROXIES, peer},
                // dual-stack listeners report an IPv4 peer in its IPv4-mapped form
                {"a mapped peer still matches the IPv4 rule", "::ffff:10.9.9.9", values("203.0.113.5"), PROXIES, "203.0.113.5"},
                {"a mapped loopback peer against a loopback rule", "::ffff:127.0.0.1", values("203.0.113.5"), "127.0.0.1", "203.0.113.5"},
                {"an IPv6 loopback peer against a loopback rule", "0:0:0:0:0:0:0:1", values("203.0.113.5"), "127.0.0.1", "203.0.113.5"},
                // no peer address at all stays missing
                {"a missing peer address stays missing", null, values("203.0.113.5"), PROXIES, null},
        };
        List<Object[]> all = new ArrayList<>(Arrays.asList(rows));
        // only an IP literal counts: a hostname, host:port, the proxies' unknown, a joined chain, text
        // that would break a log line — each leaves the key on the peer address
        for (String header : new String[]{
                "unknown", "client.example", "203.0.113.5:8080", "203.0.113.5, 203.0.113.6",
                "203.0.113.5 203.0.113.6", " 203.0.113.5", "203.0.113.5 ", "\u00a0203.0.113.5",
                "203.0.113.5\r\nX-Forwarded-For: 127.0.0.1", "203.0.113.256", "1.2.3", "1.2.3.4.5",
                "999.1.1.1", "-1.2.3.4", "1.2.3.+4", "0x7f.0.0.1", "2130706433",
                "fe80::1%eth0", "[::1]", "[2001:db8::1]:8080",
                "1:2:3:4:5:6:7", "1:2:3:4:5:6:7:8:9", "1::2::3", ":", ":::", "12345::", "g::1",
                "1:2:3:4:5:1.2.3.4", "1:2:3:4:5:6:7:1.2.3.4", "1.2.3.4:80", "::ffff:1.2.3.4:80",
                "203.0.113.5,", ",203.0.113.5", String.join("", Collections.nCopies(80, "a")),
                String.join("", Collections.nCopies(70, "1:")) + "1",
                // longer than any IP literal can be written, even when every character of it is legal
                String.join(":", Collections.nCopies(40, "abcd"))}) {
            all.add(new Object[]{"a header that is no IP literal is ignored: [" + header + "]", peer, values(header), PROXIES, peer});
        }
        return all.toArray(new Object[0][]);
    }

    private static List<String> values(String... values) {
        return Arrays.asList(values);
    }

    private final String name;
    private final String peer;
    private final List<String> headerValues;
    private final String trustedProxies;
    private final String expected;

    public ClientAddressResolverMatrixTest(String name, String peer, List<String> headerValues,
                                           String trustedProxies, String expected) {
        this.name = name;
        this.peer = peer;
        this.headerValues = headerValues;
        this.trustedProxies = trustedProxies;
        this.expected = expected;
    }

    @Test
    public void theKeyIsWhatTheJudgePicks() {
        Assert.assertEquals(name, expected, ClientAddressResolver.resolve(peer, headerValues, trustedProxies));
    }
}
