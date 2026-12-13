// Use of this source code is governed by a BSD-style license
package com.cs.manager.controller;

import com.cs.common.consts.Constants;
import com.cs.common.dto.AccessToken;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.core.dto.UserLoginRequest;
import com.cs.core.service.SystemUserService;
import com.cs.manager.WarnLogCapture;
import com.cs.manager.config.LoginGuard;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * The failure line of {@code POST /user/login}: the username and the address are the caller's
 * choice, the logback pattern prints {@code %msg} unescaped, and the line used to carry both as
 * sent — a CR/LF in the username forged log lines on an endpoint anyone can reach.
 *
 * <p>And the address the lockout is keyed on: the client a trusted gateway passed through, never
 * the gateway itself and never a caller's own claim.
 */
public class AuthenticationControllerTest {

    private static final String GATEWAY = "10.9.9.9";

    private static HttpServletRequest requestFrom(final String remoteAddr) {
        return requestFrom(remoteAddr, Collections.<String, List<String>>emptyMap());
    }

    /** A request of peer {@code remoteAddr} carrying the given headers (name → values). */
    private static HttpServletRequest requestFrom(final String remoteAddr, final Map<String, List<String>> headers) {
        return (HttpServletRequest) Proxy.newProxyInstance(AuthenticationControllerTest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (p, m, a) -> {
                    if ("getRemoteAddr".equals(m.getName())) {
                        return remoteAddr;
                    }
                    if ("getHeaders".equals(m.getName())) {
                        List<String> values = headers.get(String.valueOf(a[0]));
                        return null == values ? Collections.emptyEnumeration() : Collections.enumeration(values);
                    }
                    if ("getHeader".equals(m.getName())) {
                        List<String> values = headers.get(String.valueOf(a[0]));
                        return null == values || values.isEmpty() ? null : values.get(0);
                    }
                    if ("hashCode".equals(m.getName())) {
                        return System.identityHashCode(p);
                    }
                    if ("equals".equals(m.getName())) {
                        return p == a[0];
                    }
                    return null;
                });
    }

    private static Map<String, List<String>> clientIp(String... values) {
        return Collections.singletonMap(Constants.REQUEST_HEADER_CLIENT_IP, Arrays.asList(values));
    }

    /** A login service that refuses every credential with the generic failure. */
    private static SystemUserService alwaysRefusing() {
        return new SystemUserService() {
            @Override
            public AccessToken login(String username, String password) {
                throw new CommonException(ResponseErrorCode.ERROR_USER_PASSWORD_WRONG, "auth.login.failed");
            }
        };
    }

    /** A real guard whose lockout needs a single failure (its settings are package-private). */
    private static LoginGuard lockAfterOneFailure() {
        LoginGuard guard = new LoginGuard();
        DataTaskTestSupport.setField(guard, "failLockThreshold", 1);
        return guard;
    }

    /** A guard that only records the key each guarded call was about; its decision is always "allowed". */
    private static class RecordingGuard extends LoginGuard {
        Object[] lastKey;

        @Override
        public void checkAllowed(String username, String remoteAddr) {
            lastKey = new Object[]{username, remoteAddr};
        }

        @Override
        public void recordFailure(String username, String remoteAddr) {
            lastKey = new Object[]{username, remoteAddr};
        }

        @Override
        public void recordSuccess(String username, String remoteAddr) {
            lastKey = new Object[]{username, remoteAddr};
        }
    }

    private static AuthenticationController controllerWith(SystemUserService service, LoginGuard guard) {
        AuthenticationController controller = new AuthenticationController();
        DataTaskTestSupport.setField(controller, "systemUserService", service);
        DataTaskTestSupport.setField(controller, "loginGuard", guard);
        return controller;
    }

    private static UserLoginRequest credentials(String username) {
        UserLoginRequest request = new UserLoginRequest();
        request.setUsername(username);
        request.setPassword("guess");
        return request;
    }

    private static void assertRefusedAsWrongPassword(AuthenticationController controller, UserLoginRequest request,
                                                     HttpServletRequest httpRequest) {
        try {
            controller.login(request, httpRequest);
            fail("expected the login to be refused");
        } catch (CommonException e) {
            assertEquals(ResponseErrorCode.ERROR_USER_PASSWORD_WRONG, e.getCode());
        }
    }

    @Test
    public void failedLoginIsLoggedWithoutTheLineBreaksOfUsernameOrAddress() {
        AuthenticationController controller = controllerWith(alwaysRefusing(), lockAfterOneFailure());
        UserLoginRequest request = new UserLoginRequest();
        request.setUsername("admin\r\n[INFO ] forged line");
        request.setPassword("guess");

        WarnLogCapture captured = WarnLogCapture.attach(AuthenticationController.class);
        try {
            controller.login(request, requestFrom("10.0.0.1\n[WARN ] forged"));
            fail("expected the login to be refused");
        } catch (CommonException e) {
            assertEquals(ResponseErrorCode.ERROR_USER_PASSWORD_WRONG, e.getCode());
        }

        List<String> messages = captured.messages();
        assertEquals("one line for the failure", 1, messages.size());
        String line = messages.get(0);
        assertFalse(line, line.contains("\n") || line.contains("\r"));
        assertTrue(line, line.contains("Login failed for username [admin[INFO ] forged line] "
                + "from [10.0.0.1[WARN ] forged]"));
    }

    /** Cleaning the log line must not detach the failure from the lockout bucket it belongs to. */
    @Test
    public void aFailedLoginStillLocksTheAccountItNamed() {
        AuthenticationController controller = controllerWith(alwaysRefusing(), lockAfterOneFailure());
        UserLoginRequest request = credentials("admin");
        HttpServletRequest httpRequest = requestFrom("10.0.0.1");

        try {
            controller.login(request, httpRequest);
            fail("expected the login to be refused");
        } catch (CommonException e) {
            assertEquals(ResponseErrorCode.ERROR_USER_PASSWORD_WRONG, e.getCode());
        }
        try {
            controller.login(request, httpRequest);
            fail("expected the second attempt to hit the lockout");
        } catch (CommonException e) {
            assertEquals(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS, e.getCode());
        }
    }

    // ---------------------------------------------------------------------------------------------
    // the address of the lockout key
    // ---------------------------------------------------------------------------------------------

    /**
     * Regression: every login arrives from the gateway, so the key was {@code username@gateway} and
     * anyone who knew a username could lock that account — the administrator included — by failing
     * five times, over and over. Behind a trusted gateway the key carries the client instead.
     */
    @Test
    public void behindATrustedProxyTheGuardIsAskedAboutTheClientTheProxyPassedThrough() {
        RecordingGuard guard = new RecordingGuard();
        DataTaskTestSupport.setField(guard, "trustedProxyCidrs", "10.9.9.9");
        AuthenticationController controller = controllerWith(alwaysRefusing(), guard);

        assertRefusedAsWrongPassword(controller, credentials("admin"),
                requestFrom(GATEWAY, clientIp("203.0.113.5")));

        assertArrayEquals(new Object[]{"admin", "203.0.113.5"}, guard.lastKey);
    }

    @Test
    public void aClientAddressFromAPeerThatIsNoTrustedProxyIsNotBelieved() {
        RecordingGuard guard = new RecordingGuard();
        DataTaskTestSupport.setField(guard, "trustedProxyCidrs", "192.0.2.0/24");
        AuthenticationController controller = controllerWith(alwaysRefusing(), guard);

        assertRefusedAsWrongPassword(controller, credentials("admin"),
                requestFrom(GATEWAY, clientIp("203.0.113.5")));

        assertArrayEquals("the peer address stays the key's dimension", new Object[]{"admin", GATEWAY}, guard.lastKey);
    }

    /** The shipped default — no trusted proxies configured — is the behavior before the property existed. */
    @Test
    public void withoutTrustedProxiesThePeerAddressIsTheKey() {
        RecordingGuard guard = new RecordingGuard();
        AuthenticationController controller = controllerWith(alwaysRefusing(), guard);

        assertRefusedAsWrongPassword(controller, credentials("admin"),
                requestFrom(GATEWAY, clientIp("203.0.113.5")));

        assertArrayEquals(new Object[]{"admin", GATEWAY}, guard.lastKey);
    }

    @Test
    public void aClientAddressThatIsNoIpLiteralIsNotBelieved() {
        RecordingGuard guard = new RecordingGuard();
        DataTaskTestSupport.setField(guard, "trustedProxyCidrs", GATEWAY);
        AuthenticationController controller = controllerWith(alwaysRefusing(), guard);

        for (String value : new String[]{"unknown", "client.example", "203.0.113.5:8080"}) {
            assertRefusedAsWrongPassword(controller, credentials("admin"), requestFrom(GATEWAY, clientIp(value)));
            assertArrayEquals("not an address: [" + value + "]", new Object[]{"admin", GATEWAY}, guard.lastKey);
        }
        assertRefusedAsWrongPassword(controller, credentials("admin"),
                requestFrom(GATEWAY, clientIp("203.0.113.5", "203.0.113.6")));
        assertArrayEquals("several values name no single client", new Object[]{"admin", GATEWAY}, guard.lastKey);
    }

    /** The lock itself follows the key: one client's lockout does not reach another client of the same account. */
    @Test
    public void theLockoutIsPerClientBehindATrustedProxy() {
        LoginGuard guard = lockAfterOneFailure();
        DataTaskTestSupport.setField(guard, "trustedProxyCidrs", GATEWAY);
        AuthenticationController controller = controllerWith(alwaysRefusing(), guard);

        assertRefusedAsWrongPassword(controller, credentials("admin"), requestFrom(GATEWAY, clientIp("203.0.113.5")));
        try {
            controller.login(credentials("admin"), requestFrom(GATEWAY, clientIp("203.0.113.5")));
            fail("expected the second attempt of that client to hit the lockout");
        } catch (CommonException e) {
            assertEquals(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS, e.getCode());
        }
        // another client of the same gateway, same account: its own bucket, the password is judged again
        assertRefusedAsWrongPassword(controller, credentials("admin"), requestFrom(GATEWAY, clientIp("203.0.113.6")));
    }

    /** A forged header from a peer that is no gateway opens no second bucket for the same peer. */
    @Test
    public void aForgedHeaderCannotSplitTheLockoutFromAnUntrustedPeer() {
        LoginGuard guard = lockAfterOneFailure();
        DataTaskTestSupport.setField(guard, "trustedProxyCidrs", "192.0.2.0/24");
        AuthenticationController controller = controllerWith(alwaysRefusing(), guard);

        assertRefusedAsWrongPassword(controller, credentials("admin"), requestFrom(GATEWAY, clientIp("203.0.113.5")));
        try {
            controller.login(credentials("admin"), requestFrom(GATEWAY, clientIp("203.0.113.6")));
            fail("expected the peer's bucket to stay locked");
        } catch (CommonException e) {
            assertEquals(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS, e.getCode());
        }
    }
}
