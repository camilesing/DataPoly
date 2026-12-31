// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.executor.filter;

import com.cs.common.util.InetUtils;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

/**
 * One trusted-address rule against one client address: exact matches, CIDR prefixes, loopback
 * aliases, IPv4-mapped peers normalized to IPv4, and every malformed or unparsable input failing
 * closed. Each row runs through the shared judge and through the gateway source filter's face of it,
 * which must agree entry for entry.
 */
@RunWith(Parameterized.class)
public class AddressMatchingMatrixTest {

    @Parameterized.Parameters(name = "{0}")
    public static Object[][] rules() {
        return new Object[][]{
                {"exact IPv4", "172.28.0.40", "172.28.0.40", true},
                {"exact IPv6", "::1", "::1", true},
                {"exact IPv4, address off by one", "172.28.0.40", "172.28.0.41", false},
                {"an IPv4 loopback rule covers the IPv6 loopback", "127.0.0.1", "0:0:0:0:0:0:0:1", true},
                {"an IPv6 loopback rule covers the IPv4 loopback", "::1", "127.0.0.1", true},
                {"/24, inside", "172.28.0.0/24", "172.28.0.40", true},
                {"/24, outside", "172.28.0.0/24", "172.28.1.40", false},
                {"/8", "10.0.0.0/8", "10.99.8.7", true},
                {"/32, the address itself", "192.168.1.5/32", "192.168.1.5", true},
                {"/32, another address", "192.168.1.5/32", "192.168.1.6", false},
                {"/0 covers everything", "0.0.0.0/0", "8.8.8.8", true},
                {"a blank rule", "", "1.2.3.4", false},
                {"a rule that is no CIDR", "not-a-cidr/xx", "1.2.3.4", false},
                {"an address that is no IP", "172.28.0.0/24", "not-an-ip", false},
                {"an IPv4 rule against an IPv6 address", "172.28.0.0/24", "::1", false},
                {"a prefix length over 32", "172.28.0.0/33", "172.28.0.1", false},
                {"no prefix length after the slash", "10.0.0.0/", "10.0.0.1", false},
                {"a blank network base", "/24", "1.2.3.4", false},
                {"a negative prefix length", "10.0.0.0/-1", "10.0.0.1", false},
                {"an unparsable network base", "not-an-ip/8", "1.2.3.4", false},
                {"an unparsable octet in the network", "10.0.0.a/8", "10.0.0.1", false},
                {"a negative octet in the network", "10.-1.0.1/24", "10.0.0.1", false},
                {"an octet over 255 in the network", "10.0.0.300/24", "10.0.0.1", false},
                {"a negative octet in the address", "10.0.0.0/8", "-1.2.3.4", false},
                {"an octet over 255 in the address", "10.0.0.0/8", "300.2.3.4", false},
                {"a blank address", "10.0.0.0/8", " ", false},
                {"the mapped prefix without a dotted quad is left as it is", "::ffff:abc", "::ffff:abc", true},
                {"the mapped prefix without a dotted quad against an IPv4 rule", "127.0.0.1", "::ffff:abc", false},
                {"an IPv4 rule against a mapped peer", "127.0.0.1", "::ffff:127.0.0.1", true},
                {"a mapped rule against an IPv4 peer", "::ffff:127.0.0.1", "127.0.0.1", true},
                {"/24 against a mapped peer, inside", "172.28.0.0/24", "::ffff:172.28.0.40", true},
                {"/24 against a mapped peer, outside", "172.28.0.0/24", "::ffff:172.28.1.40", false},
                {"an exact rule against a mapped peer off by one", "172.28.0.40", "::ffff:172.28.0.41", false},
                {"an uppercase mapped prefix", "10.0.0.0/8", "::FFFF:10.99.8.7", true},
                {"an IPv4 rule against a real IPv6 address fails closed", "172.28.0.0/24", "2001:db8::1", false},
        };
    }

    private final String name;
    private final String rule;
    private final String address;
    private final boolean matches;

    public AddressMatchingMatrixTest(String name, String rule, String address, boolean matches) {
        this.name = name;
        this.rule = rule;
        this.address = address;
        this.matches = matches;
    }

    @Test
    public void theSharedJudgeAndTheFilterAgree() {
        Assert.assertEquals(name, matches, InetUtils.matches(rule, address));
        Assert.assertEquals("the gateway source filter delegates to the shared judge: " + name,
                matches, GatewaySourceFilter.matches(rule, address));
    }
}
