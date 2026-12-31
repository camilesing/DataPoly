// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

@Data
@NoArgsConstructor
@Schema(description = "版本记录详情")
public class VersionDetailResponse extends VersionCommitResponse {

    @Schema(description = "版本详情")
    private ApiAssignmentDetailResponse detail;
}
