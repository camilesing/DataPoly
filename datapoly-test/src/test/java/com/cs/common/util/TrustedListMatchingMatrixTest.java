// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.util;

import com.cs.executor.filter.GatewaySourceFilter;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

/**
 * A comma-separated trusted list against one address ({@link InetUtils#matchesAny}): any entry may
 * match, spaces around entries are forgiven, a malformed entry is skipped without admitting anything,
 * and no list at all trusts nobody.
 */
@RunWith(Parameterized.class)
public class TrustedListMatchingMatrixTest {

    private static final String PROXIES = "10.9.9.9, 192.0.2.0/24";

    @Parameterized.Parameters(name = "{0}")
    public static Object[][] lists() {
        return new Object[][]{
                {"a listed address", PROXIES, "10.9.9.9", true},
                {"a member of a listed network", PROXIES, "192.0.2.200", true},
                {"an IPv6 loopback written out against an IPv6 entry", "::1,127.0.0.1", "0:0:0:0:0:0:0:1", true},
                {"a neighbouring network", PROXIES, "192.0.3.200", false},
                {"an address outside every entry", PROXIES, "203.0.113.5", false},
                {"a malformed entry is skipped, the next one matches", "10.0.0.0/, 10.9.9.9", "10.9.9.9", true},
                {"a malformed entry admits nothing", "10.0.0.0/, 10.9.9.9", "10.0.0.1", false},
                {"an empty entry is nothing", "10.9.9.9,,::1", "::1", true},
                {"an empty list", "", "10.9.9.9", false},
                {"a blank list", "   ", "10.9.9.9", false},
                {"a null list", null, "10.9.9.9", false},
                {"a list of one comma", ",", "10.9.9.9", false},
                {"the any rule against no address", "0.0.0.0/0", null, false},
                {"the any rule against an empty address", "0.0.0.0/0", "", false},
                {"the shipped default covers IPv4 loopback", GatewaySourceFilter.DEFAULT_TRUSTED_CIDRS, "127.0.0.1", true},
                {"the shipped default covers IPv6 loopback", GatewaySourceFilter.DEFAULT_TRUSTED_CIDRS, "0:0:0:0:0:0:0:1", true},
        };
    }

    private final String name;
    private final String list;
    private final String address;
    private final boolean matches;

    public TrustedListMatchingMatrixTest(String name, String list, String address, boolean matches) {
        this.name = name;
        this.list = list;
        this.address = address;
        this.matches = matches;
    }

    @Test
    public void theListMatchesTheAddress() {
        Assert.assertEquals(name, matches, InetUtils.matchesAny(list, address));
    }
}
