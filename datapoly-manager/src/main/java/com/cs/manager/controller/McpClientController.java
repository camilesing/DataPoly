// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.controller;

import com.cs.common.consts.Constants;
import com.cs.common.consts.PermissionAction;
import com.cs.common.consts.PermissionModule;
import com.cs.manager.security.RequireAdmin;
import com.cs.manager.security.RequirePermission;
import com.cs.common.dto.*;
import com.cs.core.dto.*;
import com.cs.manager.service.McpManageService;
import com.cs.manager.service.PermissionService;
import com.cs.persistence.entity.McpClientEntity;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;

@Tag(name = "MCP令牌管理接口")
@Validated
@RestController
@RequestMapping(value = Constants.MANAGER_API_V1 + "/mcp/client")
public class McpClientController {

    @Resource
    private McpManageService mcpManageService;

    @Resource
    private PermissionService permissionService;

    @Operation(summary = "获取MCP服务地址")
    @RequirePermission(module = PermissionModule.MCP_CLIENT, action = PermissionAction.R)
    @GetMapping(value = "/endpoint", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity<McpServerAddrResponse> getMcpServerEndpoint() {
        return ResultEntity.success(mcpManageService.getMcpServerEndpoint());
    }

    @Operation(summary = "添加令牌")
    @RequirePermission(module = PermissionModule.MCP_CLIENT, action = PermissionAction.C)
    @PostMapping(value = "/create", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity create(@Valid @NotBlank(message = "name不能为空") @RequestParam("name") String name,
                               @RequestParam(value = "manage", required = false, defaultValue = "false") boolean manage) {
        requireAdminToGrantManage(manage);
        mcpManageService.createClient(name, manage);
        return ResultEntity.success();
    }

    @Operation(summary = "更新令牌")
    @RequirePermission(module = PermissionModule.MCP_CLIENT, action = PermissionAction.U)
    @PostMapping(value = "/update/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity update(@PathVariable("id") Long id,
                               @Valid @NotBlank(message = "name不能为空") @RequestParam("name") String name,
                               @RequestParam(value = "manage", required = false) Boolean manage) {
        requireAdminToGrantManage(Boolean.TRUE.equals(manage));
        mcpManageService.updateClient(id, name, manage);
        return ResultEntity.success();
    }

    /**
     * A manage token is admin-equivalent (it reaches /mcp/admin, plaintext secrets included), so
     * handing it out is an ADMIN-only act: the MCP_CLIENT matrix cell covers ordinary data tokens
     * only, otherwise a USER holding that cell could promote itself through a token.
     */
    private void requireAdminToGrantManage(boolean manage) {
        if (manage) {
            permissionService.checkAdminCurrent();
        }
    }

    @Operation(summary = "删除令牌")
    @RequirePermission(module = PermissionModule.MCP_CLIENT, action = PermissionAction.D)
    @DeleteMapping(value = "/delete/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity delete(@PathVariable("id") Long id) {
        mcpManageService.deleteClient(id);
        return ResultEntity.success();
    }

    @Operation(summary = "令牌列表")
    @RequirePermission(module = PermissionModule.MCP_CLIENT, action = PermissionAction.R)
    @PostMapping(value = "/listAll", produces = MediaType.APPLICATION_JSON_VALUE)
    public PageResult<McpClientEntity> listAll(@RequestBody EntitySearchRequest request) {
        return mcpManageService.listClientAll(request);
    }

    @Operation(summary = "获取令牌明文（唯一出口，需已认证会话）")
    @RequireAdmin
    @GetMapping(value = "/token/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity<String> getToken(@PathVariable("id") Long id) {
        return ResultEntity.success(mcpManageService.getClientToken(id));
    }
}
