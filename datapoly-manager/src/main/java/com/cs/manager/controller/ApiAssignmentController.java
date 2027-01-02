// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.controller;

import com.cs.common.consts.Constants;
import com.cs.common.consts.PermissionAction;
import com.cs.common.consts.PermissionModule;
import com.cs.manager.security.RequirePermission;
import com.cs.common.dto.*;
import com.cs.common.enums.*;
import com.cs.core.dto.*;
import com.cs.core.service.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import com.cs.core.exec.debug.DebugSession;
import com.cs.core.exec.debug.DebugSessionRegistry;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;

@Tag(name = "API配置接口")
// Class-level @Validated keeps this controller behind the method-validation proxy, which is what enforces
// the parameter constraints below (e.g. @NotEmpty on the export body): it answers ConstraintViolationException,
// and ExceptionController maps that to an invalid argument. The annotation also switches Spring MVC's built-in
// method validation off for this class (HandlerMethod.MethodValidationInitializer#checkArguments returns false
// for a @Validated class); that built-in path raises HandlerMethodValidationException, and only for a controller
// without the annotation. Both paths end in a 400. The annotation stays so that the constraints do not depend
// on whether the built-in validation happens to trigger.
@Validated
@RestController
@RequestMapping(value = Constants.MANAGER_API_V1 + "/assignment")
public class ApiAssignmentController {

    @Resource
    private ApiAssignmentService apiAssignmentService;
    @Resource
    private ExportImportService exportImportService;

    @Operation(summary = "获取自动提示列表")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.R)
    @GetMapping(value = "/completions", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity completions() {
        return ResultEntity.success(apiAssignmentService.completions());
    }

    @Operation(summary = "脚本补全:白名单包的 public 类")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.R)
    @GetMapping(value = "/script/classes", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity scriptClasses(@RequestParam(value = "package", required = false) String packageName) {
        // the names the sandbox admits and nothing else: no script text travels
        return ResultEntity.success(com.cs.core.exec.engine.impl.ScriptClassCatalog.classesIn(packageName));
    }

    @Operation(summary = "脚本补全:一个类的 public 成员")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.R)
    @GetMapping(value = "/script/class", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity scriptClass(@RequestParam("name") String name) {
        return ResultEntity.success(com.cs.core.exec.engine.impl.ScriptClassCatalog.membersOf(name));
    }

    @Operation(summary = "响应属性命名策略")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.R)
    @GetMapping(value = "/response-naming-strategy", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity responseNamingStrategy() {
        return ResultEntity.success(
                Arrays.stream(NamingStrategyEnum.values())
                        .map(
                                e ->
                                        NameValueBaseResponse.builder()
                                                .key(e.name())
                                                .value(e.getDescription())
                                                .build()
                        ).collect(Collectors.toList())
        );
    }

    @Operation(summary = "响应数据类型格式")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.R)
    @GetMapping(value = "/response-type-format", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity responseTypeFormat() {
        return ResultEntity.success(
                Arrays.stream(DataTypeFormatEnum.values())
                        .map(
                                e ->
                                        NameValueRemarkResponse.builder()
                                                .key(e.name())
                                                .value(e.getDefault())
                                                .remark(e.getRemark())
                                                .build()
                        ).collect(Collectors.toList())
        );
    }

    @Operation(summary = "获取SQL中的入参列表")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.X)
    @PostMapping(value = "/parse", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity parse(@RequestParam("sql") String sql) {
        return ResultEntity.success(apiAssignmentService.parseSqlParams(sql));
    }

    @Operation(summary = "校验脚本(编译与沙箱检查,不执行)")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.X)
    @PostMapping(value = "/script/validate", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity validateScript(@RequestParam("script") String script) {
        return ResultEntity.success(apiAssignmentService.validateScript(script));
    }

    @Operation(summary = "调试API配置")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.X)
    @PostMapping(value = "/debug", produces = MediaType.APPLICATION_JSON_VALUE)
    public void debug(@Valid @RequestBody ApiDebugExecuteRequest request, HttpServletResponse response,
                      HttpServletRequest servletRequest) throws IOException {
        // the caller's name reaches the service: the debug session the request names is handed out to its owner only
        Object username = servletRequest.getAttribute("username");
        apiAssignmentService.debugExecute(request, response, null == username ? null : username.toString());
    }

    // ------------------------------------------------------------------ debug sessions (B2)

    @Operation(summary = "打开调试会话")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.X)
    @PostMapping(value = "/debug/session", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity openDebugSession(HttpServletRequest request) {
        Object username = request.getAttribute("username");
        DebugSession session = DebugSessionRegistry.getInstance().open(null == username ? null : username.toString());
        Map<String, Object> answer = new HashMap<>();
        answer.put("sessionId", session.getId());
        return ResultEntity.success(answer);
    }

    @Operation(summary = "读调试会话的事件(seq之后)")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.X)
    @GetMapping(value = "/debug/session/{id}/events", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity debugSessionEvents(@PathVariable("id") String id,
                                           @RequestParam(value = "seq", required = false, defaultValue = "0") long seq,
                                           @RequestParam(value = "limit", required = false, defaultValue = "500") int limit,
                                           HttpServletRequest request) {
        DebugSession session = own(id, request);
        Map<String, Object> answer = new HashMap<>();
        answer.put("sessionId", session.getId());
        answer.put("state", session.getState().name());
        answer.put("seq", session.lastSeq());
        answer.put("truncated", session.wasTruncated());
        answer.put("events", session.eventsAfter(seq, Math.max(1, Math.min(limit, DebugSession.MAX_EVENTS))));
        return ResultEntity.success(answer);
    }

    @Operation(summary = "停止调试会话的执行")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.X)
    @PostMapping(value = "/debug/session/{id}/stop", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity stopDebugSession(@PathVariable("id") String id, HttpServletRequest request) {
        DebugSession session = own(id, request);
        Map<String, Object> answer = new HashMap<>();
        answer.put("sessionId", session.getId());
        answer.put("stopping", session.stop());
        answer.put("state", session.getState().name());
        return ResultEntity.success(answer);
    }

    /** The session of the caller: not found, gone, or someone else's — all the same refusal. */
    private static DebugSession own(String id, HttpServletRequest request) {
        Object username = request.getAttribute("username");
        DebugSession session = DebugSessionRegistry.getInstance().get(id, null == username ? null : username.toString());
        if (null == session) {
            throw new com.cs.common.exception.CommonException(
                    com.cs.common.exception.ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.debug.session.not.found");
        }
        return session;
    }

    @Operation(summary = "添加API配置")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.C)
    @PostMapping(value = "/create", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity create(@Valid @RequestBody ApiAssignmentSaveRequest request) {
        Long id = apiAssignmentService.createAssignment(request);
        return ResultEntity.success(id);
    }

    @Operation(summary = "更新API配置")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.U)
    @PostMapping(value = "/update", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity update(@Valid @RequestBody ApiAssignmentSaveRequest request) {
        apiAssignmentService.updateAssignment(request);
        return ResultEntity.success();
    }

    @Operation(summary = "查看API配置")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.R)
    @GetMapping(value = "/detail/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity detail(@PathVariable("id") Long id) {
        return ResultEntity.success(apiAssignmentService.detailAssignment(id));
    }

    @Operation(summary = "删除API配置")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.D)
    @DeleteMapping(value = "/delete/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity delete(@PathVariable("id") Long id) {
        apiAssignmentService.deleteAssignment(id);
        return ResultEntity.success();
    }

    @Operation(summary = "查询API配置列表")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.R)
    @PostMapping(value = "/list", produces = MediaType.APPLICATION_JSON_VALUE)
    public PageResult<ApiAssignmentBaseResponse> listAll(@RequestBody AssignmentSearchRequest request) {
        return apiAssignmentService.listAll(request);
    }

    @Operation(summary = "脚本/SQL 内容检索")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.R)
    @PostMapping(value = "/search-content", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity searchContent(@Valid @RequestBody com.cs.core.dto.ApiContentSearchRequest request) {
        return ResultEntity.success(apiAssignmentService.searchContent(request));
    }

    @Operation(summary = "上线接口搜索")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.R)
    @PostMapping(value = "/search", produces = MediaType.APPLICATION_JSON_VALUE)
    public PageResult<ApiAssignmentBaseResponse> search(@RequestBody ApiOnlineSearchRequest request) {
        return apiAssignmentService.search(request);
    }

    @Operation(summary = "批量更新授权组")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.U)
    @PostMapping(value = "/group/{groupId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity updateGroup(@PathVariable("groupId") Long groupId, @RequestBody List<Long> ids) {
        apiAssignmentService.updateGroup(groupId, ids);
        return ResultEntity.success();
    }

    @Operation(summary = "发布版本")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.U)
    @PutMapping(value = "/publish", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity publish(@Valid @RequestBody AssignmentPublishRequest request) {
        apiAssignmentService.publish(request);
        return ResultEntity.success();
    }

    @Operation(summary = "上线")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.U)
    @PutMapping(value = "/deploy/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity deploy(@PathVariable("id") Long id,
                               @RequestParam(value = "commitId", required = false) Long commitId) {
        apiAssignmentService.deployAssignment(id, commitId);
        return ResultEntity.success();
    }

    @Operation(summary = "下线")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.U)
    @PutMapping(value = "/retire/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity retire(@PathVariable("id") Long id) {
        apiAssignmentService.retireAssignment(id);
        return ResultEntity.success();
    }

    @Operation(summary = "批量导出API配置")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.R)
    @PostMapping(value = "/export", produces = MediaType.APPLICATION_JSON_VALUE)
    public void exportAssignments(@Valid @NotEmpty @RequestBody List<Long> ids, HttpServletResponse response) {
        exportImportService.exportAssignments(ids, response);
    }

    @Operation(summary = "批量导入API配置")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.C)
    @PostMapping(value = "/import", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity<com.cs.core.dto.ExpImpReport> importAssignments(@RequestPart(value = "file") MultipartFile file,
                                                                        HttpServletRequest request) throws IOException {
        Object username = request.getAttribute("username");
        return ResultEntity.success(exportImportService.importAssignments(file, null == username ? null : username.toString()));
    }
}
