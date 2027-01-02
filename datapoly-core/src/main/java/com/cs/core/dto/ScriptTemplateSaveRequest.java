// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import com.cs.common.dto.ItemParam;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/** What the template editor saves (round 3, D1); also the shape of one entry of {@code script-templates.json}. */
@Data
@Schema(description = "脚本模板")
public class ScriptTemplateSaveRequest {

    @Schema(description = "模板ID(更新时)")
    private Long id;

    @Schema(description = "模板名(唯一,<=64)")
    private String name;

    @Schema(description = "说明")
    private String description;

    @Schema(description = "引擎: SQL, SCRIPT, GRAPHQL")
    private String engine;

    @Schema(description = "主体: SQL / SDL / Groovy 体")
    private String script;

    @Schema(description = "入参声明")
    private List<ItemParam> params;

    @Schema(description = "后置脚本(SQL / GRAPHQL)")
    private String postScript;

    @Schema(description = "是否启用(启用的才进「从模板开始」)")
    private Boolean enabled;
}
