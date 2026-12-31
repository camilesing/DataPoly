// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.controller;

import com.cs.common.consts.Constants;
import com.cs.common.consts.PermissionAction;
import com.cs.common.consts.PermissionModule;
import com.cs.manager.security.RequirePermission;
import com.cs.common.dto.ResultEntity;
import com.cs.core.service.SystemParamService;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

import jakarta.annotation.Resource;

@Tag(name = "参数管理接口")
@RestController
@RequestMapping(value = Constants.MANAGER_API_V1 + "/param")
public class SystemParamController {

    @Resource
    private SystemParamService systemParamService;

    @RequirePermission(module = PermissionModule.SYSTEM_PARAM, action = PermissionAction.R)
    @GetMapping(value = "/value/query", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity getByParamKey(@RequestParam("key") String key) {
        return ResultEntity.success(systemParamService.getByParamKey(key));
    }

    @RequirePermission(module = PermissionModule.SYSTEM_PARAM, action = PermissionAction.U)
    @PostMapping(value = "/value/update", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity updateByParamKey(@RequestParam("key") String key,
                                         @RequestParam("value") String value) {
        systemParamService.updateByParamKey(key, value);
        return ResultEntity.success();
    }
}
