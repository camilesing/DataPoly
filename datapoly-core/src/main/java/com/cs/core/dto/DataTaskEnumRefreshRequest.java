// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import com.cs.common.dto.ItemParam;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

import java.util.List;

/**
 * Fetches the candidate values of one enum-typed export parameter from the definition
 * currently being edited (the definition need not be saved yet: the create page can preview
 * values too).
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "导出参数枚举值刷新请求")
public class DataTaskEnumRefreshRequest {

    @Schema(description = "编辑中的导出配置ID；有值时刷新成功后立即落库（新建页为空，随保存落库）")
    private Long defId;

    @Schema(description = "数据源ID", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long datasourceId;

    @Schema(description = "定义SQL（编辑中的内容，用于解析默认表名）", requiredMode = Schema.RequiredMode.REQUIRED)
    private String sqlText;

    @Schema(description = "编辑中的入参声明（用于校验参数已勾选枚举）")
    private List<ItemParam> params;

    @Schema(description = "编辑中的枚举配置JSON")
    private String enumConfig;

    @Schema(description = "要刷新的参数名", requiredMode = Schema.RequiredMode.REQUIRED)
    private String paramName;
}