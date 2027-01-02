// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.entity;

import com.baomidou.mybatisplus.annotation.*;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.*;

import java.sql.Timestamp;

/**
 * One shared script function ({@code DATAPOLY_SCRIPT_FUNCTION}, D1): a named Groovy body the SCRIPT engine's
 * APIs call as {@code fn.name(args...)}. The name is unique and a plain lowercase identifier — it must read
 * apart from every module variable and from Groovy's keywords, which the management side enforces at save.
 * {@code parameters} is the JSON declaration {@code [{name,type,required,defaultValue,remark}]} the function
 * editor edits; the call binds the declared parameters, in order or by name. The body is compiled under
 * the sandbox by both services; {@code enabled} false takes it out of the registry without deleting it.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName(value = "DATAPOLY_SCRIPT_FUNCTION", autoResultMap = true)
public class ScriptFunctionEntity {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("name")
    private String name;

    /** Nullable: an update replaces the whole row, so a column the request left out is cleared (updateStrategy ALWAYS). */
    @TableField(value = "description", updateStrategy = FieldStrategy.ALWAYS)
    private String description;

    /** Documentation only: what the body answers, as text. Nullable, cleared the same way. */
    @TableField(value = "return_type", updateStrategy = FieldStrategy.ALWAYS)
    private String returnType;

    /** The JSON declaration of the parameters. */
    @TableField("parameters")
    private String parameters;

    /** The Groovy body, compiled under the sandbox. */
    @TableField("script")
    private String script;

    @TableField("enabled")
    private Boolean enabled;

    @TableField(value = "create_by", updateStrategy = FieldStrategy.ALWAYS)
    private String createBy;

    @TableField(value = "update_by", updateStrategy = FieldStrategy.ALWAYS)
    private String updateBy;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    @TableField(value = "create_time", insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private Timestamp createTime;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    @TableField(value = "update_time", insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private Timestamp updateTime;
}
