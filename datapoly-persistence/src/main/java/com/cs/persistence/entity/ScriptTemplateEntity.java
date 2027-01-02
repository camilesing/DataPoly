// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.entity;

import com.baomidou.mybatisplus.annotation.*;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.*;

import java.sql.Timestamp;

/**
 * One script template ({@code DATAPOLY_SCRIPT_TEMPLATE}, round 3 D1): a whole API recipe — the engine, the body
 * (SQL / SDL / Groovy), the declared parameters and the post script — the interface page starts an API from.
 * {@code builtin} rows come from the manager's {@code script-templates.json} at every start and are neither
 * editable nor deletable; user rows follow the SCRIPT_FUNCTION matrix. {@code params} is the JSON declaration the
 * interface page's parameter table edits.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName(value = "DATAPOLY_SCRIPT_TEMPLATE", autoResultMap = true)
public class ScriptTemplateEntity {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("name")
    private String name;

    /** Nullable: an update replaces the whole row, so a column the request left out is cleared (updateStrategy ALWAYS). */
    @TableField(value = "description", updateStrategy = FieldStrategy.ALWAYS)
    private String description;

    @TableField("engine")
    private String engine;

    @TableField("script")
    private String script;

    @TableField(value = "params", updateStrategy = FieldStrategy.ALWAYS)
    private String params;

    @TableField(value = "post_script", updateStrategy = FieldStrategy.ALWAYS)
    private String postScript;

    @TableField("builtin")
    private Boolean builtin;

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
