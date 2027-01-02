// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import lombok.*;

import java.util.List;

/**
 * A shared script function as the editor saves it (D3). The name is fixed once the function exists: an
 * update cannot rename (renaming means creating the new one, migrating the callers and deleting the old —
 * a silent rename would leave every {@code fn.oldName(} call behind), so {@link #name} is refused on update
 * unless it is the stored one.
 */
@Data
@NoArgsConstructor
@Schema(description = "共享脚本函数")
public class ScriptFunctionSaveRequest {

    @Schema(description = "ID(更新时必填)")
    private Long id;

    @NotBlank(message = "name不能为空")
    @Size(max = 64, message = "name长度不能超过64")
    @Schema(description = "函数名:[a-z][A-Za-z0-9_]*,唯一,不与模块名/Groovy关键字同名;创建后不可改", maxLength = 64)
    private String name;

    @Size(max = 255, message = "description长度不能超过255")
    @Schema(description = "说明", maxLength = 255)
    private String description;

    @Size(max = 64, message = "returnType长度不能超过64")
    @Schema(description = "返回类型(文档用)", maxLength = 64)
    private String returnType;

    @NotNull(message = "parameters不能为null(无参数给空数组)")
    @Schema(description = "参数声明:[{name,type,required,defaultValue,remark}],type取ParamTypeEnum名")
    private List<com.cs.core.exec.module.FunctionParameter> parameters;

    @NotBlank(message = "script不能为空")
    @Schema(description = "Groovy函数体(沙箱编译,保存时校验)")
    private String script;

    @Schema(description = "是否启用(缺省启用)")
    private Boolean enabled;
}
