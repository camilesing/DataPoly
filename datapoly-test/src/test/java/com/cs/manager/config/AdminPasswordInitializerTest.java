// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.config;

import cn.hutool.crypto.digest.BCrypt;
import com.cs.common.util.PasswordUtils;
import com.cs.core.service.LoginSessionService;
import com.cs.persistence.dao.SystemUserDao;
import com.cs.persistence.entity.SystemUserEntity;
import org.junit.Before;
import org.junit.Test;


import static org.junit.Assert.*;
import static com.cs.testing.ReflectionTestSupport.setField;

/**
 * Drives the seed admin password governance branches with hand-written fakes:
 * override-on-startup (with session revocation), the idempotent skip when the property
 * already matches, the factory-default warning branch, and the swallowed dao failure.
 */
public class AdminPasswordInitializerTest {

    private static class FakeSystemUserDao extends SystemUserDao {
        SystemUserEntity found;
        String updatedUsername;
        String updatedHash;
        int updateCount;
        /** How often the admin row was looked up: "nothing was written" alone cannot tell a
         *  swallowed failure or an empty property from a method that never ran at all. */
        int findCalls;
        boolean fail;

        @Override
        public SystemUserEntity findByUsername(String username) {
            findCalls++;
            if (fail) {
                throw new IllegalStateException("dao down");
            }
            return found;
        }

        @Override
        public void updateUserPassword(String username, String newPassword) {
            this.updatedUsername = username;
            this.updatedHash = newPassword;
            this.updateCount++;
        }
    }

    private static class FakeLoginSessionService extends LoginSessionService {
        int revokeAllCount;
        String revokedUsername;

        FakeLoginSessionService() {
            super(null, LoginSessionService.DEFAULT_TTL_SECONDS);
        }

        @Override
        public void revokeAll(String username) {
            this.revokedUsername = username;
            this.revokeAllCount++;
        }
    }

    private AdminPasswordInitializer initializer;
    private FakeSystemUserDao userDao;
    private FakeLoginSessionService loginSessionService;

    /** bcrypt salts must be real gensalt strings; arbitrary strings are rejected by BCrypt. */
    private static String newSalt() {
        return BCrypt.gensalt();
    }

    @Before
    public void setUp() throws Exception {
        initializer = new AdminPasswordInitializer();
        userDao = new FakeSystemUserDao();
        loginSessionService = new FakeLoginSessionService();
        setField(initializer, "systemUserDao", userDao);
        setField(initializer, "loginSessionService", loginSessionService);
        setField(initializer, "adminPassword", "");
    }

    private SystemUserEntity admin(String passwordHash, String salt) {
        SystemUserEntity admin = new SystemUserEntity();
        admin.setId(1L);
        admin.setUsername("admin");
        admin.setPassword(passwordHash);
        admin.setSalt(salt);
        return admin;
    }

    @Test
    public void missingAdminRowLeavesEverythingUntouched() {
        userDao.found = null;

        initializer.initAdminPassword();

        assertEquals(0, userDao.updateCount);
        assertEquals(0, loginSessionService.revokeAllCount);
        assertEquals("the admin row was looked up and simply not there", 1, userDao.findCalls);
    }

    @Test
    public void propertyOverrideRewritesHashAndRevokesSessions() throws Exception {
        String salt = newSalt();
        userDao.found = admin(PasswordUtils.encryptPassword("old-password", salt), salt);
        setField(initializer, "adminPassword", "brand-new-password");

        initializer.initAdminPassword();

        assertEquals(1, userDao.updateCount);
        assertEquals("admin", userDao.updatedUsername);
        assertEquals(PasswordUtils.encryptPassword("brand-new-password", salt), userDao.updatedHash);
        assertEquals(1, loginSessionService.revokeAllCount);
        assertEquals("admin", loginSessionService.revokedUsername);
    }

    @Test
    public void propertyMatchingStoredHashIsIdempotentAndKeepsSessions() throws Exception {
        String salt = newSalt();
        userDao.found = admin(PasswordUtils.encryptPassword("same-password", salt), salt);
        setField(initializer, "adminPassword", "same-password");

        initializer.initAdminPassword();

        assertEquals(0, userDao.updateCount);
        assertEquals(0, loginSessionService.revokeAllCount);
        assertEquals("the row was read and its hash compared, not skipped", 1, userDao.findCalls);
    }

    @Test
    public void nullStoredHashWithPropertySetStillRotates() throws Exception {
        userDao.found = admin(null, newSalt());
        setField(initializer, "adminPassword", "whatever");

        initializer.initAdminPassword();

        assertEquals(1, userDao.updateCount);
        assertEquals(1, loginSessionService.revokeAllCount);
    }

    @Test
    public void blankPropertyWithFactoryDefaultHashWarnsAndTouchesNothing() {
        userDao.found = admin(AdminPasswordInitializer.DEFAULT_ADMIN_BCRYPT_HASH, newSalt());
        // the branch this case is for: the security warning about the factory default password
        com.cs.manager.WarnLogCapture warned = com.cs.manager.WarnLogCapture.attach(AdminPasswordInitializer.class);
        try {
            initializer.initAdminPassword();

            assertEquals(1, warned.messages().size());
            assertTrue(warned.messages().get(0), warned.messages().get(0).contains("factory default"));
        } finally {
            warned.detach();
        }
        assertEquals(0, userDao.updateCount);
        assertEquals(0, loginSessionService.revokeAllCount);
        assertEquals("the row was read before the warning decision", 1, userDao.findCalls);
    }

    @Test
    public void blankPropertyWithChangedHashDoesNothing() {
        userDao.found = admin(PasswordUtils.encryptPassword("user-changed", newSalt()), newSalt());
        com.cs.manager.WarnLogCapture warned = com.cs.manager.WarnLogCapture.attach(AdminPasswordInitializer.class);
        try {
            initializer.initAdminPassword();
            assertTrue("a changed password raises no factory-default warning: " + warned.messages(),
                    warned.messages().isEmpty());
        } finally {
            warned.detach();
        }
        assertEquals(0, userDao.updateCount);
        assertEquals(0, loginSessionService.revokeAllCount);
        assertEquals("the row was read and its hash compared before nothing was done", 1, userDao.findCalls);
    }

    @Test
    public void daoFailureIsSwallowedToNotBreakStartup() {
        userDao.fail = true;

        initializer.initAdminPassword();

        // the lookup really happened and its failure was swallowed — as opposed to the method never
        // having consulted the database
        assertEquals(1, userDao.findCalls);
        assertEquals(0, userDao.updateCount);
        assertEquals(0, loginSessionService.revokeAllCount);
    }
}
