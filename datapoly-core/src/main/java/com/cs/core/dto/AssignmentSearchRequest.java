// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

@Data
@NoArgsConstructor
@Schema(description = "列表搜索")
public class AssignmentSearchRequest extends EntitySearchRequest {

    @Schema(description = "是否上线: true=仅已上线, false=仅开发中, 不传=全部")
    private Boolean online;

    @Schema(description = "分组ID")
    private Long groupId;

    @Schema(description = "模块ID")
    private Long moduleId;

    @Schema(description = "是否公开")
    private Boolean open;

    @Schema(description = "是否允许 ${} 替换: true=仅开启, false=仅关闭, 不传=全部")
    private Boolean dollarAllowed;
}
