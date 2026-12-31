// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import com.cs.common.enums.DataTaskStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

@Data
@NoArgsConstructor
@Schema(description = "数据任务执行记录搜索")
public class DataTaskJobSearchRequest extends EntitySearchRequest {

    @Schema(description = "任务定义ID")
    private Long defId;

    @Schema(description = "执行状态")
    private DataTaskStatus status;
}
