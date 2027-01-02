// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.controller;

import com.cs.core.dto.EntitySearchRequest;
import com.cs.common.dto.PageResult;
import com.cs.common.dto.ResultEntity;
import com.cs.core.dto.ScriptTemplateSaveRequest;
import com.cs.core.service.ScriptTemplateService;
import com.cs.persistence.entity.ScriptTemplateEntity;
import com.cs.common.consts.PermissionAction;
import com.cs.common.consts.PermissionModule;
import com.cs.manager.security.RequirePermission;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * The script templates (round 3, D1, decision ⑦ A): the SCRIPT_FUNCTION matrix governs them — a template is a
 * shared script asset the way a function is. Reading and starting an API from one is R, creating C, changing U,
 * deleting D; nothing administrator-only.
 */
@org.springframework.web.bind.annotation.RequestMapping("/api/v1/script-template")
@io.swagger.v3.oas.annotations.tags.Tag(name = "脚本模板")
@org.springframework.validation.annotation.Validated
@lombok.extern.slf4j.Slf4j
@RestController
public class ScriptTemplateController {

    @Resource
    private ScriptTemplateService scriptTemplateService;

    @io.swagger.v3.oas.annotations.Operation(summary = "脚本模板列表(分页,按名称/引擎筛选)")
    @RequirePermission(module = PermissionModule.SCRIPT_FUNCTION, action = PermissionAction.R)
    @PostMapping(value = "/list", produces = MediaType.APPLICATION_JSON_VALUE)
    public PageResult<ScriptTemplateEntity> list(@RequestBody EntitySearchRequest request,
                                                 @RequestParam(value = "engine", required = false) String engine) {
        return scriptTemplateService.list(request, engine);
    }

    @io.swagger.v3.oas.annotations.Operation(summary = "启用的模板(「从模板开始」/编辑器填充用,可按引擎)")
    @RequirePermission(module = PermissionModule.SCRIPT_FUNCTION, action = PermissionAction.R)
    @GetMapping(value = "/enabled", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity<List<ScriptTemplateEntity>> enabled(@RequestParam(value = "engine", required = false) String engine) {
        return ResultEntity.success(scriptTemplateService.listEnabled(engine));
    }

    @io.swagger.v3.oas.annotations.Operation(summary = "脚本模板详情(含主体/入参/后置脚本)")
    @RequirePermission(module = PermissionModule.SCRIPT_FUNCTION, action = PermissionAction.R)
    @GetMapping(value = "/detail/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity<ScriptTemplateEntity> detail(@PathVariable("id") Long id) {
        return ResultEntity.success(scriptTemplateService.detail(id));
    }

    @io.swagger.v3.oas.annotations.Operation(summary = "新建脚本模板(SCRIPT 引擎的主体经沙箱编译校验)")
    @RequirePermission(module = PermissionModule.SCRIPT_FUNCTION, action = PermissionAction.C)
    @PostMapping(value = "/create", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity create(@Valid @RequestBody ScriptTemplateSaveRequest request, HttpServletRequest servletRequest) {
        return ResultEntity.success(scriptTemplateService.create(request, caller(servletRequest)));
    }

    @io.swagger.v3.oas.annotations.Operation(summary = "更新脚本模板(内置模板不可改)")
    @RequirePermission(module = PermissionModule.SCRIPT_FUNCTION, action = PermissionAction.U)
    @PostMapping(value = "/update", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity update(@Valid @RequestBody ScriptTemplateSaveRequest request, HttpServletRequest servletRequest) {
        scriptTemplateService.update(request, caller(servletRequest));
        return ResultEntity.success();
    }

    @io.swagger.v3.oas.annotations.Operation(summary = "删除脚本模板(内置模板不可删)")
    @RequirePermission(module = PermissionModule.SCRIPT_FUNCTION, action = PermissionAction.D)
    @org.springframework.web.bind.annotation.DeleteMapping(value = "/delete/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity delete(@PathVariable("id") Long id) {
        scriptTemplateService.delete(id);
        return ResultEntity.success();
    }

    private static String caller(HttpServletRequest request) {
        Object username = request.getAttribute("username");
        return null == username ? null : username.toString();
    }
}
