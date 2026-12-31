// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.entity;

import com.baomidou.mybatisplus.annotation.*;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.*;

import java.sql.Timestamp;

/**
 * One stored candidate value of an enum-typed export parameter. Rows are replaced as a unit
 * per {@code (defId, paramName)} whenever a refresh succeeds; ordering follows the insert
 * order, which follows the provider's result order.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("DATAPOLY_DATA_TASK_PARAM_ENUM")
public class DataTaskParamEnumEntity {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("def_id")
    private Long defId;

    @TableField("param_name")
    private String paramName;

    @TableField("enum_value")
    private String enumValue;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    @TableField(value = "update_time", insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private Timestamp updateTime;
}