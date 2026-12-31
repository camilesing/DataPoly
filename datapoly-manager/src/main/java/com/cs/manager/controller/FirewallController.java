// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.controller;

import com.cs.common.consts.Constants;
import com.cs.common.consts.PermissionAction;
import com.cs.common.consts.PermissionModule;
import com.cs.manager.security.RequirePermission;
import com.cs.common.dto.ResultEntity;
import com.cs.core.dto.UpdateFirewallRulesRequest;
import com.cs.core.gateway.FirewallFilterService;
import com.cs.persistence.entity.FirewallRulesEntity;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

import jakarta.annotation.Resource;
import jakarta.validation.Valid;

@Tag(name = "防火墙管理接口")
@RestController
@RequestMapping(value = Constants.MANAGER_API_V1 + "/firewall")
public class FirewallController {

    @Resource
    private FirewallFilterService firewallFilterService;

    @RequirePermission(module = PermissionModule.FIREWALL, action = PermissionAction.R)
    @GetMapping(value = "/detail", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity<FirewallRulesEntity> queryFirewallRules() {
        return ResultEntity.success(firewallFilterService.getFirewallRules());
    }

    @RequirePermission(module = PermissionModule.FIREWALL, action = PermissionAction.U)
    @PostMapping(value = "/save", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity saveFirewallRules(@Valid @RequestBody UpdateFirewallRulesRequest request) {
        firewallFilterService.updateFirewallRules(request);
        return ResultEntity.success();
    }

}
