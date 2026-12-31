// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import com.cs.common.enums.*;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

import jakarta.validation.constraints.*;

@Data
@NoArgsConstructor
@Schema(description = "客户端应用信息")
public class AppClientSaveRequest {

    @NotBlank(message = "name不能为空")
    @Schema(description = "客户端应用名称")
    private String name;

    @Schema(description = "客户端应用描述")
    private String description;

    @NotBlank(message = "appKey不能为空")
    @Schema(description = "应用AppKey账号")
    private String appKey;

    @Size(max = 64, message = "authType长度不能超过64")
    @Schema(description = "认证算法类型，缺省为内置 token")
    private String authType;

    @NotNull(message = "expireTime不能为null")
    @Schema(description = "到期时间")
    private ExpireTimeEnum expireTime;

    @NotNull(message = "tokenAlive不能为null")
    @Schema(description = "Token存活期")
    private AliveTimeEnum tokenAlive;
}
