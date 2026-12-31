// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.controller;

import com.cs.common.consts.Constants;
import com.cs.common.consts.PermissionAction;
import com.cs.common.consts.PermissionModule;
import com.cs.manager.security.RequirePermission;
import com.cs.common.dto.ResultEntity;
import com.cs.core.dto.*;
import com.cs.core.executor.UnifyAlarmOpsService;
import com.cs.manager.service.PermissionService;
import com.cs.persistence.entity.UnifyAlarmEntity;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import java.util.List;

@Tag(name = "告警配置接口")
@RestController
@RequestMapping(value = Constants.MANAGER_API_V1 + "/alarm")
public class UnifyAlarmController {

    @Resource
    private UnifyAlarmOpsService unifyAlarmOpsService;

    @Resource
    private PermissionService permissionService;

    /**
     * The webhook address carries its credential in the query string. An administrator gets it in full
     * (the page offers the edit form); an ordinary account that may read the alarm page gets the address
     * with the query cut — reading a configuration must not hand out the means to post to that group.
     * The matrix cell stays R on purpose: the page itself is still readable.
     */
    @RequirePermission(module = PermissionModule.ALARM, action = PermissionAction.R)
    @GetMapping(value = "/detail", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity<UnifyAlarmEntity> getUnifyAlarmConfig() {
        boolean admin = permissionService.isAdmin(SecurityContextHolder.getContext().getAuthentication());
        return ResultEntity.success(unifyAlarmOpsService.getUnifyAlarmConfig(!admin));
    }

    @RequirePermission(module = PermissionModule.ALARM, action = PermissionAction.R)
    @GetMapping(value = "/example", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity<List<NameValueBaseResponse>> getExampleDataModel() {
        return ResultEntity.success(unifyAlarmOpsService.getExampleDataModel());
    }

    @RequirePermission(module = PermissionModule.ALARM, action = PermissionAction.X)
    @PostMapping(value = "/test", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity testUnifyAlarmConfig(@Valid @RequestBody TestAlarmConfigRequest request) {
        unifyAlarmOpsService.testUnifyAlarmConfig(request);
        return ResultEntity.success();
    }

    @RequirePermission(module = PermissionModule.ALARM, action = PermissionAction.U)
    @PostMapping(value = "/save", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity saveUnifyAlarmConfig(@Valid @RequestBody UpdateAlarmConfigRequest request) {
        unifyAlarmOpsService.updateUnifyAlarmConfig(request);
        return ResultEntity.success();
    }
}
