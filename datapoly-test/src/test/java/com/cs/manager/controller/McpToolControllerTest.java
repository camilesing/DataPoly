// Use of this source code is governed by a BSD-style license
package com.cs.manager.controller;

import com.cs.common.consts.PermissionModule;
import com.cs.common.consts.UserRole;
import com.cs.common.dto.PageResult;
import com.cs.common.dto.ResultEntity;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.core.dto.EntitySearchRequest;
import com.cs.core.dto.McpToolResponse;
import com.cs.core.dto.McpToolSaveRequest;
import com.cs.manager.config.SecurityConfiguration;
import com.cs.manager.exception.ExceptionController;
import com.cs.manager.service.McpManageService;
import com.cs.manager.service.PermissionService;
import com.cs.persistence.dao.UserPermissionDao;
import com.cs.persistence.entity.UserPermissionEntity;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/**
 * MCP tool management endpoints are thin delegations over {@link McpManageService}.
 *
 * <p>Creating and modifying a tool is administrator-only (MCP security review, decision B): a tool
 * is callable through {@code /mcp} with every data token, so the MCP_TOOL create/update cells must
 * not let a USER register one. Those tests drive the controller through the existing method advisor
 * — the real one {@link SecurityConfiguration} registers, with the real {@link PermissionService}
 * as judge on fake matrix rows — the way Spring's auto-proxying wraps it at runtime.
 */
public class McpToolControllerTest {

    private StubMcpManageService service;
    private McpToolController controller;

    @Before
    public void setUp() {
        SecurityContextHolder.clearContext();
        service = new StubMcpManageService();
        controller = new McpToolController();
        DataTaskTestSupport.setField(controller, "mcpManageService", service);
    }

    @After
    public void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    public void createDelegatesRequest() {
        McpToolSaveRequest request = new McpToolSaveRequest();
        ResultEntity result = controller.create(request);
        assertSame(request, service.createToolRequest);
        assertEquals(Integer.valueOf(0), result.getCode());
    }

    @Test
    public void updateDelegatesRequest() {
        McpToolSaveRequest request = new McpToolSaveRequest();
        ResultEntity result = controller.update(request);
        assertSame(request, service.updateToolRequest);
        assertEquals(Integer.valueOf(0), result.getCode());
    }

    @Test
    public void deleteDelegatesId() {
        ResultEntity result = controller.delete(2L);
        assertEquals(Long.valueOf(2L), service.deletedToolId);
        assertEquals(Integer.valueOf(0), result.getCode());
    }

    @Test
    public void listAllDelegatesSearchRequest() {
        PageResult<McpToolResponse> page = new PageResult<>();
        service.listToolResult = page;
        EntitySearchRequest request = new EntitySearchRequest();
        assertSame(page, controller.listAll(request));
        assertSame(request, service.listToolRequest);
    }

    // ------------------------------------------------------------------
    // Creating and modifying a tool is administrator-only
    // ------------------------------------------------------------------

    /**
     * A USER holding every MCP_TOOL cell — C and U included — is stopped by the advisor before the
     * service is reached, and the denial is the one {@link ExceptionController} answers with 403.
     */
    @Test
    public void createAndUpdateRefuseAUserEvenWithTheMatrixCellsGranted() throws Exception {
        McpToolController advised = advised(user("alice"), "R,C,U,D");
        McpToolSaveRequest request = new McpToolSaveRequest();

        AccessDeniedException onCreate = assertThrows(AccessDeniedException.class, () -> advised.create(request));
        AccessDeniedException onUpdate = assertThrows(AccessDeniedException.class, () -> advised.update(request));

        assertEquals(HttpStatus.FORBIDDEN, statusAnsweredTo(onCreate));
        assertEquals(HttpStatus.FORBIDDEN, statusAnsweredTo(onUpdate));
        assertNull("create must not reach the service", service.createToolRequest);
        assertNull("update must not reach the service", service.updateToolRequest);
    }

    @Test
    public void createAndUpdateStillDelegateForAnAdmin() throws Exception {
        McpToolController advised = advised(admin("boss"), "R");

        advised.create(new McpToolSaveRequest());
        advised.update(new McpToolSaveRequest());

        assertNotNull(service.createToolRequest);
        assertNotNull(service.updateToolRequest);
    }

    /** Deleting and listing keep their matrix cells: D grants the delete, the default read-only row does not. */
    @Test
    public void deleteAndListStayWithTheMatrix() throws Exception {
        McpToolController holder = advised(user("alice"), "R,D");
        holder.delete(2L);
        holder.listAll(new EntitySearchRequest());
        assertEquals(Long.valueOf(2L), service.deletedToolId);

        service.deletedToolId = null;
        McpToolController readOnly = advised(user("bob"), "R");
        assertThrows(AccessDeniedException.class, () -> readOnly.delete(3L));
        readOnly.listAll(new EntitySearchRequest());
        assertNull("a USER without D must not delete", service.deletedToolId);
    }

    /** An anonymous caller is refused the two write endpoints as well. */
    @Test
    public void createAndUpdateWithoutASessionAreRefused() {
        McpToolController advised = advised(null, "R,C,U,D");

        assertThrows(AccessDeniedException.class, () -> advised.create(new McpToolSaveRequest()));
        assertThrows(AccessDeniedException.class, () -> advised.update(new McpToolSaveRequest()));
        assertNull(service.createToolRequest);
    }

    /**
     * The controller behind the advisor every controller method carrying a security mark gets in the
     * running manager, with the single judge on one MCP_TOOL matrix row of the signed-in user.
     */
    private McpToolController advised(Authentication authentication, String mcpToolActions) {
        SecurityContextHolder.getContext().setAuthentication(authentication);
        UserPermissionEntity row = UserPermissionEntity.builder()
                .module(PermissionModule.MCP_TOOL.name())
                .actions(mcpToolActions)
                .createAt(0L)
                .build();
        UserPermissionDao permissionDao = new UserPermissionDao() {
            @Override
            public UserPermissionEntity findByUsernameAndModule(String username, String module) {
                return PermissionModule.MCP_TOOL.name().equals(module) ? row : null;
            }

            @Override
            public List<UserPermissionEntity> findByUsername(String username) {
                return Collections.singletonList(row);
            }
        };
        PermissionService permissionService = new PermissionService();
        DataTaskTestSupport.setField(permissionService, "userPermissionDao", permissionDao);

        ProxyFactory factory = new ProxyFactory(controller);
        factory.addAdvisor(SecurityConfiguration.requirePermissionAdvisor(permissionService));
        return (McpToolController) factory.getProxy();
    }

    /** What the manager answers for such a denial: the 403 of the advice with the status mapping on. */
    private static HttpStatusCode statusAnsweredTo(AccessDeniedException denied) throws Exception {
        ExceptionController advice = new ExceptionController();
        Field flag = ExceptionController.class.getDeclaredField("httpStatusMappingEnabled");
        flag.setAccessible(true);
        flag.set(advice, true);

        ResponseEntity<ResultEntity> response = advice.accessDeniedException(denied);

        assertEquals(Integer.valueOf(ResponseErrorCode.ERROR_ACCESS_FORBIDDEN.getCode()),
                response.getBody().getCode());
        return response.getStatusCode();
    }

    private static Authentication user(String username) {
        return UsernamePasswordAuthenticationToken.authenticated(username, "token",
                List.of(new SimpleGrantedAuthority(UserRole.USER.authority())));
    }

    private static Authentication admin(String username) {
        return UsernamePasswordAuthenticationToken.authenticated(username, "token",
                List.of(new SimpleGrantedAuthority(UserRole.ADMIN.authority())));
    }

    private static class StubMcpManageService extends McpManageService {
        PageResult<McpToolResponse> listToolResult = new PageResult<>();

        McpToolSaveRequest createToolRequest;
        McpToolSaveRequest updateToolRequest;
        Long deletedToolId;
        EntitySearchRequest listToolRequest;

        @Override
        public void createTool(McpToolSaveRequest request) {
            createToolRequest = request;
        }

        @Override
        public void updateTool(McpToolSaveRequest request) {
            updateToolRequest = request;
        }

        @Override
        public void deleteTool(Long id) {
            deletedToolId = id;
        }

        @Override
        public PageResult<McpToolResponse> listToolAll(EntitySearchRequest request) {
            listToolRequest = request;
            return listToolResult;
        }
    }
}
