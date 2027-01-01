// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import com.cs.common.enums.ExecuteEngineEnum;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

/** One place a content search found its keyword: the API, the engine and the first matching line. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "脚本/SQL 内容检索命中")
public class ApiContentSearchResponse {

    @Schema(description = "接口ID")
    private Long apiId;

    @Schema(description = "接口名称")
    private String name;

    @Schema(description = "接口路径")
    private String path;

    @Schema(description = "执行引擎")
    private ExecuteEngineEnum engine;

    @Schema(description = "是否已上线")
    private Boolean online;

    @Schema(description = "线上版本 commitId")
    private Long commitId;

    @Schema(description = "首处匹配所在行（从 1 起）")
    private int line;

    @Schema(description = "该行的前 80 个字符")
    private String snippet;
}
