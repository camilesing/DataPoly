// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

import java.util.List;

@Data
@Builder
@Schema(description = "驱动版本")
public class DatabaseTypeDriverResponse {

    @Schema(description = "驱动版本")
    private String driverVersion;

    @Schema(description = "驱动类名")
    private String driverClass;

    @Schema(description = "版本路径")
    private String driverPath;

    @Schema(description = "驱动JAR")
    private List<String> jarFiles;
}
