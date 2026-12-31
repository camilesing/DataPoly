// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.config;

import com.cs.common.consts.Constants;
import com.cs.common.consts.PermissionAction;
import com.cs.common.consts.PermissionModule;
import com.cs.common.dto.AccessToken;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.common.util.CacheUtils;
import com.cs.core.service.LoginSessionService;
import com.cs.core.service.SystemUserService;
import com.cs.manager.controller.AuthenticationController;
import com.cs.manager.exception.ExceptionController;
import com.cs.manager.security.RequireAdmin;
import com.cs.manager.security.RequirePermission;
import com.cs.manager.service.PermissionService;
import com.cs.persistence.dao.LoginTokenDao;
import com.cs.persistence.dao.SystemUserDao;
import com.cs.persistence.entity.LoginTokenEntity;
import com.cs.persistence.entity.SystemUserEntity;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import org.junit.After;
import org.junit.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;

/**
 * The manager's enforcement chain, built from the production {@link SecurityConfiguration} and
 * driven with MockMvc the way Boot drives it: a WebApplicationContext with Spring MVC — which is
 * what decides how {@code requestMatchers(String...)} is read — and the real
 * {@code springSecurityFilterChain} in front of the DispatcherServlet. Behind it stand fakes for
 * the two database gates (session rows, account rows) and a probe controller; {@code @EnableWebMvc}
 * is all the context needs besides the configuration class itself, so what is measured here is the
 * chain as the manager ships it, not a look-alike.
 */
public class SecurityFilterChainTest {

    private static final String TOKEN = "0123456789abcdef0123456789abcdef";
    private static final long TTL_SECONDS = 604800L;
    private static final String PROTECTED = "/probe/protected";
    private static final Pattern CODE = Pattern.compile("\"code\":(\\d+)");

    private final List<AnnotationConfigWebApplicationContext> contexts = new ArrayList<>();
    /** The chain under its shipped defaults (no property set); built on first use. */
    private Harness defaults;

    /** Spring MVC plus the production chain and the advice that maps method denials — nothing else. */
    @Configuration
    @EnableWebMvc
    @Import(SecurityConfiguration.class)
    static class MvcApp {

        @Bean
        ExceptionController exceptionController() {
            return new ExceptionController();
        }
    }

    /** {@link MvcApp} plus a probe controller standing in for the manager's endpoints. */
    @Configuration
    @Import(MvcApp.class)
    static class ChainApp {

        @Bean
        ProbeController probeController() {
            return new ProbeController();
        }
    }

    /** {@link MvcApp} plus the real login endpoint with its real guard, for the lockout-key tests. */
    @Configuration
    @Import(MvcApp.class)
    static class LoginApp {

        @Bean
        LoginGuard loginGuard() {
            return new LoginGuard();
        }

        @Bean
        AuthenticationController authenticationController() {
            return new AuthenticationController();
        }
    }

    @RestController
    static class ProbeController {

        @GetMapping(PROTECTED)
        public String protectedPath() {
            return "ok";
        }

        @PostMapping("/probe/echo")
        public String echo() {
            return "echo";
        }

        @GetMapping("/probe/who")
        public String who(jakarta.servlet.http.HttpServletRequest request) {
            return String.valueOf(request.getAttribute("username"));
        }

        @GetMapping("/probe/permission")
        @RequirePermission(module = PermissionModule.DATASOURCE, action = PermissionAction.C)
        public String permission() {
            return "permission-ok";
        }

        @GetMapping("/probe/admin")
        @RequireAdmin
        public String admin() {
            return "admin-ok";
        }

        @RequestMapping({"/user/login"})
        public String login() {
            return "login-probe";
        }

        /** Stands in for Boot's error page controller, which the container dispatches to after sendError. */
        @RequestMapping({"/error", "/error/**"})
        public String errorPage() {
            return "error-page";
        }

        @GetMapping("/probe/cached")
        public ResponseEntity<String> cached() {
            return ResponseEntity.ok().cacheControl(CacheControl.maxAge(60, TimeUnit.SECONDS)).body("cached");
        }
    }

    static class FakeTokenDao extends LoginTokenDao {
        private final Map<String, LoginTokenEntity> rows = new HashMap<>();

        @Override
        public LoginTokenEntity findByToken(String accessToken) {
            return rows.get(accessToken);
        }

        @Override
        public void insert(LoginTokenEntity loginToken) {
            rows.put(loginToken.getAccessToken(), loginToken);
        }

        @Override
        public void deleteByToken(String accessToken) {
            rows.remove(accessToken);
        }
    }

    static class FakeUserDao extends SystemUserDao {
        SystemUserEntity user;

        @Override
        public SystemUserEntity findByUsername(String username) {
            return user;
        }
    }

    /** The single judge, reduced to a switch: off denies every marked method, on lets them all through. */
    static class FakePermissionService extends PermissionService {
        boolean allow;

        @Override
        public void checkCurrent(PermissionModule module, PermissionAction action) {
            if (!allow) {
                throw new AuthorizationDeniedException("no permission " + module + "/" + action);
            }
        }

        @Override
        public void checkAdminCurrent() {
            if (!allow) {
                throw new AuthorizationDeniedException("admin only");
            }
        }
    }

    /** One booted context with its chain; the three gates are the fakes above. */
    static class Harness {
        final AnnotationConfigWebApplicationContext context = new AnnotationConfigWebApplicationContext();
        final FakeTokenDao tokenDao = new FakeTokenDao();
        final FakeUserDao userDao = new FakeUserDao();
        final FakePermissionService permissionService = new FakePermissionService();
        final LoginSessionService sessions = new LoginSessionService(tokenDao, LoginSessionService.DEFAULT_TTL_SECONDS);
        final SystemUserService userService = new SystemUserService() {
            @Override
            public AccessToken login(String username, String password) {
                throw new CommonException(ResponseErrorCode.ERROR_USER_PASSWORD_WRONG, "auth.login.failed");
            }
        };
        MockMvc mvc;

        Harness(Class<?> configuration, Map<String, Object> properties) {
            context.setServletContext(new MockServletContext());
            if (!properties.isEmpty()) {
                context.getEnvironment().getPropertySources()
                        .addFirst(new MapPropertySource("test", properties));
            }
            context.addBeanFactoryPostProcessor(factory -> {
                // Ready-made singletons: the fakes are handed over as they are, nothing is injected into them
                factory.registerSingleton("loginSessionService", sessions);
                factory.registerSingleton("systemUserDao", userDao);
                factory.registerSingleton("permissionService", permissionService);
                factory.registerSingleton("systemUserService", userService);
            });
            context.register(configuration);
            context.refresh();
            mvc = MockMvcBuilders.webAppContextSetup(context)
                    .addFilters(context.getBean("springSecurityFilterChain", Filter.class))
                    .build();
        }

        /** Gives the account {@code username} a live session and returns its bearer token. */
        String signIn(String username) {
            SystemUserEntity user = new SystemUserEntity();
            user.setUsername(username);
            user.setRole("USER");
            userDao.user = user;
            long now = System.currentTimeMillis() / 1000L;
            tokenDao.insert(LoginTokenEntity.builder()
                    .accessToken(TOKEN).username(username).createAt(now).expireAt(now + TTL_SECONDS).build());
            return TOKEN;
        }
    }

    private Harness chain(Map<String, Object> properties) {
        Harness harness = new Harness(ChainApp.class, properties);
        contexts.add(harness.context);
        return harness;
    }

    /** The chain behind the real login endpoint; every test here gets its own, with fresh lockout buckets. */
    private Harness loginChain(Map<String, Object> properties) {
        Harness harness = new Harness(LoginApp.class, properties);
        contexts.add(harness.context);
        return harness;
    }

    private Harness defaults() {
        if (null == defaults) {
            defaults = chain(Collections.emptyMap());
        }
        return defaults;
    }

    @After
    public void tearDown() {
        CacheUtils.clear();
        SecurityContextHolder.clearContext();
        for (AnnotationConfigWebApplicationContext context : contexts) {
            context.close();
        }
        contexts.clear();
        defaults = null;
    }

    // -----------------------------------------------------------------------------------------
    // authentication, the exempt list, dispatch types, statelessness
    // -----------------------------------------------------------------------------------------

    @Test
    public void anAnonymousCallOnAProtectedPathIsRefusedInTheResultEntityShape() throws Exception {
        MvcResult result = defaults().mvc.perform(get(PROTECTED)).andReturn();

        assertEquals(401, result.getResponse().getStatus());
        assertEquals("application/json;charset=UTF-8", result.getResponse().getContentType());
        assertEquals(401, codeOf(result));
    }

    @Test
    public void anUnknownTokenIsRefusedWithoutReachingTheHandler() throws Exception {
        Harness chain = defaults();

        MvcResult result = chain.mvc.perform(get(PROTECTED)
                .header("Authorization", "Bearer " + "ffffffffffffffffffffffffffffffff")).andReturn();

        assertEquals(401, result.getResponse().getStatus());
        assertEquals(401, codeOf(result));
    }

    @Test
    public void aValidSessionReachesTheHandlerAsItsAccount() throws Exception {
        Harness chain = defaults();
        String token = chain.signIn("test");

        MvcResult protectedResult = chain.mvc.perform(get(PROTECTED).header("Authorization", "Bearer " + token))
                .andReturn();
        MvcResult who = chain.mvc.perform(get("/probe/who").header("Authorization", "Bearer " + token)).andReturn();

        assertEquals(200, protectedResult.getResponse().getStatus());
        assertEquals("ok", protectedResult.getResponse().getContentAsString());
        assertEquals("test", who.getResponse().getContentAsString());
    }

    /**
     * The exempt list has one source and the chain is built from it: every pattern of the production
     * list must let an anonymous request through to MVC (which answers 404 where nothing is mapped
     * and the probe page where something is) — never the entry point's 401.
     */
    @Test
    public void everyPatternOfThePermitListPassesAnonymously() throws Exception {
        Harness chain = defaults();
        for (String pattern : SecurityConfiguration.PERMIT_ALL_PATTERNS) {
            String path = samplePathOf(pattern);
            MvcResult result = chain.mvc.perform(get(path)).andReturn();

            assertNotEquals("the chain must let " + pattern + " through, got " + result.getResponse().getStatus(),
                    401, result.getResponse().getStatus());
            assertFalse("the entry point answered " + pattern + ": " + result.getResponse().getContentAsString(),
                    result.getResponse().getContentAsString().contains("\"code\":401"));
        }
    }

    @Test
    public void preflightRequestsAreAnsweredByCorsNotByTheLoginGate() throws Exception {
        MvcResult result = defaults().mvc.perform(options(PROTECTED)).andReturn();

        assertNotEquals(401, result.getResponse().getStatus());
        assertEquals(200, result.getResponse().getStatus());
    }

    /** No CSRF token on a state-changing call, and no session ever created: the chain is stateless. */
    @Test
    public void theChainIsStatelessAndDoesNotAskForACsrfToken() throws Exception {
        Harness chain = defaults();
        String token = chain.signIn("test");

        MvcResult result = chain.mvc.perform(post("/probe/echo")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn();

        assertEquals(200, result.getResponse().getStatus());
        assertEquals("echo", result.getResponse().getContentAsString());
        assertNull("a session must never be created", result.getRequest().getSession(false));
    }

    // -----------------------------------------------------------------------------------------
    // /error: measured on this Spring Security line (MvcRequestMatcher = PathPattern semantics)
    // -----------------------------------------------------------------------------------------

    /**
     * The container re-dispatches to the error page after {@code sendError}, with DispatcherType.ERROR,
     * and Boot registers the security filter for that dispatch too — so {@code /error} has to pass
     * the chain on both dispatch types, or every such error would turn into the entry point's 401.
     */
    @Test
    public void theErrorPageIsPermittedOnRequestAndOnErrorDispatch() throws Exception {
        Harness chain = defaults();

        MvcResult plain = chain.mvc.perform(get("/error")).andReturn();
        MvcResult dispatched = chain.mvc.perform(get("/error").with(errorDispatch())).andReturn();

        assertEquals(200, plain.getResponse().getStatus());
        assertEquals("error-page", plain.getResponse().getContentAsString());
        assertEquals(200, dispatched.getResponse().getStatus());
        assertEquals("error-page", dispatched.getResponse().getContentAsString());
    }

    /**
     * {@code /error**} used to be the pattern. Measured on this Spring line, it meant "/error plus
     * anything else inside that one segment" to both consumers of the list — the chain's
     * MvcRequestMatcher and the token filter's AntPath skip list: the error page passed, siblings
     * such as {@code /errors} passed too, and {@code /error/<anything>} was refused with 401.
     * {@code /error} and {@code /error/**} now name the error page and its sub-paths exactly.
     */
    @Test
    public void errorSubPathsArePermittedLikeTheErrorPageItself() throws Exception {
        Harness chain = defaults();

        MvcResult sub = chain.mvc.perform(get("/error/anything")).andReturn();
        MvcResult deeper = chain.mvc.perform(get("/error/anything/more").with(errorDispatch())).andReturn();

        assertEquals(200, sub.getResponse().getStatus());
        assertEquals("error-page", sub.getResponse().getContentAsString());
        assertEquals(200, deeper.getResponse().getStatus());
    }

    @Test
    public void siblingPathsMerelyPrefixedErrorAreNoLongerPermitted() throws Exception {
        // not the error page: "/errors" and "/errorX" rode on the embedded ** of the former pattern
        Harness chain = defaults();

        assertEquals(401, chain.mvc.perform(get("/errors")).andReturn().getResponse().getStatus());
        assertEquals(401, chain.mvc.perform(get("/errorX")).andReturn().getResponse().getStatus());
    }

    /** A request whose TCP peer is {@code remoteAddr}: what the service sees behind no proxy, or behind one. */
    private static RequestPostProcessor peer(String remoteAddr) {
        return request -> {
            request.setRemoteAddr(remoteAddr);
            return request;
        };
    }

    /** A request as the container re-dispatches it to the error page after {@code sendError}. */
    private static RequestPostProcessor errorDispatch() {
        return request -> {
            request.setDispatcherType(DispatcherType.ERROR);
            return request;
        };
    }

    /** A concrete request path that the given permit pattern matches. */
    private static String samplePathOf(String pattern) {
        if (!pattern.endsWith("**")) {
            return pattern;
        }
        String stem = pattern.substring(0, pattern.length() - 2);
        return stem.endsWith("/") ? stem + "probe" : stem;
    }

    // -----------------------------------------------------------------------------------------
    // security headers
    // -----------------------------------------------------------------------------------------

    @Test
    public void responsesCarryTheDefaultSecurityHeaders() throws Exception {
        Harness chain = defaults();

        MvcResult page = chain.mvc.perform(get("/user/login")).andReturn();
        MvcResult refusal = chain.mvc.perform(get(PROTECTED)).andReturn();

        for (MvcResult result : new MvcResult[]{page, refusal}) {
            assertEquals("nosniff", result.getResponse().getHeader("X-Content-Type-Options"));
            assertEquals("DENY", result.getResponse().getHeader("X-Frame-Options"));
            assertTrue(String.valueOf(result.getResponse().getHeader("Cache-Control")),
                    String.valueOf(result.getResponse().getHeader("Cache-Control")).contains("no-store"));
            assertEquals("0", result.getResponse().getHeader("Expires"));
            assertEquals("no-cache", result.getResponse().getHeader("Pragma"));
        }
    }

    /** HSTS is only meaningful once the browser talks HTTPS; over plain HTTP the header must stay away. */
    @Test
    public void strictTransportSecurityIsSentOnHttpsRequestsOnly() throws Exception {
        Harness chain = defaults();

        MvcResult http = chain.mvc.perform(get("/user/login")).andReturn();
        MvcResult https = chain.mvc.perform(get("/user/login").secure(true)).andReturn();

        assertNull(http.getResponse().getHeader("Strict-Transport-Security"));
        assertTrue(String.valueOf(https.getResponse().getHeader("Strict-Transport-Security")),
                String.valueOf(https.getResponse().getHeader("Strict-Transport-Security")).startsWith("max-age="));
    }

    /**
     * The default cache writer states "do not store" on any response that carries no cache policy.
     * A handler that names its own policy keeps it: this is the seam a resource handler with a
     * Cache-Control would use, so the static assets are not condemned to be re-fetched forever.
     */
    @Test
    public void aResponseThatStatesItsOwnCachePolicyIsLeftAlone() throws Exception {
        Harness chain = defaults();
        String token = chain.signIn("test");

        MvcResult result = chain.mvc.perform(get("/probe/cached").header("Authorization", "Bearer " + token)).andReturn();

        assertEquals(200, result.getResponse().getStatus());
        assertEquals("max-age=60", result.getResponse().getHeader("Cache-Control"));
        assertNull(result.getResponse().getHeader("Pragma"));
    }

    // -----------------------------------------------------------------------------------------
    // CORS
    // -----------------------------------------------------------------------------------------

    private static final String FOREIGN_ORIGIN = "http://foreign.example";

    private static MockHttpServletRequestBuilder preflight(String path, String origin) {
        return options(path).header("Origin", origin)
                .header("Access-Control-Request-Method", "GET")
                .header("Access-Control-Request-Headers", "authorization,content-type");
    }

    /** The shipped default: no origin configured, so no origin is allowed — and the server says so. */
    @Test
    public void withoutConfiguredOriginsCrossOriginRequestsAreRejectedByTheCorsProcessor() throws Exception {
        Harness chain = chain(Collections.emptyMap());

        MvcResult preflightResult = chain.mvc.perform(preflight(PROTECTED, FOREIGN_ORIGIN)).andReturn();
        MvcResult actual = chain.mvc.perform(get(PROTECTED).header("Origin", FOREIGN_ORIGIN)).andReturn();

        assertEquals(403, preflightResult.getResponse().getStatus());
        assertEquals("Invalid CORS request", preflightResult.getResponse().getContentAsString());
        assertEquals("CORS must reject before the request is answered", 403, actual.getResponse().getStatus());
        assertEquals("Invalid CORS request", actual.getResponse().getContentAsString());
        assertNull(actual.getResponse().getHeader("Access-Control-Allow-Origin"));
    }

    /** Not a CORS request at all: same-origin calls reach the chain unchanged (here: its 401). */
    @Test
    public void sameOriginRequestsAreNotTouchedByCors() throws Exception {
        Harness chain = chain(Collections.emptyMap());
        String token = chain.signIn("test");

        MvcResult anonymous = chain.mvc.perform(get("http://localhost" + PROTECTED)
                .header("Origin", "http://localhost")).andReturn();
        MvcResult signedIn = chain.mvc.perform(get("http://localhost" + PROTECTED)
                .header("Origin", "http://localhost").header("Authorization", "Bearer " + token)).andReturn();

        assertEquals("the login gate, not CORS, answers an anonymous same-origin call",
                401, anonymous.getResponse().getStatus());
        assertEquals(200, signedIn.getResponse().getStatus());
    }

    @Test
    public void anExplicitWhitelistAllowsItsOriginsWithCredentials() throws Exception {
        Harness chain = chain(Collections.singletonMap("datapoly.cors.allowed-origins",
                "http://a.example, http://b.example"));

        MvcResult allowed = chain.mvc.perform(preflight(PROTECTED, "http://a.example")).andReturn();
        MvcResult refused = chain.mvc.perform(preflight(PROTECTED, FOREIGN_ORIGIN)).andReturn();

        assertEquals(200, allowed.getResponse().getStatus());
        assertEquals("http://a.example", allowed.getResponse().getHeader("Access-Control-Allow-Origin"));
        assertEquals("true", allowed.getResponse().getHeader("Access-Control-Allow-Credentials"));
        assertTrue(String.valueOf(allowed.getResponse().getHeader("Access-Control-Allow-Methods"))
                .contains("GET"));
        assertEquals(403, refused.getResponse().getStatus());
        assertNull(refused.getResponse().getHeader("Access-Control-Allow-Origin"));
    }

    /** {@code *} is still accepted, but it never carries credentials — a wildcard origin cannot be trusted with them. */
    @Test
    public void theWildcardOriginIsAllowedWithoutCredentials() throws Exception {
        Harness chain = chain(Collections.singletonMap("datapoly.cors.allowed-origins", "*"));

        MvcResult result = chain.mvc.perform(preflight(PROTECTED, FOREIGN_ORIGIN)).andReturn();

        assertEquals(200, result.getResponse().getStatus());
        assertEquals(FOREIGN_ORIGIN, result.getResponse().getHeader("Access-Control-Allow-Origin"));
        assertNull("a wildcard origin must never carry credentials",
                result.getResponse().getHeader("Access-Control-Allow-Credentials"));
    }

    // -----------------------------------------------------------------------------------------
    // the requirePermission advisor
    // -----------------------------------------------------------------------------------------

    @Test
    public void aMarkedMethodIsRefusedWith403WhileTheMatrixDeniesIt() throws Exception {
        Harness chain = defaults();
        String token = chain.signIn("test");
        chain.permissionService.allow = false;

        MvcResult permission = chain.mvc.perform(as(token, "/probe/permission")).andReturn();
        MvcResult admin = chain.mvc.perform(as(token, "/probe/admin")).andReturn();

        for (MvcResult result : new MvcResult[]{permission, admin}) {
            assertEquals(403, result.getResponse().getStatus());
            assertEquals(403, codeOf(result));
            assertFalse(result.getResponse().getContentAsString().contains("-ok"));
        }
        // the detail of the denial is the advice's (ExceptionController), which passes the exception message on
        assertTrue(permission.getResponse().getContentAsString().contains("no permission DATASOURCE/C"));
        assertTrue(admin.getResponse().getContentAsString().contains("admin only"));
    }

    @Test
    public void aMarkedMethodPassesOnceTheMatrixAllowsIt() throws Exception {
        Harness chain = defaults();
        String token = chain.signIn("test");
        chain.permissionService.allow = true;

        assertEquals("permission-ok", chain.mvc.perform(as(token, "/probe/permission"))
                .andReturn().getResponse().getContentAsString());
        assertEquals("admin-ok", chain.mvc.perform(as(token, "/probe/admin"))
                .andReturn().getResponse().getContentAsString());
    }

    @Test
    public void anAnonymousCallNeverReachesAMarkedMethod() throws Exception {
        Harness chain = defaults();
        chain.permissionService.allow = true;

        MvcResult result = chain.mvc.perform(get("/probe/permission")).andReturn();

        assertEquals("the login gate answers first", 401, result.getResponse().getStatus());
    }

    /** The advisor is pointcut-driven: an unmarked method of the very same bean is not advised at all. */
    @Test
    public void anUnmarkedMethodIsNotAdvised() throws Exception {
        Harness chain = defaults();
        String token = chain.signIn("test");
        chain.permissionService.allow = false;

        assertEquals("cached", chain.mvc.perform(get("/probe/cached")
                .header("Authorization", "Bearer " + token)).andReturn().getResponse().getContentAsString());
    }

    // -----------------------------------------------------------------------------------------
    // the login lockout behind a trusted proxy (the lockout key's address judge, end to end)
    // -----------------------------------------------------------------------------------------

    /** A password attempt on {@code /user/login}: peer {@code remoteAddr}, with the given client-IP header values. */
    private static MockHttpServletRequestBuilder attempt(String remoteAddr, String... clientIpHeaders) {
        MockHttpServletRequestBuilder builder = post("/user/login")
                .accept(MediaType.APPLICATION_JSON)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"admin\",\"password\":\"guess\"}")
                .with(peer(remoteAddr));
        for (String value : clientIpHeaders) {
            builder.header(Constants.REQUEST_HEADER_CLIENT_IP, value);
        }
        return builder;
    }

    private static final String GATEWAY = "10.9.9.9";

    @Test
    public void behindATrustedProxyTheLoginLockoutIsPerClient() throws Exception {
        Harness chain = loginChain(Collections.singletonMap("datapoly.security.trusted-proxy-cidrs", GATEWAY));

        for (int i = 0; i < 5; i++) {
            assertNotEquals(429, codeOf(chain.mvc.perform(attempt(GATEWAY, "203.0.113.5")).andReturn()));
        }
        assertEquals("the sixth failure of that client must hit the lockout",
                429, codeOf(chain.mvc.perform(attempt(GATEWAY, "203.0.113.5")).andReturn()));

        // the same username through the same gateway, another client: another bucket, the login is judged again
        MvcResult other = chain.mvc.perform(attempt(GATEWAY, "203.0.113.6")).andReturn();
        assertNotEquals(429, codeOf(other));
        assertEquals(ResponseErrorCode.ERROR_USER_PASSWORD_WRONG.getCode(), codeOf(other));
    }

    @Test
    public void aHeaderFromAPeerThatIsNoTrustedProxyDoesNotSplitTheLockout() throws Exception {
        // the list names another network: the gateway's address is not in it, so its header is a bare claim
        Harness chain = loginChain(Collections.singletonMap("datapoly.security.trusted-proxy-cidrs", "192.0.2.0/24"));

        for (int i = 0; i < 5; i++) {
            chain.mvc.perform(attempt(GATEWAY, "203.0.113." + (10 + i))).andReturn();
        }
        assertEquals("five failures of one peer lock that peer's bucket, whatever header it sends",
                429, codeOf(chain.mvc.perform(attempt(GATEWAY, "203.0.113.99")).andReturn()));
    }

    @Test
    public void withoutTrustedProxiesTheHeaderIsNeverRead() throws Exception {
        Harness chain = loginChain(Collections.emptyMap());

        for (int i = 0; i < 5; i++) {
            chain.mvc.perform(attempt(GATEWAY, "203.0.113." + (10 + i))).andReturn();
        }
        assertEquals("the shipped default: one bucket per peer, as before the property existed",
                429, codeOf(chain.mvc.perform(attempt(GATEWAY, "203.0.113.99")).andReturn()));
    }

    @Test
    public void aMalformedHeaderFallsBackToThePeerAddress() throws Exception {
        Harness chain = loginChain(Collections.singletonMap("datapoly.security.trusted-proxy-cidrs", GATEWAY));

        chain.mvc.perform(attempt(GATEWAY, "unknown")).andReturn();
        chain.mvc.perform(attempt(GATEWAY, "client.example")).andReturn();
        chain.mvc.perform(attempt(GATEWAY, "203.0.113.5:8080")).andReturn();
        chain.mvc.perform(attempt(GATEWAY, "203.0.113.5, 203.0.113.6")).andReturn();
        chain.mvc.perform(attempt(GATEWAY, "203.0.113.5", "203.0.113.6")).andReturn();

        // all five went into the peer's bucket: a sixth attempt of that peer (no header at all) finds it locked
        assertEquals(429, codeOf(chain.mvc.perform(attempt(GATEWAY)).andReturn()));
        // and none of them landed in a bucket of the value it claimed: a well-formed client address starts fresh
        assertNotEquals(429, codeOf(chain.mvc.perform(attempt(GATEWAY, "203.0.113.7")).andReturn()));
    }

    /** An authenticated GET of {@code path} that asks for the ResultEntity's JSON form. */
    private static MockHttpServletRequestBuilder as(String token, String path) {
        return get(path).header("Authorization", "Bearer " + token).accept(MediaType.APPLICATION_JSON);
    }

    private static int codeOf(MvcResult result) throws Exception {
        Matcher matcher = CODE.matcher(result.getResponse().getContentAsString());
        assertTrue("no ResultEntity code in: " + result.getResponse().getContentAsString(), matcher.find());
        return Integer.parseInt(matcher.group(1));
    }
}
