// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

import java.sql.Timestamp;
import java.util.List;

/** A shared script function as the list and the detail show it. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "共享脚本函数")
public class ScriptFunctionResponse {

    private Long id;
    private String name;
    private String description;
    private String returnType;
    private List<com.cs.core.exec.module.FunctionParameter> parameters;
    private String script;
    private Boolean enabled;
    private String createBy;
    private String updateBy;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Timestamp createTime;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private Timestamp updateTime;
}
