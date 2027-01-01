// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "脚本编译诊断：一条语法错误或沙箱拒绝")
public class ScriptDiagnostic {

    @Schema(description = "行号，从 1 起；出错位置未知时为 0")
    private int line;

    @Schema(description = "列号，从 1 起；出错位置未知时为 0")
    private int column;

    @Schema(description = "错误信息")
    private String message;

    @Schema(description = "是否为沙箱拒绝：脚本用到了白名单之外的类型、方法或属性")
    private boolean sandbox;
}
