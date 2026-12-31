// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.controller;

import com.cs.common.consts.Constants;
import com.cs.common.dto.ResultEntity;
import com.cs.common.util.PomVersionUtils;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

@Tag(name = "存活健康接口")
@RestController
@RequestMapping(value = Constants.MANAGER_API_V1 + "/health")
public class AliveHealthController {

    @GetMapping(value = "/version", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity<String> getProjectVersion() {
        return ResultEntity.success(PomVersionUtils.getCachedProjectVersion());
    }
}
