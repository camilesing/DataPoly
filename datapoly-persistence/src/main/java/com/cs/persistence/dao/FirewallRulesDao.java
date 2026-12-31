// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.dao;

import com.cs.common.enums.*;
import com.cs.persistence.entity.FirewallRulesEntity;
import com.cs.persistence.mapper.FirewallRulesMapper;
import org.springframework.stereotype.Repository;

import jakarta.annotation.Resource;

@Repository
public class FirewallRulesDao {

    private static final Long ID = 1L;

    @Resource
    private FirewallRulesMapper firewallRulesMapper;

    public FirewallRulesEntity getFirewallRules() {
        return firewallRulesMapper.selectById(ID);
    }

    public void turnOn() {
        firewallRulesMapper.updateStatus(ID, OnOffEnum.ON);
    }

    public void turnOff() {
        firewallRulesMapper.updateStatus(ID, OnOffEnum.OFF);
    }

    public void update(OnOffEnum status, WhiteBlackEnum mode, String addresses) {
        FirewallRulesEntity entity = FirewallRulesEntity.builder()
                .id(ID)
                .status(status)
                .mode(mode)
                .addresses(addresses)
                .build();
        int updated = firewallRulesMapper.updateById(entity);
        // A missing row answered "0 updated" without any error: the page reported a successful save while
        // the gateway kept evaluating "no row = deny all", with no way left to recover. The row is recreated
        // from the submitted values. The existence check keeps a row that merely stayed unchanged (some
        // drivers answer 0 there too) from being inserted twice. id is set explicitly, so IdType.AUTO
        // carries it in the INSERT instead of allocating a different id.
        if (0 == updated && null == firewallRulesMapper.selectById(ID)) {
            firewallRulesMapper.insert(entity);
        }
    }
}
