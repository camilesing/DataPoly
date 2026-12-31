// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.gateway;

import com.cs.common.enums.OnOffEnum;
import com.cs.common.enums.WhiteBlackEnum;
import com.cs.persistence.entity.FirewallRulesEntity;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import static org.junit.Assert.assertEquals;

/**
 * What a loaded rule snapshot answers for a client address: one row per (status, mode, addresses,
 * client) — a white list admits the listed only, a black list denies the listed only, OFF admits
 * everyone, and a white list without addresses admits nobody.
 */
@RunWith(Parameterized.class)
public class FirewallRulesMatrixTest {

    @Parameterized.Parameters(name = "{0}")
    public static Object[][] cases() {
        return new Object[][]{
                {"white list, listed address", OnOffEnum.ON, WhiteBlackEnum.WHITE, "1.2.3.4\n 5.6.7.8 \n\n", "1.2.3.4", true},
                {"white list, listed address with the spaces around it trimmed", OnOffEnum.ON, WhiteBlackEnum.WHITE,
                        "1.2.3.4\n 5.6.7.8 \n\n", "5.6.7.8", true},
                {"white list, address that is not listed", OnOffEnum.ON, WhiteBlackEnum.WHITE, "1.2.3.4\n 5.6.7.8 \n\n",
                        "9.9.9.9", false},
                {"black list, listed address", OnOffEnum.ON, WhiteBlackEnum.BLACK, "1.2.3.4", "1.2.3.4", false},
                {"black list, address that is not listed", OnOffEnum.ON, WhiteBlackEnum.BLACK, "1.2.3.4", "5.6.7.8", true},
                {"OFF, any address", OnOffEnum.OFF, WhiteBlackEnum.WHITE, "", "1.2.3.4", true},
                {"OFF, any other address", OnOffEnum.OFF, WhiteBlackEnum.WHITE, "", "9.9.9.9", true},
                {"white list without addresses denies all", OnOffEnum.ON, WhiteBlackEnum.WHITE, null, "1.2.3.4", false},
        };
    }

    private final OnOffEnum status;
    private final WhiteBlackEnum mode;
    private final String addresses;
    private final String client;
    private final boolean allowed;

    public FirewallRulesMatrixTest(String name, OnOffEnum status, WhiteBlackEnum mode, String addresses,
                                   String client, boolean allowed) {
        this.status = status;
        this.mode = mode;
        this.addresses = addresses;
        this.client = client;
        this.allowed = allowed;
    }

    @Test
    public void loadedRulesAnswerForTheClient() {
        FirewallFilterService service = new FirewallFilterService();
        service.loaded = new FirewallFilterService.LoadedFirewallRules(FirewallRulesEntity.builder()
                .id(1L).status(status).mode(mode).addresses(addresses).build());

        assertEquals("loaded from a snapshot", true, service.isLoaded());
        assertEquals(client + " against " + mode + " " + status, allowed, service.canAccess(client));
    }
}
