// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.testing.fixtures;

import com.cs.common.enums.ExecuteEngineEnum;
import com.cs.common.enums.HttpMethodEnum;
import com.cs.core.dto.ApiAssignmentSaveRequest;
import com.cs.core.dto.DataTypeFormatMapValue;
import com.cs.persistence.entity.ApiAssignmentEntity;

import java.util.ArrayList;
import java.util.Collections;

/**
 * The API assignments of the assignment service tests: what the manager UI submits, and the stored
 * rows the service finds.
 */
public final class ApiAssignments {

    private ApiAssignments() {
    }

    /** What the UI submits for a new SQL API: POST /demo on datasource 2 in group 10 and module 20, "select 1" as its context. */
    public static SaveRequest saveRequest() {
        SaveRequest request = new SaveRequest();
        request.setGroupId(10L);
        request.setModuleId(20L);
        request.setDatasourceId(2L);
        request.setName("demo");
        request.setMethod(HttpMethodEnum.POST);
        request.setContentType("application/json");
        request.setPath("/demo");
        request.setOpen(false);
        request.setAlarm(false);
        request.setEngine(ExecuteEngineEnum.SQL);
        request.setContextList(Collections.singletonList("select 1"));
        request.setFormatMap(new ArrayList<DataTypeFormatMapValue>());
        return request;
    }

    /** The same API as an update of row 1, in the GET shape the edit form echoes back. */
    public static SaveRequest updateRequest() {
        SaveRequest request = saveRequest();
        request.setId(1L);
        request.setMethod(HttpMethodEnum.GET);
        return request;
    }

    /** A stored API row as the service is handed it: its key and nothing else. */
    public static ApiAssignmentEntity stored(long id, HttpMethodEnum method, String path) {
        return ApiAssignmentEntity.builder().id(id).method(method).path(path).build();
    }

    /** A stored API row of only an id. */
    public static ApiAssignmentEntity stored(long id) {
        return ApiAssignmentEntity.builder().id(id).build();
    }

    /**
     * The save request with its setters chained: a test states in one expression what it changes from the
     * valid shape. Every {@code with*} sets the field of that name and hands the request back.
     */
    public static final class SaveRequest extends ApiAssignmentSaveRequest {

        public SaveRequest withId(Long id) {
            setId(id);
            return this;
        }

        public SaveRequest withGroupId(Long groupId) {
            setGroupId(groupId);
            return this;
        }

        public SaveRequest withModuleId(Long moduleId) {
            setModuleId(moduleId);
            return this;
        }

        public SaveRequest withDatasourceId(Long datasourceId) {
            setDatasourceId(datasourceId);
            return this;
        }

        public SaveRequest withName(String name) {
            setName(name);
            return this;
        }

        public SaveRequest withDescription(String description) {
            setDescription(description);
            return this;
        }

        public SaveRequest withMethod(HttpMethodEnum method) {
            setMethod(method);
            return this;
        }

        public SaveRequest withContentType(String contentType) {
            setContentType(contentType);
            return this;
        }

        public SaveRequest withPath(String path) {
            setPath(path);
            return this;
        }

        public SaveRequest withOpen(Boolean open) {
            setOpen(open);
            return this;
        }

        public SaveRequest withAlarm(Boolean alarm) {
            setAlarm(alarm);
            return this;
        }

        public SaveRequest withEngine(ExecuteEngineEnum engine) {
            setEngine(engine);
            return this;
        }

        public SaveRequest withContextList(java.util.List<String> contextList) {
            setContextList(contextList);
            return this;
        }

        public SaveRequest withParams(java.util.List<com.cs.common.dto.ItemParam> params) {
            setParams(params);
            return this;
        }

        public SaveRequest withOutputs(java.util.List<com.cs.common.dto.OutParam> outputs) {
            setOutputs(outputs);
            return this;
        }

        public SaveRequest withFormatMap(java.util.List<DataTypeFormatMapValue> formatMap) {
            setFormatMap(formatMap);
            return this;
        }

        public SaveRequest withNamingStrategy(com.cs.common.enums.NamingStrategyEnum namingStrategy) {
            setNamingStrategy(namingStrategy);
            return this;
        }

        public SaveRequest withFlowStatus(Boolean flowStatus) {
            setFlowStatus(flowStatus);
            return this;
        }

        public SaveRequest withFlowGrade(Integer flowGrade) {
            setFlowGrade(flowGrade);
            return this;
        }

        public SaveRequest withFlowCount(Integer flowCount) {
            setFlowCount(flowCount);
            return this;
        }

        public SaveRequest withCacheKeyType(com.cs.common.enums.CacheKeyTypeEnum cacheKeyType) {
            setCacheKeyType(cacheKeyType);
            return this;
        }

        public SaveRequest withCacheKeyExpr(String cacheKeyExpr) {
            setCacheKeyExpr(cacheKeyExpr);
            return this;
        }

        public SaveRequest withCacheExpireSeconds(Long cacheExpireSeconds) {
            setCacheExpireSeconds(cacheExpireSeconds);
            return this;
        }
    }
}
