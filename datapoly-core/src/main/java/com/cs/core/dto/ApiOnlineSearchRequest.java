// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

import java.util.List;

@Data
@NoArgsConstructor
@Schema(description = "接口搜索")
public class ApiOnlineSearchRequest extends EntitySearchRequest {

    @Schema(description = "模块ID")
    private List<Long> moduleIds;
}
