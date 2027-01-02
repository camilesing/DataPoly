// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import com.cs.common.dto.ParamValue;
import com.cs.common.enums.*;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

import jakarta.validation.constraints.*;
import java.util.List;

@Data
@NoArgsConstructor
@Schema(description = "SQL调试执行")
public class ApiDebugExecuteRequest {

    @NotNull(message = "datasourceId不能为null")
    @Schema(description = "数据源的ID")
    private Long dataSourceId;

    @NotNull(message = "engine不能为null")
    @Schema(description = "执行引擎:SQL, SCRIPT")
    private ExecuteEngineEnum engine;

    @Schema(description = "数据类型转换格式")
    private List<DataTypeFormatMapValue> formatMap;

    @NotNull(message = "namingStrategy不能为null")
    @Schema(description = "属性命名策略")
    private NamingStrategyEnum namingStrategy;

    @NotEmpty(message = "contextList不能为空")
    @Schema(description = "SQL列表")
    private List<String> contextList;

    @Schema(description = "接口入参列表")
    private List<ParamValue> paramValues;

    @Schema(description = "是否允许${}替换（默认禁止）")
    private Boolean dollarAllowed;

    @Schema(description = "脚本超时秒数(SCRIPT引擎;null使用全局配置)")
    private Long scriptTimeoutSeconds;

    @Schema(description = "后置脚本(SQL/GRAPHQL引擎,可选):引擎拿到结果后运行,result 绑定引擎结果,非null返回值替换结果;调试与线上一致")
    private String postScript;

    @Schema(description = "调试会话ID(可选):传了则本次执行的语句轨迹与SQL/print事件进入该会话,由 GET /debug/session/{id}/events 轮询读取;不传则不建会话、不注入钩子,与现状一致")
    private String debugSessionId;
}
