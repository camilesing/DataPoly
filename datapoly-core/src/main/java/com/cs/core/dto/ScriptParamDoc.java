// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "脚本模块方法的一个参数")
public class ScriptParamDoc {

    @Schema(description = "参数类型")
    private String type;

    @Schema(description = "参数名")
    private String name;

    @Schema(description = "参数说明")
    private String doc;
}
