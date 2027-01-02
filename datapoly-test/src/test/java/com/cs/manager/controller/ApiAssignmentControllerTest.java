// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.controller;

import com.cs.common.dto.PageResult;
import com.cs.common.dto.ResultEntity;
import com.cs.common.enums.DataTypeFormatEnum;
import com.cs.common.enums.NamingStrategyEnum;
import com.cs.core.dto.*;
import com.cs.core.exec.debug.DebugSession;
import com.cs.core.exec.debug.DebugSessionRegistry;
import com.cs.core.service.ApiAssignmentService;
import com.cs.core.service.ExportImportService;
import com.cs.testing.ServletTestSupport;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.constraints.NotEmpty;
import org.junit.Before;
import org.junit.Test;
import org.springframework.validation.annotation.Validated;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.*;

import static org.junit.Assert.*;

/**
 * Every controller endpoint is a thin delegation: the service result (or plain success)
 * is wrapped in a {@link ResultEntity} / {@link PageResult} and passed through untouched.
 */
public class ApiAssignmentControllerTest {

    private StubAssignmentService assignmentService;
    private StubExportImportService exportImportService;
    private ApiAssignmentController controller;

    @Before
    public void setUp() {
        assignmentService = new StubAssignmentService();
        exportImportService = new StubExportImportService();
        controller = new ApiAssignmentController();
        com.cs.core.datatask.DataTaskTestSupport.setField(controller, "apiAssignmentService", assignmentService);
        com.cs.core.datatask.DataTaskTestSupport.setField(controller, "exportImportService", exportImportService);
    }

    /**
     * The export body's {@code @NotEmpty} must really run, and the class-level {@code @Validated} is what
     * guarantees that here: it puts the controller behind the method-validation proxy, which enforces the
     * parameter constraints (an empty list of ids is refused as an invalid argument before the service is
     * called). Spring MVC's built-in method validation is the other enforcement path, the one for a controller
     * WITHOUT the annotation — with the annotation present it is switched off — so the annotation is kept on
     * purpose rather than relying on the built-in validation to trigger.
     */
    @Test
    public void theControllerIsValidatedSoItsParameterConstraintsRun() throws Exception {
        assertNotNull(ApiAssignmentController.class.getAnnotation(Validated.class));
        java.lang.reflect.Parameter body = ApiAssignmentController.class
                .getMethod("exportAssignments", List.class, HttpServletResponse.class).getParameters()[0];
        assertNotNull("the export ids must carry the constraint that makes an empty list a 400",
                body.getAnnotation(NotEmpty.class));
    }

    private static HttpServletResponse response() {
        return ServletTestSupport.response();
    }

    private static MultipartFile file() {
        return (MultipartFile) Proxy.newProxyInstance(ApiAssignmentControllerTest.class.getClassLoader(),
                new Class<?>[]{MultipartFile.class},
                (p, m, a) -> {
                    if ("isEmpty".equals(m.getName())) {
                        return false;
                    }
                    if ("getName".equals(m.getName())) {
                        return "file";
                    }
                    if ("hashCode".equals(m.getName())) {
                        return System.identityHashCode(p);
                    }
                    if ("equals".equals(m.getName())) {
                        return p == a[0];
                    }
                    Class<?> rt = m.getReturnType();
                    if (rt == boolean.class) {
                        return false;
                    }
                    if (rt == int.class) {
                        return 0;
                    }
                    return null;
                });
    }

    @Test
    public void completionsDelegates() {
        ScriptCompletionCatalog catalog = ScriptCompletionCatalog.builder()
                .items(Collections.singletonList(ScriptEditorCompletion.builder().caption("foreach").build()))
                .modules(Collections.emptyList())
                .snippets(Collections.emptyList())
                .build();
        assignmentService.completionsResult = catalog;
        ResultEntity result = controller.completions();
        assertSame("the catalog passes through untouched", catalog, result.getData());
    }


    @Test
    public void responseNamingStrategyListsAllStrategies() {
        ResultEntity result = controller.responseNamingStrategy();
        List<NameValueBaseResponse> data = (List<NameValueBaseResponse>) result.getData();
        assertEquals(NamingStrategyEnum.values().length, data.size());
        assertEquals(NamingStrategyEnum.CAMEL_CASE.name(), data.get(1).getKey());
        assertEquals(NamingStrategyEnum.CAMEL_CASE.getDescription(), data.get(1).getValue());
    }

    @Test
    public void responseTypeFormatListsAllFormats() {
        ResultEntity result = controller.responseTypeFormat();
        List<NameValueRemarkResponse> data = (List<NameValueRemarkResponse>) result.getData();
        assertEquals(DataTypeFormatEnum.values().length, data.size());
        for (NameValueRemarkResponse entry : data) {
            assertNotNull(DataTypeFormatEnum.valueOf(entry.getKey()));
            assertEquals(DataTypeFormatEnum.valueOf(entry.getKey()).getDefault(), entry.getValue());
        }
    }

    @Test
    public void parseDelegatesSql() {
        List<SqlParamParseResponse> parsed = Collections.singletonList(new SqlParamParseResponse("id", false));
        assignmentService.parseResult = parsed;
        ResultEntity result = controller.parse("select 1 from t where id = #{id}");
        assertEquals("select 1 from t where id = #{id}", assignmentService.parsedSql);
        assertSame(parsed, result.getData());
    }

    @Test
    public void validateScriptDelegates() {
        ScriptValidateResponse verdict = ScriptValidateResponse.builder().ok(false)
                .diagnostics(Collections.singletonList(ScriptDiagnostic.builder().line(1).column(8)
                        .message("Script sandbox rejected").sandbox(true).build()))
                .build();
        assignmentService.validateResult = verdict;
        ResultEntity result = controller.validateScript("return System.exit(0)");
        assertEquals("return System.exit(0)", assignmentService.validatedScript);
        assertSame(verdict, result.getData());
    }

    @Test
    public void debugDelegatesToServiceWithTheCallersName() throws IOException {
        ApiDebugExecuteRequest request = new ApiDebugExecuteRequest();
        HttpServletResponse response = response();
        MockHttpServletRequest servletRequest = new MockHttpServletRequest();
        servletRequest.setAttribute("username", "alice");
        controller.debug(request, response, servletRequest);
        assertSame(request, assignmentService.debugRequest);
        assertSame(response, assignmentService.debugResponse);
        assertEquals("the name the session is handed out to", "alice", assignmentService.debugUser);
    }

    @Test
    public void debugSessionEndpointsHandTheSessionToItsOwnUserOnly() {
        DebugSessionRegistry.getInstance().clear();
        MockHttpServletRequest alice = new MockHttpServletRequest();
        alice.setAttribute("username", "alice");
        String id = (String) ((Map) controller.openDebugSession(alice).getData()).get("sessionId");
        DebugSession session = DebugSessionRegistry.getInstance().get(id, "alice");
        session.step(3);
        Map events = (Map) controller.debugSessionEvents(id, 0L, 500, alice).getData();
        assertEquals("RUNNING", events.get("state"));
        assertEquals(false, events.get("truncated"));
        assertEquals(1, ((List) events.get("events")).size());
        assertEquals("the cursor: nothing after seq 1", 0, ((List) ((Map) controller.debugSessionEvents(id, 1L, 500, alice).getData()).get("events")).size());
        MockHttpServletRequest mallory = new MockHttpServletRequest();
        mallory.setAttribute("username", "mallory");
        try {
            controller.debugSessionEvents(id, 0L, 500, mallory);
            fail("another user's session is not found");
        } catch (com.cs.common.exception.CommonException expected) {
            assertEquals(com.cs.common.exception.ResponseErrorCode.ERROR_INVALID_ARGUMENT, expected.getCode());
        }
        try {
            controller.stopDebugSession("no-such-id", alice);
            fail("an unknown session is not found");
        } catch (com.cs.common.exception.CommonException expected) {
            assertEquals(com.cs.common.exception.ResponseErrorCode.ERROR_INVALID_ARGUMENT, expected.getCode());
        }
        Map stopped = (Map) controller.stopDebugSession(id, alice).getData();
        assertEquals("nothing running behind it: not stopping", false, stopped.get("stopping"));
        assertEquals(id, stopped.get("sessionId"));
    }

    @Test
    public void createReturnsGeneratedId() {
        ApiAssignmentSaveRequest request = new ApiAssignmentSaveRequest();
        assignmentService.createResult = 42L;
        ResultEntity result = controller.create(request);
        assertSame(request, assignmentService.createRequest);
        assertEquals(42L, result.getData());
    }

    @Test
    public void updateReturnsPlainSuccess() {
        ApiAssignmentSaveRequest request = new ApiAssignmentSaveRequest();
        ResultEntity result = controller.update(request);
        assertSame(request, assignmentService.updateRequest);
        assertEquals(Integer.valueOf(0), result.getCode());
        assertNull(result.getData());
    }

    @Test
    public void detailDelegatesId() {
        ApiAssignmentDetailResponse detail = new ApiAssignmentDetailResponse();
        assignmentService.detailResult = detail;
        ResultEntity result = controller.detail(9L);
        assertEquals(Long.valueOf(9L), assignmentService.detailId);
        assertSame(detail, result.getData());
    }

    @Test
    public void deleteDelegatesId() {
        ResultEntity result = controller.delete(5L);
        assertEquals(Long.valueOf(5L), assignmentService.deletedId);
        assertEquals(Integer.valueOf(0), result.getCode());
    }

    @Test
    public void listAllDelegatesSearchRequest() {
        PageResult<ApiAssignmentBaseResponse> page = new PageResult<>();
        assignmentService.listResult = page;
        AssignmentSearchRequest request = new AssignmentSearchRequest();
        assertSame(page, controller.listAll(request));
        assertSame(request, assignmentService.listRequest);
    }

    @Test
    public void searchDelegatesOnlineSearchRequest() {
        PageResult<ApiAssignmentBaseResponse> page = new PageResult<>();
        assignmentService.searchResultPage = page;
        ApiOnlineSearchRequest request = new ApiOnlineSearchRequest();
        assertSame(page, controller.search(request));
        assertSame(request, assignmentService.onlineSearchRequest);
    }

    @Test
    public void updateGroupDelegatesGroupAndIds() {
        List<Long> ids = Arrays.asList(1L, 2L);
        ResultEntity result = controller.updateGroup(6L, ids);
        assertEquals(Long.valueOf(6L), assignmentService.updatedGroupId);
        assertSame(ids, assignmentService.updatedGroupIds);
        assertEquals(Integer.valueOf(0), result.getCode());
    }

    @Test
    public void publishDelegatesRequest() {
        AssignmentPublishRequest request = new AssignmentPublishRequest();
        request.setId(3L);
        ResultEntity result = controller.publish(request);
        assertSame(request, assignmentService.publishRequest);
        assertEquals(Integer.valueOf(0), result.getCode());
    }

    @Test
    public void deployDelegatesIdAndCommit() {
        controller.deploy(4L, 40L);
        assertEquals(Long.valueOf(4L), assignmentService.deployId);
        assertEquals(Long.valueOf(40L), assignmentService.deployCommitId);

        controller.deploy(4L, null);
        assertNull(assignmentService.deployCommitId);
    }

    @Test
    public void retireDelegatesId() {
        controller.retire(8L);
        assertEquals(Long.valueOf(8L), assignmentService.retiredId);
    }

    @Test
    public void exportDelegatesIds() {
        List<Long> ids = Arrays.asList(1L, 2L);
        HttpServletResponse response = response();
        controller.exportAssignments(ids, response);
        assertSame(ids, exportImportService.exportIds);
        assertSame(response, exportImportService.exportResponse);
    }

    @Test
    public void importDelegatesFileAndAnswersTheReport() throws IOException {
        MultipartFile upload = file();
        org.springframework.mock.web.MockHttpServletRequest request = new org.springframework.mock.web.MockHttpServletRequest();
        request.setAttribute("username", "alice");
        ResultEntity<com.cs.core.dto.ExpImpReport> result = controller.importAssignments(upload, request);
        assertSame(upload, exportImportService.importFile);
        assertEquals("the importer's name reaches the functions the file creates", "alice", exportImportService.importUser);
        assertEquals(Integer.valueOf(0), result.getCode());
        assertEquals("the report is the answer: what was created, skipped and missing", 3, result.getData().getAssignments());
        assertEquals(1, result.getData().getFunctionsImported());
    }

    private static class StubAssignmentService extends ApiAssignmentService {
        ScriptCompletionCatalog completionsResult = ScriptCompletionCatalog.builder().build();
        List<SqlParamParseResponse> parseResult = Collections.emptyList();
        Long createResult;
        ApiAssignmentDetailResponse detailResult;
        PageResult<ApiAssignmentBaseResponse> listResult;
        PageResult<ApiAssignmentBaseResponse> searchResultPage;

        String parsedSql;
        String validatedScript;
        ScriptValidateResponse validateResult;
        ApiDebugExecuteRequest debugRequest;
        HttpServletResponse debugResponse;
        String debugUser;
        ApiAssignmentSaveRequest createRequest;
        ApiAssignmentSaveRequest updateRequest;
        Long detailId;
        Long deletedId;
        AssignmentSearchRequest listRequest;
        ApiOnlineSearchRequest onlineSearchRequest;
        Long updatedGroupId;
        List<Long> updatedGroupIds;
        AssignmentPublishRequest publishRequest;
        Long deployId;
        Long deployCommitId;
        Long retiredId;

        @Override
        public ScriptCompletionCatalog completions() {
            return completionsResult;
        }

        @Override
        public List<SqlParamParseResponse> parseSqlParams(String sqlOrXml) {
            parsedSql = sqlOrXml;
            return parseResult;
        }

        @Override
        public ScriptValidateResponse validateScript(String script) {
            validatedScript = script;
            return validateResult;
        }

        @Override
        public void debugExecute(ApiDebugExecuteRequest request, HttpServletResponse response) {
            debugExecute(request, response, null);
        }

        @Override
        public void debugExecute(ApiDebugExecuteRequest request, HttpServletResponse response, String username) {
            debugRequest = request;
            debugResponse = response;
            debugUser = username;
        }

        @Override
        public Long createAssignment(ApiAssignmentSaveRequest request) {
            createRequest = request;
            return createResult;
        }

        @Override
        public void updateAssignment(ApiAssignmentSaveRequest request) {
            updateRequest = request;
        }

        @Override
        public ApiAssignmentDetailResponse detailAssignment(Long id) {
            detailId = id;
            return detailResult;
        }

        @Override
        public void deleteAssignment(Long id) {
            deletedId = id;
        }

        @Override
        public PageResult<ApiAssignmentBaseResponse> listAll(AssignmentSearchRequest request) {
            listRequest = request;
            return listResult;
        }

        @Override
        public PageResult<ApiAssignmentBaseResponse> search(ApiOnlineSearchRequest request) {
            onlineSearchRequest = request;
            return searchResultPage;
        }

        @Override
        public void updateGroup(Long groupId, List<Long> ids) {
            updatedGroupId = groupId;
            updatedGroupIds = ids;
        }

        @Override
        public void publish(AssignmentPublishRequest request) {
            publishRequest = request;
        }

        @Override
        public void deployAssignment(Long id, Long commitId) {
            deployId = id;
            deployCommitId = commitId;
        }

        @Override
        public void retireAssignment(Long id) {
            retiredId = id;
        }
    }

    private static class StubExportImportService extends ExportImportService {
        List<Long> exportIds;
        HttpServletResponse exportResponse;
        MultipartFile importFile;

        String importUser;

        @Override
        public void exportAssignments(List<Long> ids, HttpServletResponse response) {
            exportIds = ids;
            exportResponse = response;
        }

        @Override
        public com.cs.core.dto.ExpImpReport importAssignments(MultipartFile file, String user) {
            importFile = file;
            importUser = user;
            return com.cs.core.dto.ExpImpReport.builder().assignments(3).functionsImported(1).build();
        }
    }
}
