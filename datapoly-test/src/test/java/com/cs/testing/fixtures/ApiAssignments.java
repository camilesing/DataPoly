// Use of this source code is governed by a BSD-style license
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
    public static ApiAssignmentSaveRequest saveRequest() {
        ApiAssignmentSaveRequest request = new ApiAssignmentSaveRequest();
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
    public static ApiAssignmentSaveRequest updateRequest() {
        ApiAssignmentSaveRequest request = saveRequest();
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
}
