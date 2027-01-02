// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

import java.util.List;

/**
 * One shared script function as the completion catalog carries it (D5): {@code fn.} proposes these. The editor
 * builds the signature from the parameters ({@code fn.double(LONG n) -> Integer}) and, with the read cell of
 * SCRIPT_FUNCTION (the USER's default), links to the function's page by {@link #id}.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "补全目录里的一个共享函数")
public class ScriptFunctionDoc {

    private Long id;

    private String name;

    private String description;

    /** Documentation only. */
    private String returns;

    private List<com.cs.core.exec.module.FunctionParameter> parameters;
}
