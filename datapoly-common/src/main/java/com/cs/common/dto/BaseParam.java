// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.dto;

import com.cs.common.enums.*;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

import java.io.Serializable;

@Data
@AllArgsConstructor
@NoArgsConstructor
public class BaseParam implements Serializable {

    @Schema(description = "ID(前端生成并使用)")
    private String id;

    @Schema(description = "参数名")
    private String name;

    @Schema(description = "参数类型")
    private ParamTypeEnum type;

    @Schema(description = "参数位置")
    private ParamLocationEnum location;

    @Schema(description = "是否为数组")
    private Boolean isArray;

    @Schema(description = "是否必填")
    private Boolean required;

    @Schema(description = "默认值")
    private String defaultValue;

    @Schema(description = "参数描述")
    private String remark;

    /**
     * The parameter's validation as declared (round 3, B): a Java regex the (string) value must fully match — on an
     * array, every element — and a SpEL expression over {@code #value} that must answer true (scalars only). Null
     * means none; left out of the JSON while null, so snapshots and export files keep their shape.
     */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    @Schema(description = "校验正则(STRING 或 STRING 数组的每个元素;全匹配)")
    private String validationRegex;

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    @Schema(description = "校验表达式(SpEL,#value 为转换后的参数值,须为 true;仅标量)")
    private String validationExpr;
}
