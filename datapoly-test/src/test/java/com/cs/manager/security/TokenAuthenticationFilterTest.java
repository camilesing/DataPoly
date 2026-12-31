// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.security;

import com.cs.common.util.CacheUtils;
import com.cs.core.service.LoginSessionService;
import com.cs.manager.config.SecurityConfiguration;
import com.cs.persistence.dao.LoginTokenDao;
import com.cs.persistence.dao.SystemUserDao;
import com.cs.persistence.entity.LoginTokenEntity;
import com.cs.persistence.entity.SystemUserEntity;
import com.cs.testing.ServletTestSupport;
import org.junit.*;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Token gate of the manager (filter-chain edition), exercised with mock requests and responses
 * and fake DAOs (no Spring context). Sessions are given the shape they have in production
 * — a row in the login token table — so every case runs through the same path a restarted manager
 * takes. The MCP case pins the reason exempt paths skip the gate entirely: an MCP bearer token is
 * not a login token and must reach the MCP handler unanswered.
 */
public class TokenAuthenticationFilterTest {

    private static final String TOKEN = "0123456789abcdef0123456789abcdef";

    private FakeUserDao userDao;
    private FakeLoginTokenDao loginTokenDao;
    private LoginSessionService loginSessionService;
    private TokenAuthenticationFilter filter;

    @Before
    public void setUp() {
        CacheUtils.clear();
        SecurityContextHolder.clearContext();
        userDao = new FakeUserDao();
        loginTokenDao = new FakeLoginTokenDao();
        loginSessionService = new LoginSessionService(loginTokenDao, TTL_SECONDS);
        // built from the production list, so a pattern that drifts there fails here too
        filter = new TokenAuthenticationFilter(loginSessionService, userDao,
                SecurityConfiguration.PERMIT_ALL_PATTERNS, true);
    }

    @After
    public void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    public void missingTokenContinuesAnonymously() throws Exception {
        RecordingChain chain = new RecordingChain();
        filter.doFilter(request("GET", "/datapoly/manager/api/v1/data-task/detail/1", null), response().response, chain);
        // The chain decides: the entry point answers protected paths, exempt paths pass through
        Assert.assertTrue(chain.invoked);
        Assert.assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    /** What the gate answers a session that exists as a row but whose bearer is not usable. */
    @Test
    public void anUnknownTokenIsRejectedWithUnauthorized() throws Exception {
        persistSession();
        assertRejected(401, "9097ac1ab13198dfa4ddb2ecc1079693");
    }

    @Test
    public void inputThatCannotBeATokenIsRejectedWithoutADatabaseLookup() throws Exception {
        persistSession();
        assertRejected(401, "not-a-token");
        Assert.assertEquals(0, loginTokenDao.lookups);
    }

    @Test
    public void deletedUserIsRejected() throws Exception {
        persistSession();
        userDao.user = null;
        assertRejected(403, TOKEN);
    }

    @Test
    public void lockedUserIsRejected() throws Exception {
        persistSession();
        userDao.user.setLocked(Boolean.TRUE);
        assertRejected(403, TOKEN);
    }

    /** A session whose user is gone or locked: the row exists, the bearer may not act. */
    @Test
    public void aDeletedOrLockedUserIsRejectedWithForbidden() throws Exception {
        String[] names = {"a deleted user", "a locked user"};
        java.util.List<java.util.function.Consumer<FakeUserDao>> unusable = java.util.Arrays.asList(
                gone -> gone.user = null,
                locked -> locked.user.setLocked(Boolean.TRUE));
        for (int i = 0; i < unusable.size(); i++) {
            persistSession();
            unusable.get(i).accept(userDao);
            assertRejected(names[i], 403, TOKEN);
        }
    }

    @Test
    public void openSessionPublishesIdentityAndUserRole() throws Exception {
        persistSession();
        userDao.user.setRole("USER");

        HttpServletRequest request = request("POST", "/datapoly/manager/api/v1/data-task/list", TOKEN);
        RecordingChain chain = new RecordingChain();
        filter.doFilter(request, response().response, chain);

        Assert.assertTrue(chain.invoked);
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        Assert.assertEquals("test", authentication.getName());
        Assert.assertTrue(authentication.getAuthorities()
                .contains(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_USER")));
        Assert.assertEquals("the identity is published for the handlers behind the gate", "test",
                request.getAttribute("username"));
    }

    @Test
    public void adminRoleComesFromTheDatabaseRow() throws Exception {
        persistSession();
        userDao.user.setRole("ADMIN");

        filter.doFilter(request("GET", "/datapoly/manager/api/v1/data-task/detail/1", TOKEN),
                response().response, new RecordingChain());

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        Assert.assertTrue(authentication.getAuthorities()
                .contains(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN")));
    }

    @Test
    public void dirtyRoleValueFailsClosedToUserRole() throws Exception {
        persistSession();
        userDao.user.setRole("superuser");

        filter.doFilter(request("GET", "/datapoly/manager/api/v1/data-task/detail/1", TOKEN),
                response().response, new RecordingChain());

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        Assert.assertTrue(authentication.getAuthorities()
                .contains(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_USER")));
    }

    @Test
    public void logoutEndsTheSession() throws Exception {
        persistSession();
        loginSessionService.revoke(TOKEN);
        assertRejected(401, TOKEN);
    }

    @Test
    public void expiredSessionIsRejectedAndSwept() throws Exception {
        userDao.user = user();
        loginTokenDao.insert(row(currentTimestamp() - 10));
        assertRejected(401, TOKEN);
        Assert.assertNull(loginTokenDao.findByToken(TOKEN));
    }

    /**
     * The regression this whole persistence change exists for: the in-memory cache of a restarted
     * manager is empty while the session row is not, and the request must still pass.
     */
    @Test
    public void sessionPersistedInTheDatabaseSurvivesARestart() throws Exception {
        persistSession();
        CacheUtils.clear();

        HttpServletRequest request = request("POST", "/datapoly/manager/api/v1/data-task/list", TOKEN);
        RecordingChain chain = new RecordingChain();
        filter.doFilter(request, response().response, chain);

        Assert.assertTrue(chain.invoked);
        Assert.assertEquals("test", request.getAttribute("username"));
    }

    @Test
    public void mcpPathsSkipTheLoginGateEntirely() throws Exception {
        // An MCP client token in the Authorization header is not a login token; the MCP handler
        // must see the request (and reject or accept it) itself
        RecordingChain chain = new RecordingChain();
        filter.doFilter(request("POST", "/mcp/admin", TOKEN), response().response, chain);
        Assert.assertTrue(chain.invoked);
        Assert.assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    public void loginAndPreflightSkipTheGate() throws Exception {
        RecordingChain chain = new RecordingChain();
        filter.doFilter(request("POST", "/user/login", null), response().response, chain);
        Assert.assertTrue(chain.invoked);

        RecordingChain preflight = new RecordingChain();
        filter.doFilter(request("OPTIONS", "/datapoly/manager/api/v1/datasource/list", null),
                response().response, preflight);
        Assert.assertTrue(preflight.invoked);
    }

    /**
     * The exempt list has exactly one source ({@code SecurityConfiguration}); this filter used to be
     * built from a private copy of it, so a pattern added or changed there was never exercised.
     * Every pattern of the real list must keep the gate open even for a request that carries a
     * bearer token the gate would otherwise have to judge.
     */
    @Test
    public void everyPatternOfTheProductionPermitListSkipsTheGate() throws Exception {
        for (String pattern : SecurityConfiguration.PERMIT_ALL_PATTERNS) {
            RecordingChain chain = new RecordingChain();
            filter.doFilter(request("GET", samplePathOf(pattern), TOKEN), response().response, chain);

            Assert.assertTrue("the gate must be skipped for " + pattern, chain.invoked);
            Assert.assertNull("skipping the gate must not authenticate " + pattern,
                    SecurityContextHolder.getContext().getAuthentication());
        }
        // and the list is what makes the difference: the same token on a protected path is still judged
        RecordingChain protectedChain = new RecordingChain();
        FakeResponse rejected = response();
        filter.doFilter(request("GET", "/datapoly/manager/api/v1/user/list", TOKEN), rejected.response, protectedChain);
        Assert.assertFalse(protectedChain.invoked);
        Assert.assertEquals(401, rejected.status());
    }

    /** A concrete request path that the given permit pattern matches. */
    private static String samplePathOf(String pattern) {
        if (!pattern.endsWith("**")) {
            return pattern;
        }
        String stem = pattern.substring(0, pattern.length() - 2);
        return stem.endsWith("/") ? stem + "probe" : stem;
    }

    /**
     * Status mapping off (legacy built-in frontend): a rejection keeps its business code in the
     * body and answers HTTP 200 — the same switch {@code ExceptionController} honours.
     */
    @Test
    public void withoutStatusMappingRejectionsAnswerHttp200WithTheBusinessCode() throws Exception {
        persistSession();
        TokenAuthenticationFilter legacy = new TokenAuthenticationFilter(loginSessionService, userDao,
                SecurityConfiguration.PERMIT_ALL_PATTERNS, false);

        FakeResponse unknownToken = response();
        RecordingChain unknownChain = new RecordingChain();
        legacy.doFilter(request("GET", "/datapoly/manager/api/v1/data-task/detail/1", "not-a-token"),
                unknownToken.response, unknownChain);
        Assert.assertFalse(unknownChain.invoked);
        Assert.assertEquals(200, unknownToken.status());
        Assert.assertTrue(unknownToken.body(), unknownToken.body().contains("\"code\":401"));

        userDao.user = null;
        FakeResponse deletedUser = response();
        RecordingChain deletedChain = new RecordingChain();
        legacy.doFilter(request("GET", "/datapoly/manager/api/v1/data-task/detail/1", TOKEN),
                deletedUser.response, deletedChain);
        Assert.assertFalse(deletedChain.invoked);
        Assert.assertEquals(200, deletedUser.status());
        Assert.assertTrue(deletedUser.body(), deletedUser.body().contains("\"code\":403"));

        // the mapping only changes the status line: an open session still passes
        userDao.user = user();
        RecordingChain open = new RecordingChain();
        legacy.doFilter(request("GET", "/datapoly/manager/api/v1/data-task/detail/1", TOKEN), response().response, open);
        Assert.assertTrue(open.invoked);
    }

    private void assertRejected(int expectedStatus, String token) throws Exception {
        assertRejected("token " + token, expectedStatus, token);
    }

    private void assertRejected(String what, int expectedStatus, String token) throws Exception {
        FakeResponse fake = response();
        RecordingChain chain = new RecordingChain();
        filter.doFilter(request("GET", "/datapoly/manager/api/v1/data-task/detail/1", token),
                fake.response, chain);
        Assert.assertFalse(what + ": the chain must not run", chain.invoked);
        Assert.assertEquals(what, expectedStatus, fake.status());
        Assert.assertEquals("application/json;charset=UTF-8", fake.contentType());
        // the ResultEntity body carries the same business code the ExceptionController would
        Assert.assertTrue(fake.body(), fake.body().contains("\"code\":" + expectedStatus));
    }

    private static final long TTL_SECONDS = 604800L;

    /** A session that only exists as a row — the shape every request has after a restart. */
    private void persistSession() {
        userDao.user = user();
        loginTokenDao.insert(row(currentTimestamp() + TTL_SECONDS));
    }

    private static LoginTokenEntity row(long expireAt) {
        return LoginTokenEntity.builder()
                .accessToken(TOKEN)
                .username("test")
                .createAt(currentTimestamp())
                .expireAt(expireAt)
                .build();
    }

    private static long currentTimestamp() {
        return System.currentTimeMillis() / 1000L;
    }

    private static SystemUserEntity user() {
        SystemUserEntity entity = new SystemUserEntity();
        entity.setUsername("test");
        entity.setRole("USER");
        return entity;
    }

    /** A request with a bearer {@code token} (null: none), mapped at the root context. */
    private static HttpServletRequest request(String method, String uri, String token) {
        MockHttpServletRequest request = ServletTestSupport.request(method, uri);
        request.setServletPath(uri);
        request.setPathInfo("");
        if (null != token) {
            request.addHeader("Authorization", "Bearer " + token);
        }
        return request;
    }

    private static FakeResponse response() {
        return new FakeResponse();
    }

    /** What the filter answered: the mock records it, the accessors read it back. */
    private static final class FakeResponse {
        final MockHttpServletResponse response = ServletTestSupport.response();

        int status() {
            return response.getStatus();
        }

        String contentType() {
            return response.getContentType();
        }

        String body() {
            return ServletTestSupport.body(response);
        }
    }

    private static final class RecordingChain implements FilterChain {
        boolean invoked;

        @Override
        public void doFilter(jakarta.servlet.ServletRequest request, jakarta.servlet.ServletResponse response) {
            invoked = true;
        }
    }

    private static class FakeUserDao extends SystemUserDao {

        private SystemUserEntity user;

        @Override
        public SystemUserEntity findByUsername(String username) {
            return user;
        }
    }

    private static class FakeLoginTokenDao extends LoginTokenDao {

        private final Map<String, LoginTokenEntity> rows = new LinkedHashMap<>();
        private int lookups;

        @Override
        public LoginTokenEntity findByToken(String accessToken) {
            lookups++;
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
}
