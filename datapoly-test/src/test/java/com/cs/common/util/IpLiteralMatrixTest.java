// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.util;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.net.InetAddress;

/**
 * What counts as an IP literal for {@link InetUtils#isIpLiteral}: the lockout keys are keyed on it, so
 * only what the JDK parses as an address qualifies — never a name to look up, never a list, never a
 * value with a port, zone or bracket.
 */
@RunWith(Parameterized.class)
public class IpLiteralMatrixTest {

    @Parameterized.Parameters(name = "{0}")
    public static Object[][] values() {
        String ones65 = String.join("", java.util.Collections.nCopies(65, "1"));
        String ones64 = String.join("", java.util.Collections.nCopies(64, "1"));
        return new Object[][]{
                {"IPv4", "1.2.3.4", true},
                {"the any address", "0.0.0.0", true},
                {"the broadcast address", "255.255.255.255", true},
                {"loopback", "127.0.0.1", true},
                {"the unspecified IPv6 address", "::", true},
                {"IPv6 loopback", "::1", true},
                {"IPv6 with a leading compression", "1::", true},
                {"IPv6 in full", "1:2:3:4:5:6:7:8", true},
                {"IPv6 loopback written out", "0:0:0:0:0:0:0:1", true},
                {"IPv6 with a trailing compression", "1:2:3:4:5:6:7::", true},
                {"IPv6 compressed to one group", "1::8", true},
                {"IPv4-mapped with a dotted quad", "::ffff:192.0.2.1", true},
                {"IPv4-mapped prefix without a dotted quad", "::ffff:abc", true},
                {"IPv4 embedded at the end", "1:2:3:4:5:6:1.2.3.4", true},
                {"IPv4 embedded after a compression", "1:2:3:4:5::1.2.3.4", true},
                {"IPv6 with zero groups written out", "2001:db8:0:0:0:0:2:1", true},
                {"the same, compressed", "2001:db8::2:1", true},
                {"a link-local prefix", "fe80::", true},
                {"all groups zero, written out", "0:0:0:0:0:0:0:0", true},
                {"IPv4-mapped, every group written out", "0000:0000:0000:0000:0000:ffff:255.255.255.255", true},
                {"empty", "", false},
                {"three octets", "1.2.3", false},
                {"five octets", "1.2.3.4.5", false},
                {"an octet over 255", "256.0.0.1", false},
                {"a trailing space", "1.2.3.4 ", false},
                {"a leading space", " 1.2.3.4", false},
                {"a host name", "localhost", false},
                {"a host:port pair", "1.2.3.4:80", false},
                {"a bracketed address", "[::1]", false},
                {"a zone id", "fe80::1%eth0", false},
                {"seven groups", "1:2:3:4:5:6:7", false},
                {"nine groups", "1:2:3:4:5:6:7:8:9", false},
                {"two compressions", "1::2::3", false},
                {"a lone colon", ":", false},
                {"three colons", ":::", false},
                {"an IPv4 embedded with one group too many", "1:2:3:4:5:6:1.2.3.4:7", false},
                {"a word", "unknown", false},
                {"a dotted name", "a.b.c.d", false},
                {"two addresses", "1.2.3.4,5.6.7.8", false},
                {"two addresses on two lines", "1.2.3.4\n5.6.7.8", false},
                {"IPv4-mapped with an octet over 255", "::ffff:1.2.3.256", false},
                {"null", null, false},
                {"65 ones: longer than any literal", ones65, false},
                {"64 ones: within the length bound, still not an address", ones64, false},
        };
    }

    private final String name;
    private final String value;
    private final boolean literal;

    public IpLiteralMatrixTest(String name, String value, boolean literal) {
        this.name = name;
        this.value = value;
        this.literal = literal;
    }

    @Test
    public void isJudgedAsALiteral() throws Exception {
        Assert.assertEquals(name, literal, InetUtils.isIpLiteral(value));
        if (literal) {
            // what is accepted must also be what the JDK parses as an address, never a name to look up
            Assert.assertNotNull("the JDK must see an address in " + value, InetAddress.getByName(value));
        }
    }
}
