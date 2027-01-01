// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.*;

@Data
@NoArgsConstructor
@Schema(description = "脚本/SQL 内容检索")
public class ApiContentSearchRequest {

    /** The longest keyword the search takes: a LIKE pattern is built from it, and nobody searches for a paragraph. */
    public static final int MAX_KEYWORD_LENGTH = 200;

    /** The snippet of the matching line: the first 80 characters, enough to recognise the line in the list. */
    public static final int SNIPPET_LENGTH = 80;

    @Schema(description = "关键字（字面匹配，区分大小写与否随数据库排序规则；% 与 _ 按字面）")
    @NotBlank
    @Size(max = MAX_KEYWORD_LENGTH)
    private String keyword;

    @Schema(description = "执行引擎: SQL / SCRIPT / GRAPHQL, 不传=全部")
    private com.cs.common.enums.ExecuteEngineEnum engine;
}
