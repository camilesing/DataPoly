// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

import java.io.Serializable;

@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
@Schema(description = "API的ID及版本号")
public class ApiIdVersion implements Serializable {

    @Schema(description = "API的ID")
    private Long apiId;

    @Schema(description = "commitId")
    private Long commitId;

    @Schema(description = "版本号")
    private Integer version;
}
