// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "脚本可用的一个模块（预绑定变量）")
public class ScriptModuleDoc {

    @Schema(description = "模块名，即脚本里的变量名")
    private String name;

    @Schema(description = "方法列表")
    private List<ScriptMethodDoc> methods;
}
