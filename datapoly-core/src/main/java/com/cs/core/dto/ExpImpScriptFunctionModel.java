// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import com.cs.core.exec.module.FunctionParameter;
import lombok.Data;

import java.util.List;

/** A shared script function as it travels in an API export file (round 3, C1): what the function page saves. */
@Data
public class ExpImpScriptFunctionModel {

    private String name;

    private String description;

    private String returnType;

    private List<FunctionParameter> parameters;

    private String script;

    private Boolean enabled;
}
