// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.controller;

import com.cs.common.consts.Constants;
import com.cs.common.consts.PermissionAction;
import com.cs.common.consts.PermissionModule;
import com.cs.common.dto.PageResult;
import com.cs.common.dto.ResultEntity;
import com.cs.core.dto.EntitySearchRequest;
import com.cs.core.dto.ScriptFunctionResponse;
import com.cs.core.dto.ScriptFunctionSaveRequest;
import com.cs.core.dto.ScriptFunctionUsageResponse;
import com.cs.core.service.ScriptFunctionService;
import com.cs.manager.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * The shared script functions (D3, decision ⑩ B): every endpoint sits in the permission matrix under
 * {@link PermissionModule#SCRIPT_FUNCTION}. Listing, the detail and the usage listing are R — a USER has the
 * read-only default, so {@code fn.} completion and the usage check are everyone's; creating, updating and
 * deleting need the matrix to grant C/U/D. Nothing here is administrator-only on purpose: a function is a
 * script an API's script calls, and an API's script is already the API module's to edit.
 */
@Tag(name = "脚本函数管理接口")
@RestController
@RequestMapping(value = Constants.MANAGER_API_V1 + "/script-function")
public class ScriptFunctionController {

    @Resource
    private ScriptFunctionService scriptFunctionService;

    @Operation(summary = "脚本函数列表")
    @RequirePermission(module = PermissionModule.SCRIPT_FUNCTION, action = PermissionAction.R)
    @PostMapping(value = "/list", produces = MediaType.APPLICATION_JSON_VALUE)
    public PageResult<ScriptFunctionResponse> list(@RequestBody EntitySearchRequest request) {
        return scriptFunctionService.list(request);
    }

    @Operation(summary = "脚本函数详情")
    @RequirePermission(module = PermissionModule.SCRIPT_FUNCTION, action = PermissionAction.R)
    @GetMapping(value = "/detail/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity detail(@PathVariable("id") Long id) {
        return ResultEntity.success(scriptFunctionService.detail(id));
    }

    @Operation(summary = "引用该函数的接口")
    @RequirePermission(module = PermissionModule.SCRIPT_FUNCTION, action = PermissionAction.R)
    @GetMapping(value = "/{id}/usages", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity usages(@PathVariable("id") Long id) {
        return ResultEntity.success(scriptFunctionService.usages(id));
    }

    @Operation(summary = "校验函数体(编译与沙箱检查,不执行)")
    @RequirePermission(module = PermissionModule.SCRIPT_FUNCTION, action = PermissionAction.R)
    @PostMapping(value = "/validate", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity validate(@RequestParam("script") String script) {
        // the same check as POST /assignment/script/validate, under this module's R for the function editor's lint
        return ResultEntity.success(scriptFunctionService.validateScript(script));
    }

    @Operation(summary = "添加脚本函数")
    @RequirePermission(module = PermissionModule.SCRIPT_FUNCTION, action = PermissionAction.C)
    @PostMapping(value = "/create", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity create(@Valid @RequestBody ScriptFunctionSaveRequest request, HttpServletRequest servletRequest) {
        return ResultEntity.success(scriptFunctionService.create(request, caller(servletRequest)));
    }

    @Operation(summary = "更新脚本函数(不可改名)")
    @RequirePermission(module = PermissionModule.SCRIPT_FUNCTION, action = PermissionAction.U)
    @PostMapping(value = "/update", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity update(@Valid @RequestBody ScriptFunctionSaveRequest request, HttpServletRequest servletRequest) {
        scriptFunctionService.update(request, caller(servletRequest));
        return ResultEntity.success();
    }

    @Operation(summary = "删除脚本函数")
    @RequirePermission(module = PermissionModule.SCRIPT_FUNCTION, action = PermissionAction.D)
    @DeleteMapping(value = "/delete/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity delete(@PathVariable("id") Long id) {
        scriptFunctionService.delete(id);
        return ResultEntity.success();
    }

    /** The caller's name for the audit columns; the token filter publishes it as a request attribute. */
    private static String caller(HttpServletRequest request) {
        Object username = request.getAttribute("username");
        return null == username ? null : username.toString();
    }

    /** The usages of a function as the editor's dialog lists them; kept for a test's typed read. */
    static List<ScriptFunctionUsageResponse> usagesOf(ScriptFunctionService service, Long id) {
        return service.usages(id);
    }
}
