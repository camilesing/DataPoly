// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.entity;

import com.baomidou.mybatisplus.annotation.*;
import com.cs.common.dto.*;
import com.cs.common.enums.*;
import com.cs.persistence.handler.*;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.*;
import org.apache.ibatis.type.EnumTypeHandler;

import java.sql.Timestamp;
import java.util.*;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName(value = "DATAPOLY_API_ASSIGNMENT", autoResultMap = true)
public class ApiAssignmentEntity {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("group_id")
    private Long groupId;

    @TableField("module_id")
    private Long moduleId;

    @TableField("datasource_id")
    private Long datasourceId;

    @TableField("name")
    private String name;

    /**
     * Written on every update, null included: the update is a full replacement of the row (the
     * editor always posts every field), so clearing the description sends null — and under the
     * default NOT_NULL strategy the old text outlived the save that was meant to remove it.
     */
    @TableField(value = "description", updateStrategy = FieldStrategy.ALWAYS)
    private String description;

    @TableField(value = "method", typeHandler = EnumTypeHandler.class)
    private HttpMethodEnum method;

    @TableField("path")
    private String path;

    @TableField(value = "params", typeHandler = ListParamHandler.class)
    private List<ItemParam> params;

    @TableField(value = "outputs", typeHandler = ListOutputHandler.class)
    private List<OutParam> outputs;

    @TableField("open")
    private Boolean open;

    @TableField("alarm")
    private Boolean alarm;

    @TableField("dollar_allowed")
    private Boolean dollarAllowed;

    /** Script timeout of this API in seconds, null for the global one (SCRIPT engine); the whole-row update writes null back. */
    @TableField(value = "script_timeout_seconds", updateStrategy = FieldStrategy.ALWAYS)
    private Long scriptTimeoutSeconds;

    /**
     * The post script of a SQL / GraphQL API (V1_15_0): runs after the engine answered, before the response cache is
     * written; its non-null answer replaces the result. Nullable, and an update replaces the whole row — so the
     * strategy is ALWAYS: a request that leaves it out clears it.
     */
    @TableField(value = "post_script", updateStrategy = FieldStrategy.ALWAYS)
    private String postScript;

    @TableField("content_type")
    private String contentType;

    @TableField(value = "engine", typeHandler = EnumTypeHandler.class)
    private ExecuteEngineEnum engine;

    @TableField(value = "response_format", typeHandler = FormatMapHandler.class)
    private Map<DataTypeFormatEnum, String> responseFormat;

    @TableField(value = "naming_strategy", typeHandler = EnumTypeHandler.class)
    private NamingStrategyEnum namingStrategy;

    @TableField("flow_status")
    private Boolean flowStatus;

    @TableField("flow_grade")
    private Integer flowGrade;

    @TableField("flow_count")
    private Integer flowCount;

    @TableField(value = "cache_key_type", typeHandler = EnumTypeHandler.class)
    private CacheKeyTypeEnum cacheKeyType;

    /**
     * Written on every update, null included, like {@code description}: switching the cache type to
     * AUTO/NONE clears the expression, and under the default NOT_NULL strategy a null is left out of the
     * SET clause, so the old SpEL expression outlived the switch that was meant to retire it. Both update
     * callers hand over the whole row (the save request, and the snapshot a version revert restores), which
     * is also why reverting to a version whose fields were empty only became complete with this strategy.
     */
    @TableField(value = "cache_key_expr", updateStrategy = FieldStrategy.ALWAYS)
    private String cacheKeyExpr;

    @TableField("cache_expire_seconds")
    private Long cacheExpireSeconds;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    @TableField(value = "create_time", insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private Timestamp createTime;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    @TableField(value = "update_time", insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private Timestamp updateTime;

    @TableField(exist = false)
    private List<ApiContextEntity> contextList;

    /**
     * Overlay field from the online deployment (DATAPOLY_API_ONLINE.commit_id, see ApiOnlineDao#buildAssignmentEntity);
     * not persisted to the assignment table, used to include the version in the response cache key (A5).
     */
    @TableField(exist = false)
    private Long commitId;
}
