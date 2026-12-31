// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

@Data
@NoArgsConstructor
@Schema(description = "数据任务列表搜索")
public class DataTaskSearchRequest extends EntitySearchRequest {

    @Schema(description = "启用状态过滤（null 表示不过滤）")
    private Boolean enabled;
}
