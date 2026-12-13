// Use of this source code is governed by a BSD-style license
package com.cs.executor.controller;

import com.cs.common.consts.Constants;
import com.cs.common.dto.AccessToken;
import com.cs.common.dto.ResultEntity;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.core.servlet.ClientTokenGuard;
import com.cs.core.servlet.ClientTokenService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.Assert.*;

/**
 * /token/generate controller: guard integration on the happy path, guard rejection (429),
 * credential failures (403) and unexpected failures (500), each with the matching HTTP
 * status and ResultEntity error code plus guard bookkeeping — and the address the guard is keyed
 * on: the client a trusted gateway passed through, never the gateway and never a caller's claim.
 */
public class ClientTokenControllerTest {

    private static final String GATEWAY = "10.9.9.9";

    private ClientTokenController controller;
    private StubTokenService tokenService;
    private StubGuard guard;
    private final Integer[] statusRef = new Integer[]{null};
    private final List<Integer> statusesSet = new CopyOnWriteArrayList<>();

    @Before
    public void setUp() throws Exception {
        controller = new ClientTokenController();
        tokenService = new StubTokenService();
        guard = new StubGuard();
        statusRef[0] = null;
        statusesSet.clear();
        inject("clientTokenService", tokenService);
        inject("clientTokenGuard", guard);
    }

    @Test
    public void successfulGenerationReturnsTokenAndRecordsSuccess() {
        AccessToken token = AccessToken.builder().appKey("client-1").accessToken("tk").build();
        tokenService.token = token;

        ResultEntity result = controller.generateToken(body("client-1", "sec"), request("10.1.2.3"), response());

        assertEquals(Integer.valueOf(0), result.getCode());
        assertSame(token, result.getData());
        assertTrue("no error status must be set on success", statusesSet.isEmpty());
        assertEquals(Collections.singletonList("ok:client-1@10.1.2.3"), guard.events);
        assertEquals("client-1", tokenService.lastClientId);
        assertEquals("sec", tokenService.lastSecret);
    }

    @Test
    public void guardRejectionReturns429WithoutTouchingTokenService() {
        guard.checkAllowedFailure = new CommonException(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS, "token.rate.limited");

        ResultEntity result = controller.generateToken(body("client-1", "sec"), request("10.1.2.3"), response());

        assertEquals(Integer.valueOf(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS.getCode()), result.getCode());
        assertEquals(Collections.singletonList(Integer.valueOf(429)), statusesSet);
        assertNull(tokenService.lastClientId);
        assertTrue("neither success nor failure bookkeeping happens when the guard rejects",
                guard.events.isEmpty());
    }

    @Test
    public void invalidCredentialsReturn403AndRecordFailure() {
        tokenService.generateFailure = new CommonException(ResponseErrorCode.ERROR_CLIENT_FORBIDDEN, "client.secret.invalid");

        ResultEntity result = controller.generateToken(body("client-1", "bad"), request("10.1.2.3"), response());

        assertEquals(Integer.valueOf(ResponseErrorCode.ERROR_CLIENT_FORBIDDEN.getCode()), result.getCode());
        assertEquals(Collections.singletonList(Integer.valueOf(403)), statusesSet);
        assertEquals(Collections.singletonList("fail:client-1@10.1.2.3"), guard.events);
    }

    @Test
    public void unexpectedFailureReturns500AndRecordFailure() {
        tokenService.generateFailure = new IllegalStateException("boom");

        ResultEntity result = controller.generateToken(body("client-1", "sec"), request("10.1.2.3"), response());

        assertEquals(Integer.valueOf(ResponseErrorCode.ERROR_INTERNAL_ERROR.getCode()), result.getCode());
        assertEquals(Collections.singletonList(Integer.valueOf(500)), statusesSet);
        assertEquals(Collections.singletonList("fail:client-1@10.1.2.3"), guard.events);
    }

    @Test
    public void missingClientIdIsPassedThroughAndFailsClosed() {
        tokenService.generateFailure = new CommonException(ResponseErrorCode.ERROR_CLIENT_FORBIDDEN, "client.id.invalid");

        ResultEntity result = controller.generateToken(new HashMap<>(), request("10.1.2.3"), response());

        assertNull(tokenService.lastClientId);
        assertEquals(Integer.valueOf(403), result.getCode());
        assertEquals(Collections.singletonList("fail:null@10.1.2.3"), guard.events);
    }

    // ---------------------------------------------------------------------------------------------
    // the address of the lockout key
    // ---------------------------------------------------------------------------------------------

    /**
     * Regression: every request reaches the executor from the gateway, so keying on the peer put all
     * clients of one clientId into a single bucket — anyone who knew a clientId could lock its
     * legitimate callers out, repeatedly. Behind a trusted gateway the key carries the client.
     */
    @Test
    public void aTrustedGatewayPassingTheClientAddressKeysTheGuardOnThatClient() {
        injectTrustedCidrs(GATEWAY + ",192.0.2.0/24");
        tokenService.token = AccessToken.builder().appKey("client-1").accessToken("tk").build();

        controller.generateToken(body("client-1", "sec"), request(GATEWAY, clientIp("203.0.113.5")), response());
        controller.generateToken(body("client-1", "sec"), request("192.0.2.9", clientIp("203.0.113.6")), response());

        assertEquals(Arrays.asList("ok:client-1@203.0.113.5", "ok:client-1@203.0.113.6"), guard.events);
    }

    @Test
    public void aClientAddressFromASourceThatIsNoTrustedGatewayIsNotBelieved() {
        // the list names another network: the peer is not a gateway, so its header is a bare claim
        injectTrustedCidrs("192.0.2.0/24");
        tokenService.generateFailure = new CommonException(ResponseErrorCode.ERROR_CLIENT_FORBIDDEN, "client.secret.invalid");

        controller.generateToken(body("client-1", "bad"), request(GATEWAY, clientIp("203.0.113.5")), response());

        assertEquals("the peer address stays the key's dimension", Collections.singletonList("fail:client-1@" + GATEWAY),
                guard.events);
    }

    @Test
    public void aClientAddressThatIsNoIpLiteralIsNotBelieved() {
        injectTrustedCidrs(GATEWAY);
        tokenService.generateFailure = new CommonException(ResponseErrorCode.ERROR_CLIENT_FORBIDDEN, "client.secret.invalid");
        Map<String, List<String>> headers = new HashMap<>();
        headers.put("X-Forwarded-For", Collections.singletonList("203.0.113.5"));
        headers.put(Constants.REQUEST_HEADER_CLIENT_IP, Arrays.asList("203.0.113.5", "203.0.113.6"));

        controller.generateToken(body("client-1", "bad"), request(GATEWAY, clientIp("203.0.113.5:8080")), response());
        controller.generateToken(body("client-1", "bad"), request(GATEWAY, headers), response());

        assertEquals(Arrays.asList("fail:client-1@" + GATEWAY, "fail:client-1@" + GATEWAY), guard.events);
    }

    @Test
    public void withoutTrustedGatewaysTheHeaderIsIgnoredAndThePeerIsTheKey() {
        tokenService.generateFailure = new CommonException(ResponseErrorCode.ERROR_CLIENT_FORBIDDEN, "client.secret.invalid");

        controller.generateToken(body("client-1", "bad"), request(GATEWAY, clientIp("203.0.113.5")), response());

        assertEquals("the shipped default keeps the previous behavior", Collections.singletonList("fail:client-1@" + GATEWAY),
                guard.events);
    }

    /** With the real guard: the lock of one client does not touch another, and a forged header opens no bucket. */
    @Test
    public void theLockoutIsPerClientBehindTheGatewayAndCannotBeSplitFromOutside() throws Exception {
        ClientTokenGuard realGuard = new ClientTokenGuard();
        DataTaskTestSupport.setField(realGuard, "failLockThreshold", 1);
        inject("clientTokenGuard", realGuard);
        injectTrustedCidrs(GATEWAY);
        tokenService.generateFailure = new CommonException(ResponseErrorCode.ERROR_CLIENT_FORBIDDEN, "client.secret.invalid");

        // one client of the gateway fails once: its own bucket locks
        fail("client-1", GATEWAY, "203.0.113.5");
        assertEquals(Integer.valueOf(429), generate("client-1", GATEWAY, "203.0.113.5"));
        // another client, same clientId: not locked
        tokenService.generateFailure = null;
        assertEquals("another client has its own bucket", Integer.valueOf(0), generate("client-1", GATEWAY, "203.0.113.6"));

        // a caller that is no gateway fails once, then claims another address: still the same (locked) bucket
        tokenService.generateFailure = new CommonException(ResponseErrorCode.ERROR_CLIENT_FORBIDDEN, "client.secret.invalid");
        fail("client-1", "198.51.100.1", "203.0.113.7");
        assertEquals(Integer.valueOf(429), generate("client-1", "198.51.100.1", "203.0.113.8"));
        assertEquals(Integer.valueOf(429), generate("client-1", "198.51.100.1"));
    }

    private void fail(String clientId, String peer, String clientIp) {
        assertEquals(Integer.valueOf(ResponseErrorCode.ERROR_CLIENT_FORBIDDEN.getCode()),
                generate(clientId, peer, clientIp));
    }

    private Integer generate(String clientId, String peer, String... clientIp) {
        return controller.generateToken(body(clientId, "secret"), request(peer, clientIp.length > 0 ? clientIp(clientIp[0]) : Collections.emptyMap()),
                response()).getCode();
    }

    private void injectTrustedCidrs(String cidrs) {
        try {
            inject("trustedCidrs", cidrs);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, String> body(String clientId, String secret) {
        Map<String, String> map = new HashMap<>();
        map.put("clientId", clientId);
        map.put("secret", secret);
        return map;
    }

    private static Map<String, List<String>> clientIp(String... values) {
        return Collections.singletonMap(Constants.REQUEST_HEADER_CLIENT_IP, Arrays.asList(values));
    }

    private HttpServletRequest request(String remoteAddr) {
        return request(remoteAddr, Collections.emptyMap());
    }

    private HttpServletRequest request(String remoteAddr, Map<String, List<String>> headers) {
        return (HttpServletRequest) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{HttpServletRequest.class},
                (p, m, a) -> {
                    switch (m.getName()) {
                        case "getRemoteAddr":
                            return remoteAddr;
                        case "getHeader": {
                            List<String> values = headers.get(String.valueOf(a[0]));
                            return null == values || values.isEmpty() ? null : values.get(0);
                        }
                        case "getHeaders": {
                            List<String> values = headers.get(String.valueOf(a[0]));
                            return null == values ? Collections.emptyEnumeration() : Collections.enumeration(values);
                        }
                        default:
                            return null;
                    }
                });
    }

    private HttpServletResponse response() {
        return (HttpServletResponse) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{HttpServletResponse.class},
                (p, m, a) -> {
                    if ("setStatus".equals(m.getName())) {
                        statusesSet.add((Integer) a[0]);
                        statusRef[0] = (Integer) a[0];
                        return null;
                    }
                    return null;
                });
    }

    private void inject(String name, Object value) throws Exception {
        Field field = ClientTokenController.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(controller, value);
    }

    private static class StubTokenService extends ClientTokenService {
        AccessToken token;
        RuntimeException generateFailure;
        String lastClientId;
        String lastSecret;

        @Override
        public AccessToken generateToken(String clientId, String clientSecret) {
            lastClientId = clientId;
            lastSecret = clientSecret;
            if (null != generateFailure) {
                throw generateFailure;
            }
            return token;
        }
    }

    private static class StubGuard extends ClientTokenGuard {
        CommonException checkAllowedFailure;
        final List<String> events = new CopyOnWriteArrayList<>();

        @Override
        public void checkAllowed(String clientId, String remoteAddr) {
            if (null != checkAllowedFailure) {
                throw checkAllowedFailure;
            }
        }

        @Override
        public void recordSuccess(String clientId, String remoteAddr) {
            events.add("ok:" + clientId + "@" + remoteAddr);
        }

        @Override
        public void recordFailure(String clientId, String remoteAddr) {
            events.add("fail:" + clientId + "@" + remoteAddr);
        }
    }
}
