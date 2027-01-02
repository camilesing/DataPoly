// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.controller;

import com.cs.common.consts.PermissionAction;
import com.cs.common.consts.PermissionModule;
import com.cs.core.dto.DataTaskEnumRefreshRequest;
import com.cs.core.dto.EntitySearchRequest;
import com.cs.core.dto.McpToolSaveRequest;
import com.cs.manager.security.RequireAdmin;
import com.cs.manager.security.RequirePermission;
import org.junit.Assert;
import org.junit.Test;

import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.stereotype.Controller;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The machine-checked half of the permission convention: every manager endpoint must carry a
 * security mark ({@code @RequirePermission} for the matrix, {@code @RequireAdmin} for the
 * hardcoded admin-only set) or appear in the explicit self-service/permitAll allowlist below —
 * so a newly added endpoint fails this test until someone decides its permission cell. That
 * decision is meant to be deliberate, never inherited from "forgot to annotate".
 *
 * <p>What counts as "every" is not trusted to a hand-kept list: the controllers are taken from
 * the classpath, and the endpoints from the whole type hierarchy the way Spring's handler
 * mapping does, so nothing escapes the check by being new, inherited or overloaded.
 */
public class ControllerPermissionContractTest {

    /** The one package manager controllers live in. */
    private static final String CONTROLLER_PACKAGE = "com.cs.manager.controller";

    /** Endpoints that authenticate differently or act only on the caller's own account. */
    private static final Set<String> ALLOWED_UNMARKED = new HashSet<>(Arrays.asList(
            "AliveHealthController#getProjectVersion",   // health probe, permitAll in the chain
            "AuthenticationController#login",            // the credential exchange itself
            "AuthenticationController#logout",           // self-service
            "SystemUserController#getUserById",          // self-service detail lookups
            "SystemUserController#getUserByName",
            "SystemUserController#changeOwnPassword",    // own password only
            "SystemUserController#selfPermissions",       // own effective matrix
            // the SSE stream of a debug trace (round 3, C3): permitAll in the chain because an EventSource cannot
            // carry the session token; a one-shot ticket (POST …/events/ticket under API:X) is its authentication
            "ApiAssignmentController#debugSessionStream"));

    private static final Class<?>[] CONTROLLERS = {
            AliveHealthController.class,
            ApiAssignmentController.class,
            ApiGroupController.class,
            ApiModuleController.class,
            AppClientController.class,
            AuthenticationController.class,
            DataSourceController.class,
            DataTaskController.class,
            DataTaskEnumController.class,
            FirewallController.class,
            McpClientController.class,
            McpToolController.class,
            NodeController.class,
            ScriptFunctionController.class,
            ScriptTemplateController.class,
            OverviewController.class,
            SystemParamController.class,
            SystemUserController.class,
            UnifyAlarmController.class,
            VersionCommitController.class,
    };

    @Test
    public void everyEndpointCarriesAPermissionMarkOrIsExplicitlyAllowlisted() {
        Set<String> unmarked = new TreeSet<>();
        for (Class<?> controller : CONTROLLERS) {
            for (Method endpoint : endpointsOf(controller)) {
                String id = idOf(controller, endpoint);
                if (endpoint.getAnnotation(RequirePermission.class) == null
                        && endpoint.getAnnotation(RequireAdmin.class) == null
                        && !ALLOWED_UNMARKED.contains(id)) {
                    unmarked.add(id);
                }
            }
        }
        Assert.assertTrue("Endpoints without a permission mark (annotate them or extend the "
                + "allowlist deliberately): " + unmarked, unmarked.isEmpty());
    }

    /**
     * The registry above is kept by hand, and the mark check only ever looks at what it lists: a
     * controller that was simply never added to it kept every endpoint unmarked and this class
     * stayed green. The classpath is the authority here — every controller of the package must be
     * registered, and nothing stale may linger in the registry either.
     */
    @Test
    public void everyControllerOnTheClasspathIsInTheRegistry() {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Controller.class));
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));

        Set<Class<?>> registered = new HashSet<>(Arrays.asList(CONTROLLERS));
        Set<Class<?>> found = new HashSet<>();
        for (BeanDefinition definition : scanner.findCandidateComponents(CONTROLLER_PACKAGE)) {
            found.add(ClassUtils.resolveClassName(definition.getBeanClassName(), getClass().getClassLoader()));
        }

        Set<String> notRegistered = new TreeSet<>();
        for (Class<?> controller : found) {
            if (!registered.contains(controller)) {
                notRegistered.add(controller.getName());
            }
        }
        Assert.assertTrue("Controllers missing from CONTROLLERS, so their endpoints are never "
                + "checked for a permission mark: " + notRegistered, notRegistered.isEmpty());

        Set<String> noLongerThere = new TreeSet<>();
        for (Class<?> controller : registered) {
            if (!found.contains(controller)) {
                noLongerThere.add(controller.getName());
            }
        }
        Assert.assertTrue("Registered classes that are no longer controllers of " + CONTROLLER_PACKAGE
                + ": " + noLongerThere, noLongerThere.isEmpty());
    }

    /**
     * The allowlist matches on the bare method name: an overload of an allowlisted endpoint would
     * ride on the same entry, and a name whose endpoint was renamed or removed is a free pass
     * nobody maintains any more. Each entry has to name exactly one endpoint.
     */
    @Test
    public void everyAllowlistedIdNamesExactlyOneEndpoint() {
        Map<String, Integer> endpointsPerId = new LinkedHashMap<>();
        for (Class<?> controller : CONTROLLERS) {
            for (Method endpoint : endpointsOf(controller)) {
                endpointsPerId.merge(idOf(controller, endpoint), 1, Integer::sum);
            }
        }
        for (String allowed : new TreeSet<>(ALLOWED_UNMARKED)) {
            Assert.assertEquals("Allowlisted id must name exactly one endpoint (neither an "
                    + "overload nor a stale entry): " + allowed, Integer.valueOf(1), endpointsPerId.get(allowed));
        }
    }

    /**
     * Spring maps a method from the annotation on it — however that annotation is composed — and
     * also when the mapping sits on a superclass or interface method the controller overrides. The
     * endpoint discovery must see all three, or such a method would be an unguarded hole.
     */
    @Test
    public void endpointsIncludeComposedMappingsAndThoseDeclaredOnBaseTypes() {
        Map<String, Method> endpoints = endpointsByKey(InheritingEndpoints.class);

        Assert.assertEquals(new TreeSet<>(Arrays.asList("fromBase", "fromContract", "composed", "own")),
                endpoints.keySet());
        // each one reported as the controller's own method — the override where there is one,
        // which is what the advisor intercepts — and only once
        Assert.assertEquals(InheritingEndpoints.class, endpoints.get("fromContract").getDeclaringClass());
        Assert.assertEquals(BaseWithEndpoint.class, endpoints.get("fromBase").getDeclaringClass());
    }

    private static Map<String, Method> endpointsByKey(Class<?> controller) {
        Map<String, Method> byKey = new LinkedHashMap<>();
        for (Method endpoint : endpointsOf(controller)) {
            byKey.put(endpoint.getName(), endpoint);
        }
        return byKey;
    }

    @Test
    public void enumRefreshIsAdminOnly() throws Exception {
        // the refresh reads a business datasource: admin-only by design, deliberately not a
        // matrix cell (a granted USER must not run statements against business datasources)
        Method refresh = DataTaskEnumController.class.getMethod("refresh", DataTaskEnumRefreshRequest.class);
        Assert.assertNotNull(refresh.getAnnotation(RequireAdmin.class));
        Assert.assertNull(refresh.getAnnotation(RequirePermission.class));
    }

    /**
     * Registering or re-pointing an MCP tool is admin-only: the tool then runs with EVERY data MCP
     * token through /mcp, so the MCP_TOOL create/update cells must not be matrix grants. Deleting
     * and listing stay matrix cells (D and R) — the mark is moved, the module is not retired.
     */
    @Test
    public void mcpToolCreateAndUpdateAreAdminOnlyWhileDeleteAndListKeepTheirCells() throws Exception {
        Method create = McpToolController.class.getMethod("create", McpToolSaveRequest.class);
        Assert.assertNotNull(create.getAnnotation(RequireAdmin.class));
        Assert.assertNull(create.getAnnotation(RequirePermission.class));

        Method update = McpToolController.class.getMethod("update", McpToolSaveRequest.class);
        Assert.assertNotNull(update.getAnnotation(RequireAdmin.class));
        Assert.assertNull(update.getAnnotation(RequirePermission.class));

        Method delete = McpToolController.class.getMethod("delete", Long.class);
        Assert.assertNull(delete.getAnnotation(RequireAdmin.class));
        Assert.assertEquals(PermissionModule.MCP_TOOL, delete.getAnnotation(RequirePermission.class).module());
        Assert.assertEquals(PermissionAction.D, delete.getAnnotation(RequirePermission.class).action());

        Method listAll = McpToolController.class.getMethod("listAll", EntitySearchRequest.class);
        Assert.assertNull(listAll.getAnnotation(RequireAdmin.class));
        Assert.assertEquals(PermissionModule.MCP_TOOL, listAll.getAnnotation(RequirePermission.class).module());
        Assert.assertEquals(PermissionAction.R, listAll.getAnnotation(RequirePermission.class).action());
    }

    private static String idOf(Class<?> controller, Method endpoint) {
        return controller.getSimpleName() + "#" + endpoint.getName();
    }

    /**
     * Every method Spring's RequestMappingHandlerMapping maps for the controller: the mapping
     * annotation may be composed ({@code @GetMapping} is one itself), and it may sit on a method
     * of a superclass or an interface — the handler mapping walks the whole type hierarchy, so the
     * check does too. Each endpoint is reported once, as the controller's most specific method.
     */
    private static List<Method> endpointsOf(Class<?> controller) {
        Map<Method, Boolean> endpoints = new LinkedHashMap<>();
        Deque<Class<?>> types = new ArrayDeque<>();
        types.add(controller);
        Set<Class<?>> visited = new HashSet<>();
        for (Class<?> type; (type = types.poll()) != null; ) {
            if (!visited.add(type)) {
                continue;
            }
            for (Method declared : type.getDeclaredMethods()) {
                if (AnnotatedElementUtils.hasAnnotation(declared, RequestMapping.class)) {
                    Method specific = ReflectionUtils.findMethod(controller, declared.getName(),
                            declared.getParameterTypes());
                    endpoints.put(null == specific ? declared : specific, Boolean.TRUE);
                }
            }
            if (null != type.getSuperclass()) {
                types.add(type.getSuperclass());
            }
            types.addAll(Arrays.asList(type.getInterfaces()));
        }
        return new ArrayList<>(endpoints.keySet());
    }

    /* Fixtures for the discovery above: plain types, deliberately no Spring stereotype, so that
       the classpath scan does not mistake them for controllers of the package. */

    /** A composed mapping annotation: meta-annotated with @RequestMapping, like @GetMapping is. */
    @Target(ElementType.METHOD)
    @Retention(RetentionPolicy.RUNTIME)
    @RequestMapping(method = RequestMethod.GET)
    public @interface ComposedGet {
        String value() default "";
    }

    public abstract static class BaseWithEndpoint {

        @GetMapping("/base")
        public String fromBase() {
            return "base";
        }

        public String helperThatIsNoEndpoint() {
            return "helper";
        }
    }

    public interface ContractWithEndpoint {

        @PostMapping("/contract")
        String fromContract();
    }

    public static class InheritingEndpoints extends BaseWithEndpoint implements ContractWithEndpoint {

        @Override
        public String fromContract() {
            return "contract";
        }

        @ComposedGet("/composed")
        public String composed() {
            return "composed";
        }

        @PatchMapping("/own")
        public String own() {
            return "own";
        }
    }
}
