// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.controller;

import com.cs.common.consts.PermissionAction;
import com.cs.common.consts.PermissionModule;
import com.cs.common.dto.ResultEntity;
import com.cs.core.dto.ScriptFunctionResponse;
import com.cs.core.dto.ScriptFunctionSaveRequest;
import com.cs.core.service.ScriptFunctionService;
import com.cs.manager.security.RequirePermission;
import com.cs.core.datatask.DataTaskTestSupport;
import org.junit.Before;
import org.junit.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

/** The script function endpoints (D3): every one behind its cell of SCRIPT_FUNCTION, the caller's name reaching the service. */
public class ScriptFunctionControllerTest {

    private StubService service;
    private ScriptFunctionController controller;

    @Before
    public void wire() {
        service = new StubService();
        controller = new ScriptFunctionController();
        DataTaskTestSupport.setField(controller, "scriptFunctionService", service);
    }

    @Test
    public void everyEndpointSitsInItsOwnCellOfTheMatrix() throws Exception {
        assertCell("list", PostMapping.class, PermissionAction.R);
        assertCell("detail", GetMapping.class, PermissionAction.R);
        assertCell("usages", GetMapping.class, PermissionAction.R);
        assertCell("validate", PostMapping.class, PermissionAction.R);
        assertCell("create", PostMapping.class, PermissionAction.C);
        assertCell("update", PostMapping.class, PermissionAction.U);
        assertCell("delete", DeleteMapping.class, PermissionAction.D);
        // nothing is administrator-only: a function is the API module's to edit, through the matrix
        for (Method method : ScriptFunctionController.class.getDeclaredMethods()) {
            assertNull(method.getName(), method.getAnnotation(com.cs.manager.security.RequireAdmin.class));
        }
    }

    private void assertCell(String name, Class<? extends java.lang.annotation.Annotation> mapping, PermissionAction action) throws Exception {
        Method method = null;
        for (Method candidate : ScriptFunctionController.class.getDeclaredMethods()) {
            if (candidate.getName().equals(name) && candidate.isAnnotationPresent(mapping)) {
                method = candidate;
            }
        }
        assertNotNull(name, method);
        RequirePermission mark = method.getAnnotation(RequirePermission.class);
        assertNotNull(name, mark);
        assertEquals(name, PermissionModule.SCRIPT_FUNCTION, mark.module());
        assertEquals(name, action, mark.action());
    }

    @Test
    public void createAndUpdateHandTheCallersNameOver() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute("username", "alice");
        ScriptFunctionSaveRequest save = new ScriptFunctionSaveRequest();
        save.setName("double");
        ResultEntity created = controller.create(save, request);
        assertEquals(Long.valueOf(10L), (Long) created.getData());
        assertEquals("alice", service.createdUser);
        save.setId(10L);
        controller.update(save, request);
        assertEquals("alice", service.updatedUser);
        // a caller without a name attribute: null, never a blank
        controller.create(save, new MockHttpServletRequest());
        assertNull(service.createdUser);
    }

    @Test
    public void readsDelegateAndDeleteGoesThrough() {
        assertEquals("detail", ((ScriptFunctionResponse) controller.detail(1L).getData()).getName());
        assertEquals(2, ((List<?>) controller.usages(1L).getData()).size());
        List<com.cs.core.dto.ScriptDiagnostic> diagnostics = (List<com.cs.core.dto.ScriptDiagnostic>) controller.validate("return System.exit(0)").getData();
        assertEquals("one diagnostic", diagnostics.get(0).getMessage());
        controller.delete(1L);
        assertEquals(Long.valueOf(1L), service.deleted);
    }

    private static class StubService extends ScriptFunctionService {
        String createdUser;
        String updatedUser;
        Long deleted;

        @Override
        public Long create(ScriptFunctionSaveRequest request, String user) {
            createdUser = user;
            return 10L;
        }

        @Override
        public void update(ScriptFunctionSaveRequest request, String user) {
            updatedUser = user;
        }

        @Override
        public void delete(Long id) {
            deleted = id;
        }

        @Override
        public ScriptFunctionResponse detail(Long id) {
            return ScriptFunctionResponse.builder().name("detail").build();
        }

        @Override
        public List<com.cs.core.dto.ScriptFunctionUsageResponse> usages(Long id) {
            return Arrays.asList(new com.cs.core.dto.ScriptFunctionUsageResponse(), new com.cs.core.dto.ScriptFunctionUsageResponse());
        }

        @Override
        public List<com.cs.core.dto.ScriptDiagnostic> validateScript(String script) {
            return Arrays.asList(com.cs.core.dto.ScriptDiagnostic.builder().message("one diagnostic").build());
        }
    }
}
