// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Data
@NoArgsConstructor
@Schema(description = "版本发布请求")
public class AssignmentPublishRequest {

    @NotNull(message = "id不能为null")
    @Schema(description = "接口ID")
    private Long id;

    @Size(max = 256, message = "description长度不能超过256")
    @Schema(description = "版本描述", maxLength = 256)
    private String description;
}
