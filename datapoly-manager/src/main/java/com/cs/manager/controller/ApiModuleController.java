// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.controller;

import com.cs.common.consts.Constants;
import com.cs.common.consts.PermissionAction;
import com.cs.common.consts.PermissionModule;
import com.cs.manager.security.RequirePermission;
import com.cs.common.dto.*;
import com.cs.core.dto.EntitySearchRequest;
import com.cs.core.service.ApiModuleService;
import com.cs.persistence.entity.ApiModuleEntity;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;

@Tag(name = "模块管理接口")
@Validated
@RestController
@RequestMapping(value = Constants.MANAGER_API_V1 + "/module")
public class ApiModuleController {

    @Resource
    private ApiModuleService apiModuleService;

    @Operation(summary = "添加模块")
    @RequirePermission(module = PermissionModule.API_MODULE, action = PermissionAction.C)
    @PostMapping(value = "/create", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity create(@Valid @NotBlank(message = "name不能为空") @RequestParam("name") String name) {
        apiModuleService.createModule(name);
        return ResultEntity.success();
    }

    @Operation(summary = "更新模块")
    @RequirePermission(module = PermissionModule.API_MODULE, action = PermissionAction.U)
    @PostMapping(value = "/update/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity update(@PathVariable("id") Long id,
                               @Valid @NotBlank(message = "name不能为空") @RequestParam("name") String name) {
        apiModuleService.updateModule(id, name);
        return ResultEntity.success();
    }

    @Operation(summary = "删除模块")
    @RequirePermission(module = PermissionModule.API_MODULE, action = PermissionAction.D)
    @DeleteMapping(value = "/delete/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity delete(@PathVariable("id") Long id) {
        apiModuleService.deleteModule(id);
        return ResultEntity.success();
    }

    @Operation(summary = "模块列表")
    @RequirePermission(module = PermissionModule.API_MODULE, action = PermissionAction.R)
    @PostMapping(value = "/listAll", produces = MediaType.APPLICATION_JSON_VALUE)
    public PageResult<ApiModuleEntity> listAll(@RequestBody EntitySearchRequest request) {
        return apiModuleService.listAll(request);
    }

    @Operation(summary = "模块接口树")
    @RequirePermission(module = PermissionModule.API_MODULE, action = PermissionAction.R)
    @GetMapping(value = "/moduleTree/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity moduleTree(@PathVariable("id") Long groupId) {
        return ResultEntity.success(apiModuleService.moduleTree(groupId));
    }
}
