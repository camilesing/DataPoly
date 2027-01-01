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
@Schema(description = "脚本校验结果：编译与沙箱检查，不执行")
public class ScriptValidateResponse {

    @Schema(description = "脚本通过编译与沙箱检查")
    private boolean ok;

    @Schema(description = "诊断列表，通过时为空")
    private List<ScriptDiagnostic> diagnostics;
}
