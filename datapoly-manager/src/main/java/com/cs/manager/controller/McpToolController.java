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
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

import jakarta.annotation.Resource;
import jakarta.validation.Valid;

/**
 * MCP tool management endpoints — thin delegations over {@link McpManageService}.
 *
 * <p>Registering a tool, or re-pointing an existing one at another API, is administrator-only
 * ({@code @RequireAdmin}, deliberately outside the permission matrix): from the moment a tool
 * exists EVERY data MCP token can run the API behind it through {@code /mcp}, bypassing the
 * gateway's client-group authorization and the API's {@code open} flag. A USER holding the
 * create/update cells of {@link PermissionModule#MCP_TOOL} could therefore expose any online API
 * to every token, so those two cells are not honoured here. Listing and deleting keep their cells.
 */
@Tag(name = "MCP工具管理接口")
@RestController
@RequestMapping(value = Constants.MANAGER_API_V1 + "/mcp/tool")
public class McpToolController {

    @Resource
    private McpManageService mcpManageService;

    /**
     * Registers an online API as a data MCP tool. ADMIN only — the tool is callable through
     * {@code /mcp} with any data token from here on, see the class comment.
     */
    @Operation(summary = "添加MCP工具")
    @RequireAdmin
    @PostMapping(value = "/create", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity create(@Valid @RequestBody McpToolSaveRequest request) {
        mcpManageService.createTool(request);
        return ResultEntity.success();
    }

    /**
     * Renames a tool or re-points it at another online API. ADMIN only like {@link #create}: an
     * edit can swap the API every data token reaches through the tool.
     */
    @Operation(summary = "更新MCP工具")
    @RequireAdmin
    @PostMapping(value = "/update", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity update(@Valid @RequestBody McpToolSaveRequest request) {
        mcpManageService.updateTool(request);
        return ResultEntity.success();
    }

    @Operation(summary = "删除MCP工具")
    @RequirePermission(module = PermissionModule.MCP_TOOL, action = PermissionAction.D)
    @DeleteMapping(value = "/delete/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity delete(@PathVariable("id") Long id) {
        mcpManageService.deleteTool(id);
        return ResultEntity.success();
    }

    @Operation(summary = "MCP工具列表")
    @RequirePermission(module = PermissionModule.MCP_TOOL, action = PermissionAction.R)
    @PostMapping(value = "/listAll", produces = MediaType.APPLICATION_JSON_VALUE)
    public PageResult<McpToolResponse> listAll(@RequestBody EntitySearchRequest request) {
        return mcpManageService.listToolAll(request);
    }
}
