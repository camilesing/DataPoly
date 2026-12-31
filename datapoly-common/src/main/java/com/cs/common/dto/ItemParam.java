// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.dto;

import com.cs.common.enums.*;
import com.cs.common.exception.*;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;
import org.apache.commons.lang3.StringUtils;

import java.util.*;

@Data
@AllArgsConstructor
@NoArgsConstructor
@Schema(description = "入参信息")
public class ItemParam extends BaseParam {

    @Schema(description = "Object类型的子元素")
    private List<BaseParam> children;

    /**
     * Export definitions only: the parameter's value may be picked from a stored enum
     * dictionary (see the data-task enum config). Interface parameters leave it null, and
     * child parameters are never enum — only a top-level scalar/array parameter can be.
     * Left out of the JSON while null, so interface parameters, their version snapshots and
     * export files keep the shape they had before export enums existed.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "是否导出枚举参数（仅数据任务/导出配置使用）")
    private Boolean isEnum;

    public void checkValid(HttpMethodEnum method) {
        if (StringUtils.isBlank(getName())) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "common.parameter.name.blank");
        }
        if (getType() == ParamTypeEnum.OBJECT) {
            if (!method.isHasBody()) {
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                        "api.get.head.no.body");
            }
            if (null != children && children.size() > 0) {
                for (BaseParam param : children) {
                    if (StringUtils.isBlank(param.getName())) {
                        throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "common.parameter.name.blank");
                    }
                }
            } else {
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                        "Object input param '" + getName() + "' must have child parameter.");
            }
        } else {
            children = Collections.emptyList();
        }
    }
}
