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
@Schema(description = "脚本模块的一个方法")
public class ScriptMethodDoc {

    @Schema(description = "方法名")
    private String name;

    @Schema(description = "说明")
    private String doc;

    @Schema(description = "返回类型（泛型原样）")
    private String returns;

    @Schema(description = "参数列表")
    private List<ScriptParamDoc> params;
}
