// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.controller;

import com.cs.common.consts.Constants;
import com.cs.common.consts.PermissionAction;
import com.cs.common.consts.PermissionModule;
import com.cs.manager.security.RequirePermission;
import com.cs.common.dto.PageResult;
import com.cs.common.dto.ResultEntity;
import com.cs.core.datatask.DataTaskEnumConfig;
import com.cs.core.datatask.DataTaskService;
import com.cs.core.datatask.DataTaskSinkRegistry;
import com.cs.core.dto.*;
import com.cs.core.service.ApiAssignmentService;
import com.cs.manager.service.PermissionService;
import com.cs.persistence.util.PageUtils;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;

/**
 * Frontend surface for asynchronous data tasks: SQL-level task definitions with
 * input-parameter declarations, output reshaping (naming strategy / column aliases /
 * order / type formats), synchronous previews and job submission with status polling
 * for completion. Delivery targets themselves come from DataTaskSink extensions.
 */
@Tag(name = "数据任务接口")
@RestController
@RequestMapping(value = Constants.MANAGER_API_V1 + "/data-task")
public class DataTaskController {

    @Resource
    private DataTaskService dataTaskService;
    @Resource
    private ApiAssignmentService apiAssignmentService;
    @Resource
    private DataTaskSinkRegistry sinkRegistry;
    @Resource
    private PermissionService permissionService;

    @Operation(summary = "已注册的投递类型（sinkType 取值来源）")
    @RequirePermission(module = PermissionModule.DATA_TASK, action = PermissionAction.R)
    @GetMapping(value = "/sink-types", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity sinkTypes() {
        return ResultEntity.success(sinkRegistry.knownTypes().stream()
                .sorted()
                .collect(java.util.stream.Collectors.toList()));
    }

    @Operation(summary = "解析SQL中的入参列表")
    @RequirePermission(module = PermissionModule.DATA_TASK, action = PermissionAction.X)
    @PostMapping(value = "/parse", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity parse(@RequestParam("sql") String sql) {
        return ResultEntity.success(apiAssignmentService.parseSqlParams(sql));
    }

    @Operation(summary = "创建数据任务")
    @RequirePermission(module = PermissionModule.DATA_TASK, action = PermissionAction.C)
    @PostMapping(value = "/create", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity create(@RequestBody DataTaskSaveRequest request) {
        requireAdminToCarryEnum(request);
        return ResultEntity.success(dataTaskService.create(request));
    }

    @Operation(summary = "更新数据任务")
    @RequirePermission(module = PermissionModule.DATA_TASK, action = PermissionAction.U)
    @PostMapping(value = "/update", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity update(@RequestBody DataTaskSaveRequest request) {
        requireAdminToCarryEnum(request);
        dataTaskService.update(request);
        return ResultEntity.success();
    }

    /**
     * Enum content makes the manager read the business datasource — through the admin-only
     * refresh endpoint and, via {@code refresh_cron}, on the manager's own schedule — and the
     * values come back through {@code detail}. Saving it is therefore an ADMIN-only act, like
     * the refresh itself: the DATA_TASK C/U cells only cover definitions whose statements run
     * through the X-gated preview/submit, otherwise a USER holding C or U could have statements
     * executed against business datasources and read the results with R.
     */
    private void requireAdminToCarryEnum(DataTaskSaveRequest request) {
        if (DataTaskEnumConfig.carriesEnumContent(request.getParams(), request.getEnumConfig())) {
            permissionService.checkAdminCurrent();
        }
    }

    @Operation(summary = "查看数据任务")
    @RequirePermission(module = PermissionModule.DATA_TASK, action = PermissionAction.R)
    @GetMapping(value = "/detail/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity detail(@PathVariable("id") Long id) {
        return ResultEntity.success(dataTaskService.detail(id));
    }

    @Operation(summary = "删除数据任务")
    @RequirePermission(module = PermissionModule.DATA_TASK, action = PermissionAction.D)
    @DeleteMapping(value = "/delete/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity delete(@PathVariable("id") Long id) {
        dataTaskService.delete(id);
        return ResultEntity.success();
    }

    @Operation(summary = "查询数据任务列表")
    @RequirePermission(module = PermissionModule.DATA_TASK, action = PermissionAction.R)
    @PostMapping(value = "/list", produces = MediaType.APPLICATION_JSON_VALUE)
    public PageResult<DataTaskBaseResponse> list(@RequestBody DataTaskSearchRequest request) {
        if (null == request.getEnabled()) {
            // the window and the total come from the database: PageHelper limits the service's search
            // query, and the defaults/caps of a missing page or size are resolved by PageUtils
            return PageUtils.getPage(() -> dataTaskService.list(request), request.getPage(), request.getSize());
        }
        // the enabled flag is filtered in memory after that query, so it has to paginate after the filter
        return PageUtils.getPage(dataTaskService.list(request),
                null == request.getPage() ? 0 : request.getPage(),
                null == request.getSize() ? 0 : request.getSize());
    }

    @Operation(summary = "试运行（不产生执行记录，返回 shaping 后的行）")
    @RequirePermission(module = PermissionModule.DATA_TASK, action = PermissionAction.X)
    @PostMapping(value = "/preview", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity preview(@RequestBody DataTaskRunRequest request) {
        Map<String, Object> view = dataTaskService.preview(request);
        return ResultEntity.success(view);
    }

    @Operation(summary = "提交异步执行")
    @RequirePermission(module = PermissionModule.DATA_TASK, action = PermissionAction.X)
    @PostMapping(value = "/submit", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity submit(@RequestBody DataTaskRunRequest request, HttpServletRequest servletRequest) {
        Object username = servletRequest.getAttribute("username");
        Long jobId = dataTaskService.submit(request, null == username ? null : String.valueOf(username));
        return ResultEntity.success(jobId);
    }

    @Operation(summary = "执行记录详情（前端轮询此接口获取完成状态与产物地址）")
    @RequirePermission(module = PermissionModule.DATA_TASK, action = PermissionAction.R)
    @GetMapping(value = "/job/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity job(@PathVariable("id") Long id) {
        return ResultEntity.success(dataTaskService.jobView(id));
    }

    @Operation(summary = "执行记录搜索")
    @RequirePermission(module = PermissionModule.DATA_TASK, action = PermissionAction.R)
    @PostMapping(value = "/jobs/search", produces = MediaType.APPLICATION_JSON_VALUE)
    public PageResult<DataTaskJobView> jobs(@RequestBody DataTaskJobSearchRequest request) {
        // the window and the total come from the database: the service already returns the page
        return dataTaskService.jobViews(request);
    }

    @Operation(summary = "取消执行（排队中直接取消；运行中的为协作式取消）")
    @RequirePermission(module = PermissionModule.DATA_TASK, action = PermissionAction.X)
    @PostMapping(value = "/job/{id}/cancel", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity cancel(@PathVariable("id") Long id) {
        dataTaskService.cancel(id);
        return ResultEntity.success();
    }
}
