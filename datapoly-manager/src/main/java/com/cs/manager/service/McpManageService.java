// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.service;

import com.cs.common.consts.Constants;
import com.cs.common.dto.PageResult;
import com.cs.common.exception.*;
import com.cs.common.util.TokenUtils;
import com.cs.core.dto.*;
import com.cs.core.util.ApiPathUtils;
import com.cs.manager.model.McpToolCallHandler;
import com.cs.persistence.dao.*;
import com.cs.persistence.entity.*;
import com.cs.persistence.util.PageUtils;
import io.modelcontextprotocol.server.*;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import jakarta.annotation.Resource;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
public class McpManageService {

    /** Column widths of DATAPOLY_MCP_TOOL on both engines: name varchar(256), description varchar(1024). */
    private static final int TOOL_NAME_MAX_LENGTH = 256;
    private static final int TOOL_DESCRIPTION_MAX_LENGTH = 1024;

    @Resource
    private McpClientDao mcpClientDao;
    @Resource
    private McpToolDao mcpToolDao;
    @Resource
    private ApiModuleDao apiModuleDao;
    @Resource
    private ApiAssignmentDao apiAssignmentDao;
    @Resource
    private ApiOnlineDao apiOnlineDao;
    @Resource
    private McpSyncServer mcpSyncServer;
    @Resource
    private ServiceUrlResolver serviceUrlResolver;

    @EventListener(ApplicationReadyEvent.class)
    public void loadMcpTools() {
        try {
            List<McpToolEntity> lists = mcpToolDao.listAll(null);
            if (!lists.isEmpty()) {
                // One query for all online assignments instead of one per tool
                Map<Long, ApiAssignmentEntity> onlineByApiId = apiOnlineDao.listAll().stream()
                        .collect(Collectors.toMap(ApiAssignmentEntity::getId, Function.identity()));
                lists.forEach(toolEntity -> addMcpTool(toolEntity, onlineByApiId.get(toolEntity.getApiId())));
            }
            log.info("Finish load total count [{}] mcp tools to memory.", lists.size());
        } catch (Exception e) {
            log.error("Failed load mcp tools to memory: {}", e.getMessage(), e);
            throw e;
        }
    }

    private String getManagerServerAddress() {
        return serviceUrlResolver.resolveManager();
    }

    public McpServerAddrResponse getMcpServerEndpoint() {
        String managerAddress = getManagerServerAddress();
        String tokenParamName = Constants.DEFAULT_MCP_TOKEN_PRAM_NAME;
        return McpServerAddrResponse.builder()
                .sseAddrPrefix(String.format("%s%s?%s=", managerAddress,
                        Constants.DEFAULT_SSE_ENDPOINT, tokenParamName))
                .streamAddrPrefix(String.format("%s%s?%s=", managerAddress,
                        Constants.DEFAULT_STREAM_ENDPOINT, tokenParamName))
                .adminSseAddrPrefix(String.format("%s%s?%s=", managerAddress,
                        Constants.ADMIN_SSE_ENDPOINT, tokenParamName))
                .adminStreamAddrPrefix(String.format("%s%s?%s=", managerAddress,
                        Constants.ADMIN_STREAM_ENDPOINT, tokenParamName))
                .build();
    }

    public void createClient(String name) {
        createClient(name, false);
    }

    public void createClient(String name, boolean manage) {
        try {
            mcpClientDao.insert(
                    McpClientEntity.builder()
                            .name(name)
                            .token(TokenUtils.generateValue())
                            .manage(manage)
                            .build()
            );
        } catch (DuplicateKeyException e) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_ALREADY_EXISTS, "mcp.client.name.exists");
        }
    }

    public void updateClient(Long id, String newName) {
        updateClient(id, newName, null);
    }

    public void updateClient(Long id, String newName, Boolean manage) {
        McpClientEntity clientEntity = mcpClientDao.getById(id);
        if (null == clientEntity) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, "common.id.not.found", id);
        }
        clientEntity.setName(newName);
        if (null != manage) {
            clientEntity.setManage(manage);
        }
        try {
            mcpClientDao.updateById(clientEntity);
        } catch (DuplicateKeyException e) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_ALREADY_EXISTS, "mcp.client.name.exists");
        }
    }

    /**
     * Plaintext token reveal — the only place tokens leave the server; requires the authenticated manager session.
     */
    public String getClientToken(Long id) {
        McpClientEntity clientEntity = mcpClientDao.getById(id);
        if (null == clientEntity) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, "common.id.not.found", id);
        }
        return clientEntity.getToken();
    }

    public void deleteClient(Long id) {
        mcpClientDao.deleteById(id);
    }

    public PageResult<McpClientEntity> listClientAll(EntitySearchRequest request) {
        return PageUtils.getPage(
                () -> mcpClientDao.listAll(request.getSearchText()),
                request.getPage(),
                request.getSize()
        );
    }

    @Transactional(rollbackFor = Exception.class)
    public void createTool(McpToolSaveRequest request) {
        requireToolText(request.getName(), "name", TOOL_NAME_MAX_LENGTH);
        requireToolText(request.getDescription(), "description", TOOL_DESCRIPTION_MAX_LENGTH);
        if (null == request.getApiId()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "apiId");
        }
        if (null == apiAssignmentDao.getById(request.getApiId(), false)) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS,
                    "apiId=" + request.getApiId());
        }
        if (null == apiOnlineDao.getByApiId(request.getApiId())) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_ONLINE,
                    "apiId=" + request.getApiId());
        }

        McpToolEntity toolEntity = McpToolEntity.builder()
                .name(request.getName())
                .description(request.getDescription())
                .apiId(request.getApiId())
                .build();
        try {
            mcpToolDao.insert(toolEntity);
            // Registry mutation runs after commit so a rollback cannot diverge memory from the database
            registerAfterCommitOrRun(() -> addMcpTool(toolEntity));
        } catch (DuplicateKeyException e) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_ALREADY_EXISTS, "mcp.tool.name.exists");
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void updateTool(McpToolSaveRequest request) {
        if (null == request.getId()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "id");
        }
        if (null == request.getApiId()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "apiId");
        }
        requireToolText(request.getName(), "name", TOOL_NAME_MAX_LENGTH);
        requireToolText(request.getDescription(), "description", TOOL_DESCRIPTION_MAX_LENGTH);

        McpToolEntity exists = mcpToolDao.getById(request.getId());
        if (null == exists) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, "id=" + request.getId());
        }
        if (null == apiAssignmentDao.getById(request.getApiId(), false)) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS,
                    "apiId=" + request.getApiId());
        }
        if (null == apiOnlineDao.getByApiId(request.getApiId())) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_ONLINE,
                    "apiId=" + request.getApiId());
        }
        McpToolEntity newToolEntity = McpToolEntity.builder()
                .id(request.getId())
                .name(request.getName())
                .description(request.getDescription())
                .apiId(request.getApiId())
                .build();
        try {
            mcpToolDao.updateById(newToolEntity);
            registerAfterCommitOrRun(() -> updateMcpTool(exists.getName(), newToolEntity));
        } catch (DuplicateKeyException e) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_ALREADY_EXISTS, "mcp.tool.name.exists");
        }
    }

    /**
     * The tool's name and description are checked here rather than left to the request's Bean
     * Validation: {@code dp_mcp_tool_create} / {@code dp_mcp_tool_update} convert the agent's arguments
     * into the same request without running a validator, and the columns are NOT NULL without a
     * default (name varchar(256), description varchar(1024)) — a blank reached the INSERT as a 500
     * on both engines, and an overlong text as "data too long".
     */
    private static void requireToolText(String value, String field, int maxLength) {
        if (null == value || value.trim().isEmpty()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, field);
        }
        if (value.length() > maxLength) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    field + " must not exceed " + maxLength + " characters");
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteTool(Long id) {
        McpToolEntity toolEntity = mcpToolDao.getById(id);
        if (null == toolEntity) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, "common.id.not.found", id);
        }

        mcpToolDao.deleteById(id);
        registerAfterCommitOrRun(() -> deleteMcpTool(toolEntity.getName()));
    }

    public PageResult<McpToolResponse> listToolAll(EntitySearchRequest request) {
        PageResult<McpToolEntity> pageResult = PageUtils.getPage(
                () -> mcpToolDao.listAll(request.getSearchText()),
                request.getPage(),
                request.getSize());
        List<McpToolResponse> responseList = new ArrayList<>();
        if (CollectionUtils.isNotEmpty(pageResult.getData())) {
            List<Long> apiIdList = pageResult.getData().stream().map(McpToolEntity::getApiId)
                    .collect(Collectors.toList());
            Map<Long, ApiAssignmentEntity> apiConfigIdMap = apiAssignmentDao.getByIds(apiIdList)
                    .stream().collect(Collectors.toMap(ApiAssignmentEntity::getId, Function.identity()));
            Map<Long, String> apiModuleIdNameMap = apiModuleDao.listAll(null)
                    .stream().collect(Collectors.toMap(ApiModuleEntity::getId, ApiModuleEntity::getName));
            for (McpToolEntity toolEntity : pageResult.getData()) {
                ApiAssignmentEntity config = apiConfigIdMap.get(toolEntity.getApiId());
                McpToolResponse response = McpToolResponse.builder()
                        .id(toolEntity.getId())
                        .name(toolEntity.getName())
                        .description(toolEntity.getDescription())
                        .apiId(toolEntity.getApiId())
                        .createTime(toolEntity.getCreateTime())
                        .updateTime(toolEntity.getUpdateTime())
                        .build();
                if (null != config) {
                    response.setModuleId(config.getModuleId());
                    response.setModuleName(apiModuleIdNameMap.get(config.getModuleId()));
                    response.setApiName(config.getName());
                    response.setApiMethod(config.getMethod().name());
                    response.setApiPath(ApiPathUtils.getFullPath(config.getPath()));
                } else {
                    log.warn("Mcp tool {} references missing api assignment id={}", toolEntity.getName(), toolEntity.getApiId());
                }
                responseList.add(response);
            }
        }
        PageResult<McpToolResponse> answer = new PageResult<>();
        answer.setPagination(pageResult.getPagination());
        answer.setData(responseList);
        return answer;
    }

    private void addMcpTool(McpToolEntity toolEntity) {
        addMcpTool(toolEntity, apiOnlineDao.getByApiId(toolEntity.getApiId()));
    }

    private void addMcpTool(McpToolEntity toolEntity, ApiAssignmentEntity config) {
        if (null == config) {
            log.warn("Can't find online api assignment failed by id={}, skip add mcp tool.", toolEntity.getApiId());
            return;
        }
        McpToolCallHandler toolCallHandler = new McpToolCallHandler(
                toolEntity.getName(),
                toolEntity.getDescription(),
                config,
                apiOnlineDao);
        mcpSyncServer.addTool(
                new McpServerFeatures.SyncToolSpecification(
                        toolCallHandler.getMcpToolSchema(),
                        toolCallHandler::executeTool
                )
        );
    }

    private void registerAfterCommitOrRun(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    private void updateMcpTool(String oldToolName, McpToolEntity toolEntity) {
        mcpSyncServer.removeTool(oldToolName);
        addMcpTool(toolEntity);
    }

    private void deleteMcpTool(String toolName) {
        mcpSyncServer.removeTool(toolName);
    }
}
