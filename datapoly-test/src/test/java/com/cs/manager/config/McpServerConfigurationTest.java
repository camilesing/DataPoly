// Use of this source code is governed by a BSD-style license
package com.cs.manager.config;

import cn.hutool.extra.spring.SpringUtil;
import com.cs.common.consts.Constants;
import com.cs.persistence.dao.McpClientDao;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.WebMvcSseServerAuthChecker;
import io.modelcontextprotocol.server.transport.WebMvcSseServerTransportProvider;
import io.modelcontextprotocol.server.transport.WebMvcStreamHttpServerProvider;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.RequestPath;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import jakarta.servlet.http.HttpServletRequest;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.Assert.*;

/**
 * Exercises the MCP server wiring factory methods directly: the token checkers of the data-tool
 * and the admin server (backed by a faked {@link McpClientDao} through SpringUtil), both transports
 * and the composite router functions they build — including what the two SSE endpoints answer a
 * caller without a valid token.
 */
public class McpServerConfigurationTest {

    /** The key of the version entry in {@code PomVersionUtils}' JVM-wide cache. */
    private static final String VERSION_CACHE_KEY = "version=";

    /** What the tests replace on the JVM level, put back after each of them. */
    private Object previousBeanFactory;
    private String previousProjectVersion;

    @Before
    public void rememberGlobals() throws Exception {
        java.lang.reflect.Field field = SpringUtil.class.getDeclaredField("beanFactory");
        field.setAccessible(true);
        previousBeanFactory = field.get(null);
        previousProjectVersion = projectVersionCache().get(VERSION_CACHE_KEY);
    }

    @After
    public void restoreGlobals() throws Exception {
        // the cache is static and the seeded version is a test value: left behind it decided the
        // version every later caller of PomVersionUtils in this JVM reported
        if (null == previousProjectVersion) {
            projectVersionCache().remove(VERSION_CACHE_KEY);
        } else {
            projectVersionCache().put(VERSION_CACHE_KEY, previousProjectVersion);
        }
        java.lang.reflect.Field field = SpringUtil.class.getDeclaredField("beanFactory");
        field.setAccessible(true);
        field.set(null, previousBeanFactory);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> projectVersionCache() throws Exception {
        java.lang.reflect.Field cacheField = com.cs.common.util.PomVersionUtils.class
                .getDeclaredField("persistCache");
        cacheField.setAccessible(true);
        return (Map<String, String>) cacheField.get(null);
    }

    private void installSpringUtil(Object... beans) throws Exception {
        Object beanFactory = Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{ConfigurableListableBeanFactory.class},
                (proxy, method, args) -> {
                    if ("getBean".equals(method.getName()) && args != null && args.length == 1
                            && args[0] instanceof Class) {
                        for (Object bean : beans) {
                            if (((Class<?>) args[0]).isInstance(bean)) {
                                return bean;
                            }
                        }
                        return null;
                    }
                    if ("hashCode".equals(method.getName())) {
                        return System.identityHashCode(proxy);
                    }
                    if ("equals".equals(method.getName())) {
                        return proxy == args[0];
                    }
                    if ("toString".equals(method.getName())) {
                        return "fake-bean-factory";
                    }
                    return null;
                });
        java.lang.reflect.Field field = SpringUtil.class.getDeclaredField("beanFactory");
        field.setAccessible(true);
        field.set(null, beanFactory);
    }

    @Test
    public void authCheckerValidatesAnyDataTokenAgainstClientDao() throws Exception {
        McpClientDao dao = new McpClientDao() {
            @Override
            public boolean existsAccessToken(String accessToken) {
                return "data-token".equals(accessToken);
            }
        };
        installSpringUtil(dao);

        WebMvcSseServerAuthChecker checker = new McpServerConfiguration().serverAuthChecker();

        assertEquals("token", checker.getTokenParamName());
        assertTrue(checker.checkTokenValid("data-token"));
        assertFalse(checker.checkTokenValid("other-token"));
    }

    /**
     * Seeds the version cache so mcpSyncServer's serverInfo lookup stays deterministic:
     * the live probe in PomVersionUtils is classpath-layout dependent (under surefire the
     * test-classes directory shadows the jar package lookup and the file branch throws).
     */
    private static void seedProjectVersion(String version) throws Exception {
        projectVersionCache().put(VERSION_CACHE_KEY, version);
    }

    @Test
    public void serverBeansWireTransportsAndRouter() throws Exception {
        seedProjectVersion("1.9.0-test");
        McpServerConfiguration configuration = new McpServerConfiguration();
        WebMvcSseServerAuthChecker checker = configuration.serverAuthChecker();

        WebMvcSseServerTransportProvider sseProvider = configuration.webMvcSseServerTransportProvider(checker);
        assertNotNull(sseProvider);
        assertNotNull(sseProvider.getRouterFunction());

        McpSyncServer syncServer = configuration.mcpSyncServer(sseProvider);
        assertNotNull(syncServer);
        assertTrue("fresh server must expose no tools", syncServer.listTool().isEmpty());

        WebMvcStreamHttpServerProvider streamProvider =
                configuration.webMvcStreamHttpServerProvider(checker, syncServer);
        assertNotNull(streamProvider);

        RouterFunction<ServerResponse> router = configuration.routerFunction(sseProvider, streamProvider);
        assertNotNull(router);
    }

    // ------------------------------------------------------------------
    // The SSE endpoints and the token they are opened with
    // ------------------------------------------------------------------

    /** The admin server's checker follows the manage flag and nothing else about the token. */
    @Test
    public void adminAuthCheckerRequiresTheManageFlag() throws Exception {
        Map<String, Boolean> tokens = new HashMap<>();
        tokens.put("data-token", false);
        tokens.put("manage-token", true);
        installSpringUtil(clientDao(tokens));

        WebMvcSseServerAuthChecker checker = new McpAdminServerConfiguration().mcpAdminAuthChecker();

        assertEquals("token", checker.getTokenParamName());
        assertFalse("a data token is not an admin token", checker.checkTokenValid("data-token"));
        assertFalse(checker.checkTokenValid("other-token"));
        assertTrue(checker.checkTokenValid("manage-token"));

        // the flag is read on every check, like the token itself
        tokens.put("manage-token", false);
        assertFalse(checker.checkTokenValid("manage-token"));
    }

    /**
     * The two SSE endpoints as the configurations wire them, reached through the composite router
     * functions: a missing, wrong or revoked token is refused with 401 instead of the 400 the
     * transport used to answer, and the admin endpoint refuses a token that is only a valid data
     * token — or one that just lost its manage flag.
     */
    @Test
    public void sseEndpointsRefuseAMissingWrongOrRevokedTokenWith401() throws Exception {
        seedProjectVersion("1.9.0-test");
        Map<String, Boolean> tokens = new HashMap<>();
        tokens.put("data-token", false);
        tokens.put("revoked-token", false);
        tokens.put("manage-token", true);
        installSpringUtil(clientDao(tokens));

        McpServerConfiguration data = new McpServerConfiguration();
        WebMvcSseServerAuthChecker dataChecker = data.serverAuthChecker();
        WebMvcSseServerTransportProvider dataSse = data.webMvcSseServerTransportProvider(dataChecker);
        RouterFunction<ServerResponse> dataRouter = data.routerFunction(dataSse,
                data.webMvcStreamHttpServerProvider(dataChecker, data.mcpSyncServer(dataSse)));

        assertEquals(401, sseConnect(dataRouter, Constants.DEFAULT_SSE_ENDPOINT, null).statusCode().value());
        assertEquals(401, sseConnect(dataRouter, Constants.DEFAULT_SSE_ENDPOINT, "wrong-token").statusCode().value());
        tokens.remove("revoked-token");
        assertEquals(401, sseConnect(dataRouter, Constants.DEFAULT_SSE_ENDPOINT, "revoked-token").statusCode().value());
        assertEquals(200, sseConnect(dataRouter, Constants.DEFAULT_SSE_ENDPOINT, "data-token").statusCode().value());

        McpAdminServerConfiguration admin = new McpAdminServerConfiguration();
        WebMvcSseServerAuthChecker adminChecker = admin.mcpAdminAuthChecker();
        WebMvcSseServerTransportProvider adminSse = admin.mcpAdminSseTransportProvider(adminChecker);
        RouterFunction<ServerResponse> adminRouter = admin.mcpAdminRouterFunction(adminSse,
                admin.mcpAdminStreamHttpServerProvider(adminChecker, admin.mcpAdminSyncServer(adminSse)));

        assertEquals(401, sseConnect(adminRouter, Constants.ADMIN_SSE_ENDPOINT, null).statusCode().value());
        assertEquals("a data token must not open the admin endpoint", 401,
                sseConnect(adminRouter, Constants.ADMIN_SSE_ENDPOINT, "data-token").statusCode().value());
        assertEquals(200, sseConnect(adminRouter, Constants.ADMIN_SSE_ENDPOINT, "manage-token").statusCode().value());
        tokens.put("manage-token", false);
        assertEquals(401, sseConnect(adminRouter, Constants.ADMIN_SSE_ENDPOINT, "manage-token").statusCode().value());
    }

    /** The client table as the two checkers read it: token to manage flag; a test edits it like an administrator would. */
    private static McpClientDao clientDao(Map<String, Boolean> tokenToManage) {
        return new McpClientDao() {
            @Override
            public boolean existsAccessToken(String accessToken) {
                return tokenToManage.containsKey(accessToken);
            }

            @Override
            public boolean existsManageAccessToken(String accessToken) {
                return Boolean.TRUE.equals(tokenToManage.get(accessToken));
            }
        };
    }

    /**
     * A GET to one of the SSE endpoints, routed by the real router function the way MVC routes it.
     * The fake request only opens the stream, so no session comes out of it.
     */
    private static ServerResponse sseConnect(RouterFunction<ServerResponse> router, String path, String token)
            throws Exception {
        Map<String, String> params = new HashMap<>();
        if (null != token) {
            params.put(Constants.DEFAULT_MCP_TOKEN_PRAM_NAME, token);
        }
        Map<String, Object> attributes = new HashMap<>();
        // what the method predicate consults to recognise a CORS pre-flight: the method, one header
        HttpServletRequest servletRequest = (HttpServletRequest) Proxy.newProxyInstance(
                McpServerConfigurationTest.class.getClassLoader(), new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> "getMethod".equals(method.getName()) ? "GET" : null);
        ServerRequest request = (ServerRequest) Proxy.newProxyInstance(
                McpServerConfigurationTest.class.getClassLoader(), new Class<?>[]{ServerRequest.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "method":
                            return HttpMethod.GET;
                        case "servletRequest":
                            return servletRequest;
                        case "requestPath":
                            return RequestPath.parse(path, "");
                        case "pathVariables":
                            return Collections.emptyMap();
                        case "attributes":
                            return attributes;
                        case "attribute":
                            return Optional.ofNullable(attributes.get((String) args[0]));
                        case "param":
                            return Optional.ofNullable(params.get((String) args[0]));
                        case "params":
                            MultiValueMap<String, String> allParams = new LinkedMultiValueMap<>();
                            params.forEach(allParams::add);
                            return allParams;
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        case "toString":
                            return "fake-request GET " + path;
                        default:
                            return null;
                    }
                });
        return router.route(request)
                .orElseThrow(() -> new AssertionError("no endpoint answers " + path))
                .handle(request);
    }
}
