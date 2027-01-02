// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * One declared parameter of a shared script function (D2): the {@code parameters} JSON of
 * {@code DATAPOLY_SCRIPT_FUNCTION} is a list of these. {@code type} is a {@link com.cs.common.enums.ParamTypeEnum}
 * name — the same converter the API input parameters go through turns the caller's value into it; {@code name}
 * is what the body sees the value as. A required parameter the call leaves out is an argument error; an optional
 * one without a value falls back to {@code defaultValue}, converted the same way, or null.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FunctionParameter {

    private String name;
    private String type;
    private Boolean required;
    private String defaultValue;
    private String remark;

    public boolean isRequired() {
        return Boolean.TRUE.equals(required);
    }

    /** The parameter type as the enum, OBJECT when the declaration names nothing the enum knows (the value passes as it is). */
    public com.cs.common.enums.ParamTypeEnum type() {
        if (null == type) {
            return com.cs.common.enums.ParamTypeEnum.OBJECT;
        }
        try {
            return com.cs.common.enums.ParamTypeEnum.valueOf(type.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return com.cs.common.enums.ParamTypeEnum.OBJECT;
        }
    }
}
