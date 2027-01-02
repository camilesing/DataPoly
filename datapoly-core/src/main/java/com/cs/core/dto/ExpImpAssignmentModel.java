// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import com.cs.common.dto.*;
import com.cs.common.enums.*;
import lombok.Data;

import java.util.*;

@Data
public class ExpImpAssignmentModel {

    private String groupName;

    private String moduleName;

    private ExpImpDataSourceModel dataSourceModel;

    private String name;

    private String description;

    private HttpMethodEnum method;

    private String path;

    private List<ItemParam> params;

    private List<OutParam> outputs;

    private Boolean open;

    private Boolean alarm;

    private Boolean dollarAllowed;

    private Long scriptTimeoutSeconds;

    /** The post script of a SQL / GraphQL API; null = none (the export/import file carries it beside the script timeout). */
    private String postScript;

    private String contentType;

    private ExecuteEngineEnum engine;

    private Map<DataTypeFormatEnum, String> responseFormat;

    private NamingStrategyEnum namingStrategy;

    private Boolean flowStatus;

    private Integer flowGrade;

    private Integer flowCount;

    private CacheKeyTypeEnum cacheKeyType;

    private String cacheKeyExpr;

    private Long cacheExpireSeconds;

    private List<String> contextList;

    /** The shared functions the API's script (or its post script) calls, so the file imports on its own; absent when none (round 3, C1). */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private List<ExpImpScriptFunctionModel> functions;
}
