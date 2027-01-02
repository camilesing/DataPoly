// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

/** One API whose script calls a shared function ({@code fn.<name>(}): the text match the usage listing is built of. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "引用共享函数的接口")
public class ScriptFunctionUsageResponse {

    private Long apiId;
    private String name;
    private String path;
    private String engine;
    /** The first line of the API's script holding the call, 1-based. */
    private int line;
    /** The first 80 characters of that line. */
    private String snippet;
}
