// Use of this source code is governed by a BSD-style license
package com.cs.manager.controller;

import com.cs.common.consts.Constants;
import com.cs.common.dto.ResultEntity;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.core.dto.SystemUserDetailResponse;
import com.cs.core.service.SystemUserService;
import com.cs.manager.config.LoginGuard;
import com.cs.manager.service.PermissionService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.security.authorization.AuthorizationDeniedException;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * The user-detail endpoints carry no matrix cell on purpose — they are self-service: an account's
 * profile (name, mail, address) goes to its owner or to an ADMIN, and to nobody else. The
 * self-service password change goes through the login guard (rate limit + lockout).
 */
public class SystemUserControllerTest {

    private static final String REMOTE_ADDR = "10.0.0.9";

    private StubUserService service;
    private StubPermissionService permissionService;
    private RecordingGuard guard;
    private SystemUserController controller;

    @Before
    public void setUp() {
        service = new StubUserService();
        permissionService = new StubPermissionService();
        guard = new RecordingGuard();
        controller = new SystemUserController();
        DataTaskTestSupport.setField(controller, "systemUserService", service);
        DataTaskTestSupport.setField(controller, "permissionService", permissionService);
        DataTaskTestSupport.setField(controller, "loginGuard", guard);
    }

    /** A request of {@code username}, as the token filter leaves it behind; remote address 10.0.0.9. */
    private static HttpServletRequest caller(String username) {
        return (HttpServletRequest) Proxy.newProxyInstance(SystemUserControllerTest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (p, m, a) -> {
                    if ("getAttribute".equals(m.getName())) {
                        return username;
                    }
                    if ("getRemoteAddr".equals(m.getName())) {
                        return REMOTE_ADDR;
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

    @Test
    public void ownerReadsOwnProfileByNameAndById() {
        assertEquals("alice", controller.getUserByName("alice", caller("alice")).getData().getUsername());
        assertEquals("alice", controller.getUserById(7L, caller("alice")).getData().getUsername());
        assertEquals("self-service needs no admin check", 0, permissionService.adminChecks);
    }

    /**
     * Regression: both endpoints took any id or username, so every logged-in account could read
     * every other account's name, mail and address.
     */
    @Test
    public void anotherAccountsProfileIsRefusedForAPlainUser() {
        try {
            controller.getUserByName("alice", caller("bob"));
            fail("a plain user must not read another account's profile");
        } catch (AuthorizationDeniedException expected) {
            // refused before the profile is read
            assertNull(service.requestedUsername);
        }

        try {
            controller.getUserById(7L, caller("bob"));
            fail("a plain user must not read another account's profile by id");
        } catch (AuthorizationDeniedException expected) {
            // refused
        }
        assertEquals(2, permissionService.adminChecks);
    }

    @Test
    public void adminReadsAnyProfile() {
        permissionService.admin = true;

        assertEquals("alice", controller.getUserByName("alice", caller("admin-root")).getData().getUsername());
        assertEquals("alice", controller.getUserById(7L, caller("admin-root")).getData().getUsername());
        assertEquals(2, permissionService.adminChecks);
    }

    // ------------------------------------------------------------------
    // change own password: guarded like the login endpoint
    // ------------------------------------------------------------------

    /**
     * Regression: the endpoint had no rate limit and no lockout, so whoever held a stolen session
     * could guess the account's password online — and a success turned into a lasting takeover.
     */
    @Test
    public void aWrongOldPasswordCountsAgainstTheLoginGuard() {
        service.passwordChangeFailure =
                new CommonException(ResponseErrorCode.ERROR_USER_PASSWORD_WRONG, "wrong");

        try {
            controller.changeOwnPassword(caller("alice"), "old", "new-password");
            fail("the wrong old password must still be refused");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_USER_PASSWORD_WRONG, e.getCode());
        }
        Assert.assertEquals(1, guard.failures);
        Assert.assertEquals(0, guard.successes);
    }

    @Test
    public void aRejectedNewPasswordIsNotCountedAsAGuess() {
        // the length policy refuses the new password: that says nothing about whether the old one was known
        service.passwordChangeFailure =
                new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "user.password.length.invalid");

        try {
            controller.changeOwnPassword(caller("alice"), "old", "short");
            fail("expected the length policy to refuse");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        Assert.assertEquals(0, guard.failures);
        Assert.assertEquals(0, guard.successes);
    }

    @Test
    public void aSuccessfulChangeClearsTheFailureCount() {
        controller.changeOwnPassword(caller("alice"), "old", "new-password");

        Assert.assertEquals(1, service.passwordChanges);
        Assert.assertEquals(1, guard.successes);
        Assert.assertEquals(0, guard.failures);
        // the guard is consulted for the caller's own account and address, before anything is checked
        Assert.assertArrayEquals(new Object[]{"alice", REMOTE_ADDR}, guard.lastKey);
    }

    @Test
    public void aLockedOutCallerIsRefusedBeforeThePasswordIsChecked() {
        guard.refuse = true;

        try {
            controller.changeOwnPassword(caller("alice"), "old", "new-password");
            fail("expected the lockout to refuse");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS, e.getCode());
        }
        Assert.assertEquals("the old password must not even be verified while locked out",
                0, service.passwordChanges);
    }

    // The address of that guard's key: the client a trusted proxy passed through (LoginGuard.clientAddress,
    // the one judge), else the peer — the endpoint reads the header nowhere of its own.

    /** A request of {@code username} from peer {@code remoteAddr} carrying the given client-IP header values. */
    private static HttpServletRequest proxiedCaller(String username, String remoteAddr, String... clientIpHeaders) {
        Map<String, List<String>> headers =
                Collections.singletonMap(Constants.REQUEST_HEADER_CLIENT_IP, Arrays.asList(clientIpHeaders));
        return (HttpServletRequest) Proxy.newProxyInstance(SystemUserControllerTest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (p, m, a) -> {
                    if ("getAttribute".equals(m.getName())) {
                        return username;
                    }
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

    /**
     * Regression: behind the gateway every session's address was the gateway's, so the lockout bucket
     * of a password guess was the gateway's — one guesser could lock every account out of changing
     * its password. Behind a trusted proxy the key carries the client the proxy passed through.
     */
    @Test
    public void thePasswordGuardIsAskedAboutTheClientATrustedProxyPassedThrough() {
        DataTaskTestSupport.setField(guard, "trustedProxyCidrs", "10.9.9.9");

        controller.changeOwnPassword(proxiedCaller("alice", "10.9.9.9", "203.0.113.5"), "old", "new-password");

        Assert.assertEquals(1, guard.successes);
        Assert.assertArrayEquals(new Object[]{"alice", "203.0.113.5"}, guard.lastKey);
    }

    @Test
    public void aForgedClientAddressFromAnUntrustedPeerStaysOnThePeerAddress() {
        DataTaskTestSupport.setField(guard, "trustedProxyCidrs", "192.0.2.0/24");

        controller.changeOwnPassword(proxiedCaller("alice", "10.9.9.9", "203.0.113.5"), "old", "new-password");
        Assert.assertArrayEquals("not a trusted proxy: the header is a bare claim",
                new Object[]{"alice", "10.9.9.9"}, guard.lastKey);

        // and without any trusted proxies — the shipped default — nothing changes at all
        DataTaskTestSupport.setField(guard, "trustedProxyCidrs", "");
        controller.changeOwnPassword(proxiedCaller("alice", "10.9.9.9", "unknown"), "old", "new-password");
        Assert.assertArrayEquals(new Object[]{"alice", "10.9.9.9"}, guard.lastKey);
    }

    /** The login guard as this endpoint uses it: the key it was asked about, and counts. */
    private static class RecordingGuard extends LoginGuard {
        Object[] lastKey;
        int failures;
        int successes;
        boolean refuse;

        @Override
        public void checkAllowed(String username, String remoteAddr) {
            lastKey = new Object[]{username, remoteAddr};
            if (refuse) {
                throw new CommonException(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS, "token.rate.limited");
            }
        }

        @Override
        public void recordFailure(String username, String remoteAddr) {
            failures++;
        }

        @Override
        public void recordSuccess(String username, String remoteAddr) {
            successes++;
        }
    }

    private static class StubUserService extends SystemUserService {
        String requestedUsername;
        int passwordChanges;
        RuntimeException passwordChangeFailure;

        @Override
        public void changeOwnPassword(HttpServletRequest request, String oldPassword, String newPassword) {
            passwordChanges++;
            if (null != passwordChangeFailure) {
                throw passwordChangeFailure;
            }
        }

        @Override
        public SystemUserDetailResponse getUserDetailByUsername(String username) {
            requestedUsername = username;
            return detail();
        }

        @Override
        public SystemUserDetailResponse getUserDetailById(Long id) {
            return detail();
        }

        private static SystemUserDetailResponse detail() {
            SystemUserDetailResponse detail = new SystemUserDetailResponse();
            detail.setId(7L);
            detail.setUsername("alice");
            detail.setRealName("Alice");
            detail.setEmail("alice@example.com");
            return detail;
        }
    }

    private static class StubPermissionService extends PermissionService {
        boolean admin = false;
        int adminChecks;

        @Override
        public void checkAdminCurrent() {
            adminChecks++;
            if (!admin) {
                throw new AuthorizationDeniedException("admin only");
            }
        }
    }
}
