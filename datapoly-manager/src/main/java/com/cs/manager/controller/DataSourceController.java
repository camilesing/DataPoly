// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.controller;

import com.cs.common.consts.Constants;
import com.cs.common.consts.PermissionAction;
import com.cs.common.consts.PermissionModule;
import com.cs.common.dto.*;
import com.cs.common.enums.ProductTypeEnum;
import com.cs.core.driver.DriverLoadService;
import com.cs.core.dto.*;
import com.cs.core.service.DataSourceService;
import com.cs.manager.security.RequirePermission;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

import jakarta.annotation.Resource;
import jakarta.validation.Valid;

@Tag(name = "数据源管理接口")
@RestController
@RequestMapping(value = Constants.MANAGER_API_V1 + "/datasource")
public class DataSourceController {

    @Resource
    private DataSourceService datasourceService;
    @Resource
    private DriverLoadService driverLoadService;

    @Operation(summary = "数据库类型")
    @RequirePermission(module = PermissionModule.DATASOURCE, action = PermissionAction.R)
    @GetMapping(value = "/types", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity getTypes() {
        return ResultEntity.success(datasourceService.getTypes());
    }

    @Operation(summary = "数据库驱动")
    @RequirePermission(module = PermissionModule.DATASOURCE, action = PermissionAction.R)
    @GetMapping(value = "/{type}/drivers", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity getDrivers(@PathVariable("type") ProductTypeEnum type) {
        return ResultEntity.success(driverLoadService.getDrivers(type));
    }

    @Operation(summary = "连接预测试")
    @RequirePermission(module = PermissionModule.DATASOURCE, action = PermissionAction.X)
    @PostMapping(value = "/preTest", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity preTest(@Valid @RequestBody DataSourceBaseRequest request) {
        datasourceService.preTest(request);
        return ResultEntity.success();
    }

    @Operation(summary = "数据源列表")
    @RequirePermission(module = PermissionModule.DATASOURCE, action = PermissionAction.R)
    @PostMapping(value = "/list", produces = MediaType.APPLICATION_JSON_VALUE)
    public PageResult<DatasourceDetailResponse> getConnections(@RequestBody EntitySearchRequest request) {
        return datasourceService.searchList(request);
    }

    @Operation(summary = "数据源详情")
    @RequirePermission(module = PermissionModule.DATASOURCE, action = PermissionAction.R)
    @GetMapping(value = "/get/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity getDetail(@PathVariable("id") Long id) {
        return ResultEntity.success(datasourceService.getDetailById(id));
    }

    @Operation(summary = "数据源测试连接")
    @RequirePermission(module = PermissionModule.DATASOURCE, action = PermissionAction.X)
    @GetMapping(value = "/test/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity test(@PathVariable("id") Long id) {
        datasourceService.testDataSource(id);
        return ResultEntity.success();
    }

    @Operation(summary = "添加数据源")
    @RequirePermission(module = PermissionModule.DATASOURCE, action = PermissionAction.C)
    @PostMapping(value = "/create", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity create(@Valid @RequestBody DataSourceSaveRequest request) {
        datasourceService.createDataSource(request);
        return ResultEntity.success();
    }

    @Operation(summary = "修改数据源")
    @RequirePermission(module = PermissionModule.DATASOURCE, action = PermissionAction.U)
    @PostMapping(value = "/update", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity update(@Valid @RequestBody DataSourceSaveRequest request) {
        datasourceService.updateDataSource(request);
        return ResultEntity.success();
    }

    @Operation(summary = "删除数据源")
    @RequirePermission(module = PermissionModule.DATASOURCE, action = PermissionAction.D)
    @DeleteMapping(value = "/delete/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity delete(@PathVariable("id") Long id) {
        datasourceService.deleteDataSource(id);
        return ResultEntity.success();
    }

    @Operation(summary = "数据源名称列表")
    @RequirePermission(module = PermissionModule.DATASOURCE, action = PermissionAction.R)
    @GetMapping(value = "/list/name", produces = MediaType.APPLICATION_JSON_VALUE)
    public PageResult<EntityIdNameResponse> getNameList(
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "size", required = false) Integer size) {
        return datasourceService.getDataSourceNames(page, size);
    }

    @Operation(summary = "查询数据源的Schema列表")
    @RequirePermission(module = PermissionModule.DATASOURCE, action = PermissionAction.R)
    @GetMapping(value = "/schemas/get/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity getSchemas(@PathVariable("id") Long id) {
        return ResultEntity.success(datasourceService.getDatasourceSchemas(id));
    }

    @Operation(summary = "查询数据源在指定Schema下的所有物理表列表")
    @RequirePermission(module = PermissionModule.DATASOURCE, action = PermissionAction.R)
    @GetMapping(value = "/tables/get/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity getSchemaTables(@PathVariable("id") Long id,
                                        @RequestParam("schema") String schema) {
        return ResultEntity.success(datasourceService.getSchemaTables(id, schema));
    }

    @Operation(summary = "查询数据源在指定Schema下的所有视图表列表")
    @RequirePermission(module = PermissionModule.DATASOURCE, action = PermissionAction.R)
    @GetMapping(value = "/views/get/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity getSchemaViews(@PathVariable("id") Long id,
                                       @RequestParam("schema") String schema) {
        return ResultEntity.success(datasourceService.getSchemaViews(id, schema));
    }

    @Operation(summary = "查询数据源指定表的列信息")
    @RequirePermission(module = PermissionModule.DATASOURCE, action = PermissionAction.R)
    @GetMapping(value = "/columns/get/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity getTableColumns(@PathVariable("id") Long id,
                                        @RequestParam("schema") String schema, @RequestParam("table") String table) {
        return ResultEntity.success(datasourceService.getTableColumns(id, schema, table));
    }

}
