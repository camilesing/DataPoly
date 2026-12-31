// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

import jakarta.validation.constraints.*;

@Data
@NoArgsConstructor
@Schema(description = "MCP工具配置")
public class McpToolSaveRequest {

    @Schema(description = "ID编号(保存接口使用)")
    private Long id;

    @NotNull(message = "apiId不能为null")
    @Schema(description = "API的ID")
    private Long apiId;

    @NotBlank(message = "name不能为空")
    @Size(max = 256, message = "name长度不能超过256")
    @Schema(description = "工具名称", maxLength = 256)
    private String name;

    @NotBlank(message = "description不能为空")
    @Size(max = 1024, message = "description长度不能超过1024")
    @Schema(description = "工具描述", maxLength = 1024)
    private String description;
}
