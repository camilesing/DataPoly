// Use of this source code is governed by a BSD-style license
package com.cs.core.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "导出参数枚举值刷新结果")
public class DataTaskEnumRefreshResponse {

    @Schema(description = "参数名")
    private String paramName;

    @Schema(description = "获取到的枚举值（最多32个，按来源顺序）")
    private List<String> values;

    @Schema(description = "实际执行的语句；非 SQL provider 可能为空")
    private String executedSql;
}