// Copyright tang.  All rights reserved.
// Use of this source code is governed by a BSD-style license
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
