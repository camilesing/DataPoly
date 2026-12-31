// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.model;

import cn.hutool.extra.spring.SpringUtil;
import com.cs.common.consts.Constants;
import com.cs.common.dto.*;
import com.cs.common.enums.ParamTypeEnum;
import com.cs.common.exception.CommonException;
import com.cs.common.util.I18nUtils;
import com.cs.core.exec.ApiExecuteService;
import com.cs.core.service.SystemParamService;
import com.cs.core.util.JacksonUtils;
import com.cs.persistence.dao.ApiOnlineDao;
import com.cs.persistence.entity.ApiAssignmentEntity;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import com.google.common.collect.Lists;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;

import java.util.*;

/**
 * https://mcp-docs.cn/docs/concepts/tools
 */
@Slf4j
public class McpToolCallHandler {

    private static final ObjectMapper objectMapper = new ObjectMapper();
    private static final String FN_TYPE = "type";
    private static final String FN_ID = "id";
    private static final String FN_DESCRIPTION = "description";
    private static final String FN_PROPERTIES = "properties";
    private static final String FN_REQUIRED = "required";
    private static final String FN_ITEMS = "items";
    private static final String FV_ID = "urn:jsonschema:Operation";
    private static final String FV_OBJECT = "object";
    private static final String FV_ARRAY = "array";

    private final String toolName;
    private final String toolDescription;
    private final ApiAssignmentEntity config;
    private final ApiOnlineDao apiOnlineDao;
    private final ApiExecuteService apiExecuteService;
    private final int defaultPageSize;

    public McpToolCallHandler(String toolName, String description, ApiAssignmentEntity config,
                              ApiOnlineDao apiOnlineDao) {
        this.toolName = toolName;
        this.toolDescription = description;
        this.config = config;
        this.apiOnlineDao = apiOnlineDao;
        this.apiExecuteService = SpringUtil.getBean(ApiExecuteService.class);
        this.defaultPageSize = SpringUtil.getBean(SystemParamService.class)
                .getIntByParamKey(Constants.SYS_PARAM_KEY_MCP_TOOL_LIST_PAGE_SIZE, 1000);
    }

    public McpSchema.Tool getMcpToolSchema() {
        List<ItemParam> params = config.getParams();
        ObjectNode rootNode = objectMapper.createObjectNode();
        rootNode.put(FN_TYPE, FV_OBJECT);
        rootNode.put(FN_ID, FV_ID);
        ObjectNode propertiesNode = objectMapper.createObjectNode();
        ArrayNode rootRequired = objectMapper.createArrayNode();
        if (CollectionUtils.isNotEmpty(params)) {
            for (ItemParam param : params) {
                ObjectNode node = objectMapper.createObjectNode();
                if (Boolean.TRUE.equals(param.getIsArray())) {
                    rootRequired.add(param.getName());
                    ObjectNode items = objectMapper.createObjectNode();
                    items.put(FN_TYPE, param.getType().getJsType());
                    node.put(FN_TYPE, FV_ARRAY);
                    node.put(FN_DESCRIPTION, param.getRemark());
                    node.set(FN_ITEMS, items);
                } else {
                    // null-safe like the executor: a missing flag means "not required"
                    if (Boolean.TRUE.equals(param.getRequired())) {
                        rootRequired.add(param.getName());
                    }
                    node.put(FN_TYPE, param.getType().getJsType());
                    node.put(FN_DESCRIPTION, param.getRemark());
                    if (CollectionUtils.isNotEmpty(param.getChildren())) {
                        ArrayNode subRequired = objectMapper.createArrayNode();
                        ObjectNode properties = objectMapper.createObjectNode();
                        for (BaseParam subParam : param.getChildren()) {
                            if (Boolean.TRUE.equals(subParam.getRequired())) {
                                subRequired.add(subParam.getName());
                            }
                            ObjectNode item = objectMapper.createObjectNode();
                            item.put(FN_TYPE, subParam.getType().getJsType());
                            item.put(FN_DESCRIPTION, subParam.getRemark());
                            properties.set(subParam.getName(), item);
                        }
                        node.set(FN_PROPERTIES, properties);
                        node.set(FN_REQUIRED, subRequired);
                    }
                }
                propertiesNode.set(param.getName(), node);
            }
        }

        rootNode.set(FN_PROPERTIES, propertiesNode);
        rootNode.set(FN_REQUIRED, rootRequired);

        try {
            String schema = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(rootNode);
            return new McpSchema.Tool(toolName, toolDescription, schema);
        } catch (JsonProcessingException e) {
            throw new RuntimeException(e);
        }

    }

    public CallToolResult executeTool(McpSyncServerExchange exchange, Map<String, Object> arguments) {
        // tools/call may omit `arguments` altogether; the tool then simply runs with none
        Map<String, Object> callArguments = null == arguments ? new HashMap<>() : arguments;
        try {
            // The registration snapshot must not outlive the API's online row: retire and delete only
            // touch DATAPOLY_API_ONLINE, so re-read it on every call — an API taken offline answers
            // with an error instead of running, a republished one runs its current version.
            // Inside the guarded block: a failing lookup is a server fault like any other below.
            ApiAssignmentEntity online = apiOnlineDao.getByApiId(config.getId());
            if (null == online) {
                return failure("接口已下线, apiId=" + config.getId());
            }
            // Argument preparation belongs inside the guarded block: a stored default value that does
            // not convert to its parameter type must answer as a failed tool call, not as a 500 from
            // the transport layer
            prepareArgumentsPageSizeParameter(online, callArguments);
            ResultEntity<Object> resultEntity = apiExecuteService.execute(online, callArguments, true);
            String json = JacksonUtils.toJsonStr(resultEntity.getData(), online.getResponseFormat());
            McpSchema.TextContent content = new McpSchema.TextContent("操作成功，JSON格式的响应数据为:\n " + json);
            return new McpSchema.CallToolResult(Lists.newArrayList(content), false);
        } catch (Throwable t) {
            // A business failure is the API's own answer and stays quiet; anything else (NPE, lost
            // connection, a DataAccessException, or a CommonException that merely wraps one) is a
            // server fault and must leave a stack trace to debug
            if (!isBusinessFailure(t)) {
                log.warn("MCP tool [{}] failed, apiId={}", toolName, config.getId(), t);
            }
            return failure(answerText(t));
        }
    }

    /**
     * Whether the failure carries a text this product authored — a {@link CommonException} built from
     * an i18n key, the same ones the REST side answers with. A {@code CommonException} that wraps a
     * raw throwable is not one: its message is {@code cause.toString()}, i.e. exception text.
     */
    private static boolean isBusinessFailure(Throwable t) {
        return t instanceof CommonException && null == t.getCause();
    }

    /**
     * What the token holder gets to read. The REST side answers an unexpected failure with the generic
     * internal-error text (the same i18n key) and keeps the raw message in the log; a data MCP token
     * reaches this handler with nothing but a token, so it gets exactly that: never the raw exception
     * text (SQL, JDBC details, class names), which only the WARN line above carries.
     */
    private static String answerText(Throwable t) {
        return isBusinessFailure(t) ? t.getMessage() : I18nUtils.getMessage("exception.ERROR_INTERNAL_ERROR");
    }

    private CallToolResult failure(String message) {
        McpSchema.TextContent content = new McpSchema.TextContent("操作异常，JSON格式的响应数据为:\n " + message);
        return new McpSchema.CallToolResult(Lists.newArrayList(content), true);
    }

    private void prepareArgumentsPageSizeParameter(ApiAssignmentEntity online, Map<String, Object> arguments) {
        if (CollectionUtils.isNotEmpty(online.getParams())) {
            for (ItemParam param : online.getParams()) {
                String name = param.getName();
                ParamTypeEnum type = param.getType();
                Boolean required = param.getRequired();
                String defaultValue = param.getDefaultValue();
                if (!Boolean.TRUE.equals(required) && !arguments.containsKey(param.getName())) {
                    if (!type.isObject()) {
                        arguments.put(name, type.getConverter().apply(defaultValue));
                    }
                }
            }
        }
        if (!arguments.containsKey(Constants.PARAM_PAGE_SIZE)) {
            arguments.put(Constants.PARAM_PAGE_SIZE, defaultPageSize);
        }
    }
}
