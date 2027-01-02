// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.service;

import cn.hutool.core.io.IoUtil;
import cn.hutool.extra.spring.SpringUtil;
import com.cs.common.enums.DataTypeFormatEnum;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.dto.*;
import com.cs.persistence.dao.*;
import com.cs.persistence.entity.*;
import com.cs.persistence.util.JsonUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletResponse;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
public class ExportImportService {

    private final String charsetName = StandardCharsets.UTF_8.name();

    /**
     * Datasource password encryption switch (env {@code DATAPOLY_DS_ENCRYPT}). Only when it is
     * on does the export file carry the stored (encrypted) password; with encryption disabled
     * the column holds plaintext and must not leave the box — the field is dropped and the
     * importer re-enters credentials.
     */
    @Value("${datapoly.datasource.encrypt:false}")
    private boolean dsEncryptEnabled;

    @Resource
    private ApiAssignmentDao apiAssignmentDao;
    @Resource
    private DataSourceDao dataSourceDao;
    @Resource
    private ApiGroupDao apiGroupDao;
    @Resource
    private ApiModuleDao apiModuleDao;
    @Resource
    private ApiAssignmentService apiAssignmentService;

    public void exportAssignments(List<Long> ids, HttpServletResponse response) {
        Map<Long, DataSourceEntity> dataSourceEntityMap = dataSourceDao.listAll()
                .stream().collect(Collectors.toMap(DataSourceEntity::getId, Function.identity()));
        Map<Long, ApiGroupEntity> apiGroupEntityMap = apiGroupDao.listAll()
                .stream().collect(Collectors.toMap(ApiGroupEntity::getId, Function.identity()));
        Map<Long, ApiModuleEntity> apiModuleEntityMap = apiModuleDao.listAll()
                .stream().collect(Collectors.toMap(ApiModuleEntity::getId, Function.identity()));
        List<ExpImpAssignmentModel> assignmentEntityList = new ArrayList<>();
        for (Long id : ids) {
            ApiAssignmentEntity assignmentEntity = apiAssignmentDao.getById(id, true);
            if (null != assignmentEntity) {
                DataSourceEntity dsEntity = dataSourceEntityMap.get(assignmentEntity.getDatasourceId());
                ApiGroupEntity groupEntity = apiGroupEntityMap.get(assignmentEntity.getGroupId());
                ApiModuleEntity moduleEntity = apiModuleEntityMap.get(assignmentEntity.getModuleId());
                ExpImpAssignmentModel model = buildAssignmentModel(assignmentEntity, dsEntity, groupEntity, moduleEntity);
                assignmentEntityList.add(model);
            }
        }
        String jsonArrays = JsonUtils.toJsonString(assignmentEntityList);
        response.setContentType("application/json;charset=utf-8");
        response.setHeader("Content-Disposition", "attachment; filename=datapoly_assignments.json");
        try (OutputStream os = response.getOutputStream()) {
            IoUtil.write(os, false, jsonArrays.getBytes(charsetName));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private ExpImpAssignmentModel buildAssignmentModel(ApiAssignmentEntity assignmentEntity,
                                                       DataSourceEntity dataSourceEntity, ApiGroupEntity apiGroupEntity, ApiModuleEntity apiModuleEntity) {
        ExpImpDataSourceModel dataSourceModel = new ExpImpDataSourceModel();
        dataSourceModel.setName(dataSourceEntity.getName());
        dataSourceModel.setType(dataSourceEntity.getType());
        dataSourceModel.setVersion(dataSourceEntity.getVersion());
        dataSourceModel.setDriver(dataSourceEntity.getDriver());
        dataSourceModel.setUrl(dataSourceEntity.getUrl());
        dataSourceModel.setUsername(dataSourceEntity.getUsername());
        // Export the stored value only when it is AES ciphertext (DATAPOLY_DS_ENCRYPT=true);
        // import recreates it 1:1 under the same key. With encryption disabled the stored
        // password is plaintext and must not leave the box — drop it and warn.
        if (dsEncryptEnabled) {
            dataSourceModel.setPassword(dataSourceEntity.getPassword());
        } else {
            dataSourceModel.setPassword(null);
            log.warn("Datasource [{}] exported without password: DATAPOLY_DS_ENCRYPT is disabled, "
                    + "re-enter credentials after import", dataSourceEntity.getName());
        }

        List<String> contextList = new ArrayList<>();
        if (CollectionUtils.isNotEmpty(assignmentEntity.getContextList())) {
            for (ApiContextEntity contextEntity : assignmentEntity.getContextList()) {
                contextList.add(contextEntity.getSqlText());
            }
        }

        ExpImpAssignmentModel model = new ExpImpAssignmentModel();
        model.setGroupName(apiGroupEntity.getName());
        model.setModuleName(apiModuleEntity.getName());
        model.setDataSourceModel(dataSourceModel);
        model.setName(assignmentEntity.getName());
        model.setDescription(assignmentEntity.getDescription());
        model.setMethod(assignmentEntity.getMethod());
        model.setContentType(assignmentEntity.getContentType());
        model.setPath(assignmentEntity.getPath());
        model.setParams(assignmentEntity.getParams());
        model.setOutputs(assignmentEntity.getOutputs());
        model.setOpen(assignmentEntity.getOpen());
        model.setAlarm(assignmentEntity.getAlarm());
        model.setDollarAllowed(assignmentEntity.getDollarAllowed());
        model.setScriptTimeoutSeconds(assignmentEntity.getScriptTimeoutSeconds());
        model.setPostScript(assignmentEntity.getPostScript());
        model.setEngine(assignmentEntity.getEngine());
        model.setResponseFormat(assignmentEntity.getResponseFormat());
        model.setNamingStrategy(assignmentEntity.getNamingStrategy());
        model.setFlowStatus(assignmentEntity.getFlowStatus());
        model.setFlowGrade(assignmentEntity.getFlowGrade());
        model.setFlowCount(assignmentEntity.getFlowCount());
        model.setCacheKeyType(assignmentEntity.getCacheKeyType());
        model.setCacheKeyExpr(assignmentEntity.getCacheKeyExpr());
        model.setCacheExpireSeconds(assignmentEntity.getCacheExpireSeconds());
        model.setContextList(contextList);

        return model;
    }

    public void importAssignments(MultipartFile file) throws IOException {
        String content = IoUtil.read(file.getInputStream(), charsetName);
        List<ExpImpAssignmentModel> apiModels = JsonUtils.toBeanList(content, ExpImpAssignmentModel.class);
        List<DataSourceEntity> dsEntityList = dataSourceDao.listAll();
        List<ApiGroupEntity> groupEntityList = apiGroupDao.listAll();
        List<ApiModuleEntity> moduleEntityList = apiModuleDao.listAll();
        ExportImportService service = SpringUtil.getBean(this.getClass());
        service.importAllInTransaction(apiModels, dsEntityList, groupEntityList, moduleEntityList);
    }

    @Transactional(rollbackFor = Exception.class)
    public void importAllInTransaction(List<ExpImpAssignmentModel> apiModels, List<DataSourceEntity> dsEntityList,
                                       List<ApiGroupEntity> groupEntityList, List<ApiModuleEntity> moduleEntityList) {
        // every record is checked before the first one is written, so a file with one bad record at the end
        // leaves nothing behind even where no transaction would roll the earlier ones back
        for (ExpImpAssignmentModel model : apiModels) {
            requireImportable(model);
        }
        for (ExpImpAssignmentModel model : apiModels) {
            Long dsId = mapDataSourceId(dsEntityList, model.getDataSourceModel());
            Long groupId = mapGroupId(groupEntityList, model.getGroupName());
            Long moduleId = mapModelId(moduleEntityList, model.getModuleName());
            ApiAssignmentSaveRequest apiAssignment = toApiAssignment(model, dsId, groupId, moduleId);
            apiAssignmentService.createAssignment(apiAssignment);
        }
    }

    /**
     * The shape of one imported record, checked before anything is written. A hand-edited or older export
     * without a datasource model, a name or a group name reached the mapping as a NullPointerException — a
     * generic 500 — or tried to insert a group or module with a null name, which the NOT NULL columns refused
     * the same way. The answer now names the missing field, and nothing of that import has been written.
     */
    private static void requireImportable(ExpImpAssignmentModel model) {
        if (null == model) {
            throw invalidImport("record");
        }
        requireImportText(model.getName(), "name");
        requireImportText(model.getPath(), "path");
        requireImportText(model.getGroupName(), "groupName");
        requireImportText(model.getModuleName(), "moduleName");
        if (null == model.getMethod()) {
            throw invalidImport("method");
        }
        if (null == model.getEngine()) {
            throw invalidImport("engine");
        }
        if (null == model.getContextList() || model.getContextList().isEmpty()) {
            throw invalidImport("contextList");
        }
        ExpImpDataSourceModel dataSourceModel = model.getDataSourceModel();
        if (null == dataSourceModel) {
            throw invalidImport("dataSourceModel");
        }
        if (null == dataSourceModel.getType()) {
            throw invalidImport("dataSourceModel.type");
        }
        requireImportText(dataSourceModel.getDriver(), "dataSourceModel.driver");
        requireImportText(dataSourceModel.getUrl(), "dataSourceModel.url");
    }

    private static void requireImportText(String value, String field) {
        if (StringUtils.isBlank(value)) {
            throw invalidImport(field);
        }
    }

    private static CommonException invalidImport(String field) {
        return new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.import.model.invalid", field);
    }

    private ApiAssignmentSaveRequest toApiAssignment(ExpImpAssignmentModel model, Long dsId, Long gId, Long mId) {
        List<DataTypeFormatMapValue> formatMap = new ArrayList<>();
        Map<DataTypeFormatEnum, String> responseFormat = null == model.getResponseFormat()
                ? Collections.emptyMap() : model.getResponseFormat();
        for (Map.Entry<DataTypeFormatEnum, String> entry : responseFormat.entrySet()) {
            formatMap.add(DataTypeFormatMapValue.builder().key(entry.getKey()).value(entry.getValue()).build());
        }
        ApiAssignmentSaveRequest request = new ApiAssignmentSaveRequest();
        request.setDatasourceId(dsId);
        request.setGroupId(gId);
        request.setModuleId(mId);
        request.setName(model.getName());
        request.setDescription(model.getDescription());
        request.setMethod(model.getMethod());
        request.setContentType(model.getContentType());
        request.setPath(model.getPath());
        request.setOpen(model.getOpen());
        request.setAlarm(model.getAlarm());
        request.setDollarAllowed(model.getDollarAllowed());
        request.setScriptTimeoutSeconds(model.getScriptTimeoutSeconds());
        request.setPostScript(model.getPostScript());
        request.setEngine(model.getEngine());
        request.setContextList(model.getContextList());
        request.setParams(model.getParams());
        request.setOutputs(model.getOutputs());
        request.setFormatMap(formatMap);
        request.setNamingStrategy(model.getNamingStrategy());
        request.setFlowStatus(model.getFlowStatus());
        request.setFlowGrade(model.getFlowGrade());
        request.setFlowCount(model.getFlowCount());
        request.setCacheKeyType(model.getCacheKeyType());
        request.setCacheKeyExpr(model.getCacheKeyExpr());
        request.setCacheExpireSeconds(model.getCacheExpireSeconds());
        return request;
    }

    private Long mapDataSourceId(List<DataSourceEntity> dsEntityList, ExpImpDataSourceModel dsModel) {
        // One datasource is type, driver, URL and account. Matching the first three only handed every
        // import to whichever datasource of that URL the list held first — a different account of the same
        // database — so the imported API ran under credentials nobody had chosen for it.
        Optional<DataSourceEntity> optionalDataSourceEntity = dsEntityList.stream()
                .filter(ds -> null != ds.getType()
                        && StringUtils.equals(ds.getType().name(), dsModel.getType().name())
                        && StringUtils.equals(ds.getDriver(), dsModel.getDriver())
                        && StringUtils.equals(ds.getUrl(), dsModel.getUrl())
                        && StringUtils.equals(ds.getUsername(), dsModel.getUsername()))
                .findFirst();
        if (optionalDataSourceEntity.isPresent()) {
            return optionalDataSourceEntity.get().getId();
        }
        DataSourceEntity dataSourceEntity = DataSourceEntity.builder()
                .name(dsModel.getName())
                .type(dsModel.getType())
                .driver(dsModel.getDriver())
                .version(dsModel.getVersion())
                .url(dsModel.getUrl())
                .username(dsModel.getUsername())
                .password(dsModel.getPassword())
                .build();
        dataSourceDao.insert(dataSourceEntity);
        dsEntityList.add(dataSourceEntity);
        return dataSourceEntity.getId();
    }

    private Long mapGroupId(List<ApiGroupEntity> groupEntityList, String groupName) {
        Optional<ApiGroupEntity> optionalApiGroupEntity = groupEntityList.stream()
                .filter(group -> StringUtils.equals(group.getName(), groupName))
                .findFirst();
        if (optionalApiGroupEntity.isPresent()) {
            return optionalApiGroupEntity.get().getId();
        }
        ApiGroupEntity apiGroupEntity = ApiGroupEntity.builder().name(groupName).build();
        apiGroupDao.insert(apiGroupEntity);
        groupEntityList.add(apiGroupEntity);
        return apiGroupEntity.getId();
    }

    private Long mapModelId(List<ApiModuleEntity> moduleEntityList, String moduleName) {
        Optional<ApiModuleEntity> optionalApiModuleEntity = moduleEntityList.stream()
                .filter(module -> StringUtils.equals(module.getName(), moduleName))
                .findFirst();
        if (optionalApiModuleEntity.isPresent()) {
            return optionalApiModuleEntity.get().getId();
        }
        ApiModuleEntity apiModuleEntity = ApiModuleEntity.builder().name(moduleName).build();
        apiModuleDao.insert(apiModuleEntity);
        moduleEntityList.add(apiModuleEntity);
        return apiModuleEntity.getId();
    }
}
