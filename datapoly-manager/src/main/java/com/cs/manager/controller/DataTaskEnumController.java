// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.controller;

import com.cs.common.consts.Constants;
import com.cs.common.dto.ResultEntity;
import com.cs.core.datatask.DataTaskEnumService;
import com.cs.core.dto.DataTaskEnumRefreshRequest;
import com.cs.manager.security.RequireAdmin;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

import jakarta.annotation.Resource;

/**
 * Enum-value acquisition for export parameters. A refresh runs a statement against a business
 * datasource, so the endpoint is {@code @RequireAdmin} — kept outside the permission matrix on
 * purpose, so only an administrator can trigger that source read.
 */
@Tag(name = "导出参数枚举接口")
@RestController
@RequestMapping(Constants.MANAGER_API_V1 + "/data-task/enum")
public class DataTaskEnumController {

    @Resource
    private DataTaskEnumService dataTaskEnumService;

    @Operation(summary = "刷新一个枚举参数的候选值（同数据源+表每分钟一次；编辑页可先预览后保存）")
    @RequireAdmin
    @PostMapping(value = "/refresh", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity refresh(@RequestBody DataTaskEnumRefreshRequest request) {
        return ResultEntity.success(dataTaskEnumService.refresh(request));
    }
}