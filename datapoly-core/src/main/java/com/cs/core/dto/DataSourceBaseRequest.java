// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import com.cs.common.enums.ProductTypeEnum;
import com.cs.persistence.entity.PoolConfig;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

import jakarta.validation.constraints.*;

@Data
@NoArgsConstructor
public class DataSourceBaseRequest {

    @NotBlank(message = "name不能为空")
    @Schema(description = "名称")
    private String name;

    @NotNull(message = "type不能为null")
    @Schema(description = "类型")
    private ProductTypeEnum type;

    @NotBlank(message = "version不能为空")
    @Schema(description = "驱动版本")
    private String version;

    @NotBlank(message = "driver不能为空")
    @Schema(description = "驱动类型")
    private String driver;

    @NotBlank(message = "url不能为空")
    @Schema(description = "连接JDBC-URL")
    private String url;

    @NotBlank(message = "username不能为空")
    @Schema(description = "账号")
    private String username;

    @Schema(description = "密码")
    private String password;

    @Schema(description = "连接池配置")
    private PoolConfig poolConfig;
}
