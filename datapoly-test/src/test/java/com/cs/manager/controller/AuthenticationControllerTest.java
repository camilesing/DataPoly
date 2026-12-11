// Use of this source code is governed by a BSD-style license
package com.cs.manager.controller;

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
import java.util.List;

import static org.junit.Assert.*;

/**
 * The failure line of {@code POST /user/login}: the username and the address are the caller's
 * choice, the logback pattern prints {@code %msg} unescaped, and the line used to carry both as
 * sent — a CR/LF in the username forged log lines on an endpoint anyone can reach.
 */
public class AuthenticationControllerTest {

    private static HttpServletRequest requestFrom(final String remoteAddr) {
        return (HttpServletRequest) Proxy.newProxyInstance(AuthenticationControllerTest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (p, m, a) -> {
                    if ("getRemoteAddr".equals(m.getName())) {
                        return remoteAddr;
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

    @Test
    public void failedLoginIsLoggedWithoutTheLineBreaksOfUsernameOrAddress() {
        AuthenticationController controller = new AuthenticationController();
        DataTaskTestSupport.setField(controller, "systemUserService", alwaysRefusing());
        DataTaskTestSupport.setField(controller, "loginGuard", lockAfterOneFailure());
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
        AuthenticationController controller = new AuthenticationController();
        DataTaskTestSupport.setField(controller, "systemUserService", alwaysRefusing());
        DataTaskTestSupport.setField(controller, "loginGuard", lockAfterOneFailure());
        UserLoginRequest request = new UserLoginRequest();
        request.setUsername("admin");
        request.setPassword("guess");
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
}
