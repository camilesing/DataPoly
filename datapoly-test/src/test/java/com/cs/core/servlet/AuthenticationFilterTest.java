// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.servlet;

import com.cs.common.auth.ClientAccount;
import com.cs.common.auth.ClientAuthenticationContext;
import com.cs.common.auth.ClientAuthenticator;
import com.cs.common.enums.DurationTimeEnum;
import com.cs.common.enums.HttpMethodEnum;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.common.service.FlowControlLease;
import com.cs.common.service.FlowControlManger;
import com.cs.common.util.I18nUtils;
import com.cs.core.auth.ClientAuthenticators;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.core.exec.ExecutorMetadataCache;
import com.cs.core.executor.UnifyAlarmOpsService;
import com.cs.persistence.dao.ApiOnlineDao;
import com.cs.persistence.entity.AccessRecordEntity;
import com.cs.persistence.entity.ApiAssignmentEntity;
import com.cs.persistence.mapper.AccessRecordMapper;
import com.cs.testing.HutoolSpringStub;
import com.cs.testing.HutoolSpringStub.Registration;
import com.cs.testing.ServletTestSupport;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class AuthenticationFilterTest {

    private static class MapperRecorder {
        final List<Object[]> inserts = new CopyOnWriteArrayList<>();
        final Map<String, Queue<Object>> stubs = new HashMap<>();

        @SuppressWarnings("unchecked")
        <M> M create(Class<M> type) {
            return (M) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                    (p, m, a) -> {
                        if ("insert".equals(m.getName())) {
                            inserts.add(a);
                            return 1;
                        }
                        Queue<Object> queue = stubs.get(m.getName());
                        if (queue != null && !queue.isEmpty()) {
                            return queue.poll();
                        }
                        if (m.getReturnType() == int.class) {
                            return 0;
                        }
                        return null;
                    });
        }

        void stub(String method, Object... results) {
            Queue<Object> queue = stubs.computeIfAbsent(method, k -> new LinkedList<>());
            for (Object result : results) {
                queue.add(result);
            }
        }

        void awaitInserts(int expected, long timeoutMs) throws InterruptedException {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (inserts.size() < expected) {
                if (System.currentTimeMillis() > deadline) {
                    fail("expected " + expected + " access records, saw " + inserts.size());
                }
                TimeUnit.MILLISECONDS.sleep(20);
            }
        }
    }

    /** Records token verification results without touching the real token pipeline. */
    private static class StubTokenService extends ClientTokenService {
        String appKeyForToken = "client-1";
        boolean groupAllowed = true;

        @Override
        public String verifyTokenAndGetAppKey(String tokenStr) {
            return appKeyForToken;
        }

        @Override
        public boolean verifyAuthGroup(String clientId, Long groupId) {
            return groupAllowed;
        }
    }

    /** Client row lookup without a database; the auth type and expiry are switchable per test. */
    private static class StubClientAccountLookup extends ClientAccountLookup {
        String authType = "token";
        DurationTimeEnum expireDuration = DurationTimeEnum.FOR_EVER;
        Long expireAt = -1L;

        @Override
        public ClientAccount findByAppKey(String appKey) {
            if (null == appKey) {
                return null;
            }
            return ClientAccount.builder()
                    .id(1L)
                    .name("client")
                    .appKey(appKey)
                    .appSecret("secret")
                    .authType(authType)
                    .expireDuration(expireDuration)
                    .expireAt(expireAt)
                    .build();
        }
    }

    /** Extension authenticator used to prove the request-body replay path. */
    private static class HeaderAuthenticator implements ClientAuthenticator {
        private final String type;
        private final String header;
        private final String expected;
        final List<byte[]> bodies = new CopyOnWriteArrayList<>();

        private HeaderAuthenticator(String type, String header, String expected) {
            this.type = type;
            this.header = header;
            this.expected = expected;
        }

        @Override
        public String type() {
            return type;
        }

        @Override
        public boolean requiresRequestBody() {
            return true;
        }

        @Override
        public boolean supports(ClientAuthenticationContext context) {
            return expected.equals(context.request().getHeader(header));
        }

        @Override
        public String authenticate(ClientAuthenticationContext context) {
            bodies.add(context.body());
            return "custom-client";
        }
    }

    private static class StubAlarmService extends UnifyAlarmOpsService {
        final List<Map<String, String>> alarms = new CopyOnWriteArrayList<>();
        /** Records the attempt, then blows up like an unreachable alarm backend / a broken config row. */
        boolean failOnTrigger;

        @Override
        public void triggerAlarm(Map<String, String> dataModel) {
            alarms.add(dataModel);
            if (failOnTrigger) {
                throw new IllegalStateException("alarm broker down");
            }
        }
    }

    private AuthenticationFilter filter;
    private MapperRecorder onlineRecorder;
    private MapperRecorder accessRecorder;
    private StubTokenService tokenService;
    private StubAlarmService alarmService;
    private StubClientAccountLookup accountLookup;
    private TokenClientAuthenticator tokenAuthenticator;
    private final AtomicInteger flowChecks = new AtomicInteger();
    private volatile boolean flowAllowed = true;
    private final AtomicInteger chainCalls = new AtomicInteger();
    private volatile RuntimeException chainFailure;
    /** What the chain (standing in for the servlet) publishes as the script's response decision. */
    private volatile com.cs.core.exec.module.ScriptResponseOverride chainOverride;
    /** The status the chain writes itself; 0 leaves the response's alone. */
    private volatile int chainStatus;

    /** What the filter answered; status, encoding and body are read back from it. */
    private MockHttpServletResponse response;

    @Before
    public void setUp() {
        onlineRecorder = new MapperRecorder();
        accessRecorder = new MapperRecorder();
        tokenService = new StubTokenService();
        alarmService = new StubAlarmService();
        accountLookup = new StubClientAccountLookup();
        tokenAuthenticator = new TokenClientAuthenticator();
        DataTaskTestSupport.setField(tokenAuthenticator, "clientTokenService", tokenService);

        ApiOnlineDao apiOnlineDao = new ApiOnlineDao();
        DataTaskTestSupport.setField(apiOnlineDao, "apiOnlineMapper",
                onlineRecorder.create(com.cs.persistence.mapper.ApiOnlineMapper.class));

        ExecutorMetadataCache metadataCache = new ExecutorMetadataCache();
        metadataCache.init();

        FlowControlManger flowControl = (FlowControlManger) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{FlowControlManger.class},
                (p, m, a) -> {
                    if ("checkFlowControl".equals(m.getName())) {
                        flowChecks.incrementAndGet();
                        return flowAllowed ? (FlowControlLease) () -> { } : null;
                    }
                    if ("hashCode".equals(m.getName())) {
                        return System.identityHashCode(p);
                    }
                    if ("equals".equals(m.getName())) {
                        return p == a[0];
                    }
                    return null;
                });

        filter = new AuthenticationFilter();
        DataTaskTestSupport.setField(filter, "apiOnlineDao", apiOnlineDao);
        DataTaskTestSupport.setField(filter, "executorMetadataCache", metadataCache);
        DataTaskTestSupport.setField(filter, "flowControlManger", flowControl);
        DataTaskTestSupport.setField(filter, "clientTokenService", tokenService);
        DataTaskTestSupport.setField(filter, "clientAuthenticators",
                new ClientAuthenticators(Collections.singletonList(tokenAuthenticator)));
        DataTaskTestSupport.setField(filter, "clientAccountLookup", accountLookup);
        DataTaskTestSupport.setField(filter, "accessRecordMapper", accessRecorder.create(AccessRecordMapper.class));
        DataTaskTestSupport.setField(filter, "unifyAlarmOpsService", alarmService);

        response = new MockHttpServletResponse();
    }

    @After
    public void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    private HttpServletRequest request(String uri, String method, Map<String, String> headers) {
        return request(uri, method, headers, new byte[0]);
    }

    /** What the request fake reports as context path / content type; unset unless a test needs them. */
    private String contextPath = "";
    private String contentType;

    private HttpServletRequest request(String uri, String method, Map<String, String> headers, byte[] body) {
        // a container whose body was already drained: the mock is given no content to parse, so only
        // query parameters (none) remain; the body is served through getInputStream alone
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri) {
            @Override
            public ServletInputStream getInputStream() {
                return ServletTestSupport.inputStream(body);
            }
        };
        request.setContextPath(contextPath);
        request.setContentType(contentType);
        request.setRemoteAddr("10.0.0.1");
        headers.forEach(request::addHeader);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        return request;
    }

    private FilterChain chain() {
        return (request, response) -> {
            chainCalls.incrementAndGet();
            if (chainFailure != null) {
                throw chainFailure;
            }
            if (null != chainOverride) {
                request.setAttribute(com.cs.core.exec.module.ScriptResponseOverride.REQUEST_ATTRIBUTE, chainOverride);
            }
            if (chainStatus > 0) {
                ((jakarta.servlet.http.HttpServletResponse) response).setStatus(chainStatus);
            }
        };
    }

    /** ApiOnlineDao.getByUk maps an ApiOnlineEntity row; semantics ride in the content JSON + columns. */
    private com.cs.persistence.entity.ApiOnlineEntity entity(boolean open, boolean flowStatus, boolean alarm) {
        com.cs.persistence.entity.ApiOnlineEntity entity = new com.cs.persistence.entity.ApiOnlineEntity();
        entity.setId(7L);
        entity.setContent("{\"id\":7,\"method\":\"GET\",\"path\":\"ping\",\"name\":\"ping-api\"}");
        entity.setGroupId(5L);
        entity.setOpen(open);
        entity.setFlowStatus(flowStatus);
        entity.setAlarm(alarm);
        return entity;
    }

    @Test
    public void testUnknownPathYields404WithoutChainCall() throws Exception {
        onlineRecorder.stub("selectOne", (Object) null);
        filter.doFilter(request("/api/missing", "GET", new HashMap<String, String>()),
                response, chain());
        assertEquals(404, response.getStatus());
        assertEquals(0, chainCalls.get());
        assertTrue(ServletTestSupport.body(response).contains("ERROR_PATH_NOT_EXISTS"));
    }

    @Test
    public void testOpenApiPassesThroughAndRecordsAccess() throws Exception {
        onlineRecorder.stub("selectOne", entity(true, false, false));
        filter.doFilter(request("/api/ping", "GET", new HashMap<String, String>()), response, chain());
        assertEquals(1, chainCalls.get());
        // the JSON answers of the executor are UTF-8 because this filter says so: the servlet behind
        // only asks for a writer
        assertEquals("UTF-8", response.getCharacterEncoding());

        accessRecorder.awaitInserts(1, 5000);
        AccessRecordEntity record = (AccessRecordEntity) accessRecorder.inserts.get(0)[0];
        assertEquals("/api/ping", record.getPath());
        assertEquals(Integer.valueOf(200), record.getStatus());
        assertEquals(Long.valueOf(7L), record.getApiId());
        assertNull(record.getClientKey());
        assertTrue("no alarm for successful open api", alarmService.alarms.isEmpty());
    }

    @Test
    public void testClosedApiRequiresBearerToken() throws Exception {
        onlineRecorder.stub("selectOne", entity(false, false, false));
        filter.doFilter(request("/api/ping", "GET", new HashMap<String, String>()), response, chain());
        assertEquals(401, response.getStatus());
        assertEquals(0, chainCalls.get());

        accessRecorder.awaitInserts(1, 5000);
        AccessRecordEntity record = (AccessRecordEntity) accessRecorder.inserts.get(0)[0];
        assertEquals(Integer.valueOf(401), record.getStatus());
        assertNotNull(record.getException());
    }

    @Test
    public void testClosedApiWithTokenAndGroupPasses() throws Exception {
        onlineRecorder.stub("selectOne", entity(false, false, false));
        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Bearer token-1");
        filter.doFilter(request("/api/ping", "GET", headers), response, chain());
        assertEquals(1, chainCalls.get());

        accessRecorder.awaitInserts(1, 5000);
        AccessRecordEntity record = (AccessRecordEntity) accessRecorder.inserts.get(0)[0];
        assertEquals("client-1", record.getClientKey());
        assertEquals(Integer.valueOf(200), record.getStatus());
    }

    @Test
    public void testClosedApiWithWrongGroupYields403() throws Exception {
        onlineRecorder.stub("selectOne", entity(false, false, false));
        tokenService.groupAllowed = false;
        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Bearer token-1");
        filter.doFilter(request("/api/ping", "GET", headers), response, chain());
        assertEquals(403, response.getStatus());
        assertEquals(0, chainCalls.get());
    }

    @Test
    public void testClosedApiWithInvalidTokenYields401() throws Exception {
        onlineRecorder.stub("selectOne", entity(false, false, false));
        tokenService.appKeyForToken = null;
        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Bearer expired");
        filter.doFilter(request("/api/ping", "GET", headers), response, chain());
        assertEquals(401, response.getStatus());
        assertEquals(0, chainCalls.get());
    }

    @Test
    public void bearerTokenForClientConfiguredWithAnotherAlgorithmYields401() throws Exception {
        onlineRecorder.stub("selectOne", entity(false, false, false));
        accountLookup.authType = "custom";
        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Bearer token-1");
        filter.doFilter(request("/api/ping", "GET", headers), response, chain());
        assertEquals(401, response.getStatus());
        assertEquals(0, chainCalls.get());
    }

    @Test
    public void requestShapedForUnregisteredAlgorithmYields401() throws Exception {
        onlineRecorder.stub("selectOne", entity(false, false, false));
        Map<String, String> headers = new HashMap<>();
        headers.put("X-Custom-Auth", "yes");
        filter.doFilter(request("/api/ping", "GET", headers), response, chain());
        assertEquals(401, response.getStatus());
        assertEquals(0, chainCalls.get());
    }

    @Test
    public void customAuthenticatorReceivesBodyAndDownstreamCanReplayIt() throws Exception {
        onlineRecorder.stub("selectOne", entity(false, false, false));
        accountLookup.authType = "custom";
        HeaderAuthenticator custom = new HeaderAuthenticator("custom", "X-Custom-Auth", "yes");
        DataTaskTestSupport.setField(filter, "clientAuthenticators",
                new ClientAuthenticators(Arrays.asList(tokenAuthenticator, custom)));

        byte[] body = "{\"id\":33105}".getBytes(StandardCharsets.UTF_8);
        Map<String, String> headers = new HashMap<>();
        headers.put("X-Custom-Auth", "yes");
        AtomicReference<String> downstreamBody = new AtomicReference<>();
        FilterChain capturing = (req, resp) -> {
            chainCalls.incrementAndGet();
            downstreamBody.set(new String(((HttpServletRequest) req).getInputStream().readAllBytes(),
                    StandardCharsets.UTF_8));
        };

        filter.doFilter(request("/api/ping", "POST", headers, body), response, capturing);

        assertEquals(1, chainCalls.get());
        assertArrayEquals(body, custom.bodies.get(0));
        assertEquals(new String(body, StandardCharsets.UTF_8), downstreamBody.get());
    }

    @Test
    public void ambiguousCredentialShapesYield401() throws Exception {
        onlineRecorder.stub("selectOne", entity(false, false, false));
        accountLookup.authType = "custom";
        HeaderAuthenticator custom = new HeaderAuthenticator("custom", "X-Custom-Auth", "yes");
        DataTaskTestSupport.setField(filter, "clientAuthenticators",
                new ClientAuthenticators(Arrays.asList(tokenAuthenticator, custom)));

        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Bearer token-1");
        headers.put("X-Custom-Auth", "yes");
        filter.doFilter(request("/api/ping", "GET", headers), response, chain());

        assertEquals(401, response.getStatus());
        assertEquals(0, chainCalls.get());
    }

    @Test
    public void oversizedBodyForSignatureAlgorithmYields400() throws Exception {
        onlineRecorder.stub("selectOne", entity(false, false, false));
        accountLookup.authType = "custom";
        HeaderAuthenticator custom = new HeaderAuthenticator("custom", "X-Custom-Auth", "yes");
        DataTaskTestSupport.setField(filter, "clientAuthenticators",
                new ClientAuthenticators(Arrays.asList(tokenAuthenticator, custom)));
        DataTaskTestSupport.setField(filter, "maxAuthBodyBytes", 4);

        Map<String, String> headers = new HashMap<>();
        headers.put("X-Custom-Auth", "yes");
        filter.doFilter(request("/api/ping", "POST", headers, "0123456789".getBytes(StandardCharsets.UTF_8)),
                response, chain());

        assertEquals(400, response.getStatus());
        assertEquals(0, chainCalls.get());
    }

    /**
     * The cached-body wrapper drains the stream the container needs to parse a multipart upload, so the
     * parts would reach the API silently missing. The combination is refused before authentication.
     */
    @Test
    public void multipartUploadForABodyReadingAlgorithmYields400() throws Exception {
        onlineRecorder.stub("selectOne", entity(false, false, false));
        accountLookup.authType = "custom";
        HeaderAuthenticator custom = new HeaderAuthenticator("custom", "X-Custom-Auth", "yes");
        DataTaskTestSupport.setField(filter, "clientAuthenticators",
                new ClientAuthenticators(Arrays.asList(tokenAuthenticator, custom)));
        contentType = "multipart/form-data; boundary=xyz";

        Map<String, String> headers = new HashMap<>();
        headers.put("X-Custom-Auth", "yes");
        filter.doFilter(request("/api/ping", "POST", headers, "--xyz--".getBytes(StandardCharsets.UTF_8)),
                response, chain());

        assertEquals(400, response.getStatus());
        assertEquals(0, chainCalls.get());
        assertTrue("the authenticator must not even read a multipart body", custom.bodies.isEmpty());
    }

    @Test
    public void expiredClientIsDeniedUnderACustomAlgorithm() throws Exception {
        // An extension only proves who the caller is: unless the host judges the row, a client past its
        // expire_at keeps its access for as long as its signature verifies
        onlineRecorder.stub("selectOne", entity(false, false, false));
        accountLookup.expireDuration = DurationTimeEnum.TIME_VALUE;
        accountLookup.expireAt = System.currentTimeMillis() / 1000 - 60;
        useCustomAuthenticator();

        Map<String, String> headers = new HashMap<>();
        headers.put("X-Custom-Auth", "yes");
        filter.doFilter(request("/api/ping", "GET", headers), response, chain());

        assertEquals(401, response.getStatus());
        assertEquals(0, chainCalls.get());
    }

    @Test
    public void timeLimitedClientIsDeniedEvenWithoutADeadline() throws Exception {
        // same rule as the token scheme: a TIME_VALUE row with no positive expire_at counts as expired
        onlineRecorder.stub("selectOne", entity(false, false, false));
        accountLookup.expireDuration = DurationTimeEnum.TIME_VALUE;
        accountLookup.expireAt = 0L;
        useCustomAuthenticator();

        Map<String, String> headers = new HashMap<>();
        headers.put("X-Custom-Auth", "yes");
        filter.doFilter(request("/api/ping", "GET", headers), response, chain());

        assertEquals(401, response.getStatus());
        assertEquals(0, chainCalls.get());
    }

    @Test
    public void clientWithinItsExpiryPassesUnderACustomAlgorithm() throws Exception {
        onlineRecorder.stub("selectOne", entity(false, false, false));
        accountLookup.expireDuration = DurationTimeEnum.TIME_VALUE;
        accountLookup.expireAt = System.currentTimeMillis() / 1000 + 3600;
        useCustomAuthenticator();

        Map<String, String> headers = new HashMap<>();
        headers.put("X-Custom-Auth", "yes");
        filter.doFilter(request("/api/ping", "GET", headers), response, chain());

        assertEquals(200, response.getStatus());
        assertEquals(1, chainCalls.get());
    }

    @Test
    public void expiredClientIsDeniedEvenWithATokenThatStillVerifies() throws Exception {
        // the row is the authority for every algorithm: a token outliving its client row grants nothing
        onlineRecorder.stub("selectOne", entity(false, false, false));
        accountLookup.expireDuration = DurationTimeEnum.TIME_VALUE;
        accountLookup.expireAt = System.currentTimeMillis() / 1000 - 60;

        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Bearer token-1");
        filter.doFilter(request("/api/ping", "GET", headers), response, chain());

        assertEquals(401, response.getStatus());
        assertEquals(0, chainCalls.get());
    }

    @Test
    public void foreverAndOneShotTokenClientsAreNotMistakenForExpired() throws Exception {
        // expire_at is -1 / 0 for these; only a positive deadline can be missed
        onlineRecorder.stub("selectOne", entity(false, false, false), entity(false, false, false));
        accountLookup.expireDuration = DurationTimeEnum.ONLY_ONCE;
        accountLookup.expireAt = 0L;
        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Bearer token-1");
        filter.doFilter(request("/api/ping", "GET", headers), response, chain());
        assertEquals(1, chainCalls.get());

        accountLookup.expireDuration = DurationTimeEnum.FOR_EVER;
        accountLookup.expireAt = -1L;
        filter.doFilter(request("/api/ping", "GET", headers), response, chain());
        assertEquals(2, chainCalls.get());
    }

    @Test
    public void oneShotClientIsDeniedUnderACustomAlgorithm() throws Exception {
        // single-use comes from the one token being consumed by the first request; another algorithm has
        // nothing to consume, so the client would never be limited
        onlineRecorder.stub("selectOne", entity(false, false, false));
        accountLookup.expireDuration = DurationTimeEnum.ONLY_ONCE;
        accountLookup.expireAt = 0L;
        useCustomAuthenticator();

        Map<String, String> headers = new HashMap<>();
        headers.put("X-Custom-Auth", "yes");
        filter.doFilter(request("/api/ping", "GET", headers), response, chain());

        assertEquals(401, response.getStatus());
        assertEquals(0, chainCalls.get());
    }

    private void useCustomAuthenticator() {
        accountLookup.authType = "custom";
        HeaderAuthenticator custom = new HeaderAuthenticator("custom", "X-Custom-Auth", "yes");
        DataTaskTestSupport.setField(filter, "clientAuthenticators",
                new ClientAuthenticators(Arrays.asList(tokenAuthenticator, custom)));
    }

    @Test
    public void testFlowControlGateConsultedOnlyWhenEnabled() throws Exception {
        onlineRecorder.stub("selectOne",
                entity(true, true, false), entity(true, true, false), entity(true, false, false));
        flowAllowed = false;
        filter.doFilter(request("/api/flow", "GET", new HashMap<String, String>()), response, chain());
        assertEquals(1, flowChecks.get());
        assertEquals(0, chainCalls.get());

        flowAllowed = true;
        filter.doFilter(request("/api/flow2", "GET", new HashMap<String, String>()), response, chain());
        assertEquals(2, flowChecks.get());
        assertEquals(1, chainCalls.get());

        filter.doFilter(request("/api/noflow", "GET", new HashMap<String, String>()), response, chain());
        assertEquals("flow disabled apis skip the flow check", 2, flowChecks.get());
        assertEquals(2, chainCalls.get());
    }

    @Test
    public void testBusinessExceptionFromChainMapsToHttpStatus() throws Exception {
        onlineRecorder.stub("selectOne", entity(true, false, false));
        chainFailure = new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "bad input");
        filter.doFilter(request("/api/ping", "GET", new HashMap<String, String>()), response, chain());
        assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT.getHttpStatus(), response.getStatus());
        assertEquals("chain ran once before the business exception surfaced", 1, chainCalls.get());
    }

    @Test
    public void testFailingClosedApiWithAlarmTriggersAlarm() throws Exception {
        onlineRecorder.stub("selectOne", entity(false, false, true));
        filter.doFilter(request("/api/ping", "GET", new HashMap<String, String>()), response, chain());
        assertEquals(401, response.getStatus());

        long deadline = System.currentTimeMillis() + 5000;
        while (alarmService.alarms.isEmpty() && System.currentTimeMillis() < deadline) {
            TimeUnit.MILLISECONDS.sleep(20);
        }
        assertEquals(1, alarmService.alarms.size());
        assertEquals("GET", alarmService.alarms.get(0).get("method"));
        assertEquals("/api/ping", alarmService.alarms.get(0).get("path"));
    }

    /**
     * A status the script set itself through resp (a redirect, a 4xx it answers on purpose) is the API's answer,
     * not its failure: the record keeps that status, the failure alarm stays quiet. The servlet publishes the
     * override as a request attribute; here the chain stands in for it.
     */
    @Test
    public void aStatusTheScriptSetItselfIsRecordedButNotAlarmed() throws Exception {
        onlineRecorder.stub("selectOne", entity(true, false, true));
        chainOverride = new com.cs.core.exec.module.ScriptResponseOverride();
        chainOverride.redirect("/elsewhere", 302);
        chainStatus = 302;
        try {
            filter.doFilter(request("/api/ping", "GET", new HashMap<String, String>()), response, chain());
            assertEquals(302, response.getStatus());
            // the audit write runs on its own thread and the alarm (if any) is raised right after the insert:
            // once the record is in, an empty alarm list is final
            accessRecorder.awaitInserts(1, 5000);
            assertTrue("a script's own status is not a failure: " + alarmService.alarms, alarmService.alarms.isEmpty());
        } finally {
            chainOverride = null;
            chainStatus = 0;
        }
    }

    /** The same status without the override — an error the chain wrote itself — is a failure and alarms. */
    @Test
    public void aStatusNoScriptClaimedIsStillAlarmed() throws Exception {
        onlineRecorder.stub("selectOne", entity(true, false, true));
        chainStatus = 302;
        try {
            filter.doFilter(request("/api/ping", "GET", new HashMap<String, String>()), response, chain());
            assertEquals(302, response.getStatus());
            long deadline = System.currentTimeMillis() + 5000;
            while (alarmService.alarms.isEmpty() && System.currentTimeMillis() < deadline) {
                TimeUnit.MILLISECONDS.sleep(20);
            }
            assertEquals(1, alarmService.alarms.size());
        } finally {
            chainStatus = 0;
        }
    }

    @Test
    public void testForbiddenMessageNamesTheApi() throws Exception {
        // Regression: the path was handed over as the defaultMessage (a bare String binds to that
        // overload), so callers saw "No Permission to access: {0}" with the placeholder untouched
        java.lang.reflect.Field cachedField = I18nUtils.class.getDeclaredField("messageSource");
        cachedField.setAccessible(true);
        Object previousSource = cachedField.get(null);
        StaticMessageSource source = new StaticMessageSource();
        source.addMessage("auth.no.permission", Locale.ENGLISH, "No Permission to access: {0}");
        // the container serves the message source; the registration puts the previous factory back
        try (Registration ignored = HutoolSpringStub.install(source)) {
            cachedField.set(null, null);
            LocaleContextHolder.setLocale(Locale.ENGLISH);
            onlineRecorder.stub("selectOne", entity(false, false, false));
            tokenService.groupAllowed = false;
            Map<String, String> headers = new HashMap<>();
            headers.put("Authorization", "Bearer token-1");

            filter.doFilter(request("/api/ping", "GET", headers), response, chain());

            assertEquals(403, response.getStatus());
            assertTrue(ServletTestSupport.body(response), ServletTestSupport.body(response).contains("/api/ping[GET]"));
            assertFalse(ServletTestSupport.body(response), ServletTestSupport.body(response).contains("{0}"));
        } finally {
            cachedField.set(null, previousSource);
            LocaleContextHolder.resetLocaleContext();
        }
    }

    @Test
    public void testOverlongCallerControlledHeadersAreFittedToTheRecordColumns() throws Exception {
        // user-agent (255) and the forwarded-for chain (64) go into narrow columns as the caller sent
        // them: a longer value failed the INSERT, and the access record — plus the alarm behind it — vanished
        StringBuilder userAgent = new StringBuilder();
        for (int i = 0; i < 60; i++) {
            userAgent.append("Mozilla/5.0 ");
        }
        StringBuilder forwardedFor = new StringBuilder("10.0.0.1");
        for (int i = 0; i < 30; i++) {
            forwardedFor.append(", 10.0.0.").append(i);
        }
        Map<String, String> headers = new HashMap<>();
        headers.put("user-agent", userAgent.toString());
        headers.put("x-forwarded-for", forwardedFor.toString());
        onlineRecorder.stub("selectOne", entity(true, false, false));

        filter.doFilter(request("/api/ping", "GET", headers), response, chain());

        accessRecorder.awaitInserts(1, 5000);
        AccessRecordEntity record = (AccessRecordEntity) accessRecorder.inserts.get(0)[0];
        assertEquals(255, record.getUserAgent().length());
        assertTrue(record.getUserAgent().startsWith("Mozilla/5.0 Mozilla"));
        // the audit record shows the client's own address, the first of the forwarded chain (AGENTS.md)
        assertEquals("10.0.0.1", record.getIpAddr());
    }

    @Test
    public void testOverlongExceptionMessageIsFittedToTheRecordColumn() throws Exception {
        // the PostgreSQL migration sizes the exception column at 1024 characters
        StringBuilder message = new StringBuilder("boom ");
        for (int i = 0; i < 600; i++) {
            message.append("detail ");
        }
        chainFailure = new RuntimeException(message.toString());
        onlineRecorder.stub("selectOne", entity(true, false, false));

        filter.doFilter(request("/api/ping", "GET", new HashMap<String, String>()), response, chain());

        assertEquals(500, response.getStatus());
        accessRecorder.awaitInserts(1, 5000);
        AccessRecordEntity record = (AccessRecordEntity) accessRecorder.inserts.get(0)[0];
        assertEquals(Integer.valueOf(500), record.getStatus());
        assertEquals(1024, record.getException().length());
        assertTrue(record.getException().startsWith("boom detail"));
    }

    /**
     * A method no definition can have (PATCH, OPTIONS, TRACE, PROPFIND...) is refused before anything is
     * looked up, authenticated, counted or recorded. It used to be read as GET: an OPTIONS probe of a
     * closed path ran the whole authentication of the GET on that path and consumed a one-shot token, and
     * an open path was passed to the servlet, which answers 405 on its own.
     */
    @Test
    public void testUnsupportedHttpMethodIsRefusedBeforeAnythingIsLookedUp() throws Exception {
        onlineRecorder.stub("selectOne", entity(true, false, false));
        for (String method : new String[]{"OPTIONS", "PATCH", "PROPFIND"}) {
            // a fresh response each time: the mock keeps what was written before
            response = new MockHttpServletResponse();
            filter.doFilter(request("/api/ping", method, new HashMap<String, String>()), response, chain());
            assertEquals(method, 405, response.getStatus());
            assertTrue(ServletTestSupport.body(response).contains("ERROR_METHOD_NOT_ALLOWED"));
        }
        assertEquals("nothing reaches the servlet", 0, chainCalls.get());

        // the queued answer is still there: none of the three calls looked anything up (each lookup
        // would have consumed it), so the GET behind the same path still finds its definition
        filter.doFilter(request("/api/ping", "GET", new HashMap<String, String>()), response, chain());
        assertEquals(1, chainCalls.get());
    }

    /**
     * Regression: the servlet mapping {@code /api/*} also matches the bare {@code /api}, where
     * {@code substring(6)} of "/api" threw StringIndexOutOfBounds — the container answered with
     * an HTML 500 instead of the "path not exists" JSON.
     */
    @Test
    public void bareApiPathYields404JsonInsteadOfAnException() throws Exception {
        onlineRecorder.stub("selectOne", (Object) null);
        filter.doFilter(request("/api", "GET", new HashMap<String, String>()), response, chain());
        assertEquals(404, response.getStatus());
        assertTrue(ServletTestSupport.body(response), ServletTestSupport.body(response).contains("ERROR_PATH_NOT_EXISTS"));
        assertEquals(0, chainCalls.get());

        response.resetBuffer();
        filter.doFilter(request("/api/", "GET", new HashMap<String, String>()), response, chain());
        assertEquals("/api/ has no path after the prefix either", 404, response.getStatus());
        assertTrue(ServletTestSupport.body(response), ServletTestSupport.body(response).contains("ERROR_PATH_NOT_EXISTS"));
        assertEquals(0, chainCalls.get());
    }

    /**
     * API lookup that — like the database — only knows the {@code ping} API, and records what it was
     * asked for. The class-wide mapper recorder hands its stubbed row back whatever the path, so on its
     * own it cannot tell a correctly stripped path from a wrongly cut one.
     */
    private final class PingOnlyOnlineDao extends ApiOnlineDao {
        final List<String> lookups = new ArrayList<>();

        @Override
        public ApiAssignmentEntity getByUk(HttpMethodEnum method, String path) {
            lookups.add(method.name() + " " + path);
            // the row itself still comes from the real mapping over the recorded mapper answer
            return "ping".equals(path) ? super.getByUk(method, path) : null;
        }
    }

    @Test
    public void contextPathIsStrippedBeforeTheApiPathIsLookedUp() throws Exception {
        // deployed under a context path, getRequestURI() carries it: the lookup needs the part after it
        contextPath = "/datapoly";
        onlineRecorder.stub("selectOne", entity(true, false, false), entity(true, false, false));
        PingOnlyOnlineDao onlineDao = new PingOnlyOnlineDao();
        DataTaskTestSupport.setField(onlineDao, "apiOnlineMapper",
                onlineRecorder.create(com.cs.persistence.mapper.ApiOnlineMapper.class));
        DataTaskTestSupport.setField(filter, "apiOnlineDao", onlineDao);

        filter.doFilter(request("/datapoly/api/ping", "GET", new HashMap<String, String>()), response, chain());
        assertEquals("the api behind the context path is found", 1, chainCalls.get());

        // a URI that does not start with the context path is taken as it is
        filter.doFilter(request("/api/ping", "GET", new HashMap<String, String>()), response, chain());
        assertEquals(2, chainCalls.get());

        // the bare prefix behind a context path still ends in the 404 JSON, not in an exception
        filter.doFilter(request("/datapoly/api", "GET", new HashMap<String, String>()), response, chain());
        assertEquals(404, response.getStatus());
        assertEquals(2, chainCalls.get());

        // what the lookup was asked for, in order: the context path is gone and the /api/ prefix is cut
        // ("/datapoly/api/ping" looked up as anything but "ping" would not have been found above)
        assertEquals(Arrays.asList("GET ping", "GET ping", "GET "), onlineDao.lookups);
    }

    @Test
    public void customAuthenticatorKeepsFormParametersReadableDownstream() throws Exception {
        // Regression: the wrapper drained the body for the signature check, so the container
        // could no longer parse the form body — a required form parameter was answered 400
        onlineRecorder.stub("selectOne", entity(false, false, false));
        useCustomAuthenticator();
        contentType = "application/x-www-form-urlencoded";
        byte[] body = "a=1&b=x%20y&c".getBytes(StandardCharsets.UTF_8);
        Map<String, String> headers = new HashMap<>();
        headers.put("X-Custom-Auth", "yes");
        AtomicReference<HttpServletRequest> downstream = new AtomicReference<>();
        FilterChain capturing = (req, resp) -> {
            chainCalls.incrementAndGet();
            downstream.set((HttpServletRequest) req);
        };

        filter.doFilter(request("/api/ping", "POST", headers, body), response, capturing);

        assertEquals(1, chainCalls.get());
        assertTrue("the body-consuming authenticator puts the cached wrapper downstream",
                downstream.get() instanceof CachedBodyHttpServletRequest);
        CachedBodyHttpServletRequest cached = (CachedBodyHttpServletRequest) downstream.get();
        assertEquals("1", cached.getParameter("a"));
        assertEquals("x y", cached.getParameter("b"));
        assertEquals("", cached.getParameter("c"));
        assertArrayEquals(new String[]{"1"}, cached.getParameterValues("a"));
        // and the body itself still replays for the servlet
        assertArrayEquals(body, cached.getInputStream().readAllBytes());
    }

    @Test
    public void failingAlarmDispatchIsLoggedInsteadOfVanishing() throws Exception {
        // Regression: the dispatch runs on the alarm executor, so an exception was swallowed by
        // the Future with nothing in the log
        ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(AuthenticationFilter.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            onlineRecorder.stub("selectOne", entity(false, false, true));
            alarmService.failOnTrigger = true;

            filter.doFilter(request("/api/ping", "GET", new HashMap<String, String>()), response, chain());
            assertEquals(401, response.getStatus());

            String logged = awaitAlarmFailureLog(appender);
            assertNotNull("the alarm failure must reach the log, alarms=" + alarmService.alarms.size(), logged);
            assertTrue(logged, logged.contains("alarm broker down"));
            assertEquals(1, alarmService.alarms.size());
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    private String awaitAlarmFailureLog(
            ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            // snapshot: the alarm executor thread appends to the same list
            for (Object item : appender.list.toArray()) {
                ch.qos.logback.classic.spi.ILoggingEvent event =
                        (ch.qos.logback.classic.spi.ILoggingEvent) item;
                if (ch.qos.logback.classic.Level.ERROR.equals(event.getLevel())
                        && null != event.getFormattedMessage()
                        && event.getFormattedMessage().contains("Failed to trigger failure alarm")) {
                    return event.getFormattedMessage();
                }
            }
            TimeUnit.MILLISECONDS.sleep(20);
        }
        return null;
    }
}
