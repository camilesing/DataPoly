// Use of this source code is governed by a BSD-style license
package com.cs.manager.service;

import com.cs.common.consts.PermissionModule;
import com.cs.common.consts.UserRole;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.common.util.PasswordUtils;
import com.cs.core.dto.SystemUserCreateRequest;
import com.cs.core.dto.SystemUserResetPasswordRequest;
import com.cs.core.dto.SystemUserUpdateRequest;
import com.cs.core.dto.UserPermissionResponse;
import com.cs.core.dto.UserPermissionSaveRequest;
import com.cs.core.service.LoginSessionService;
import com.cs.persistence.dao.LoginTokenDao;
import com.cs.persistence.dao.SystemUserDao;
import com.cs.persistence.dao.UserPermissionDao;
import com.cs.persistence.entity.SystemUserEntity;
import com.cs.persistence.entity.UserPermissionEntity;
import org.junit.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Admin console guards on fake DAOs: the self-modification and last-admin protections, the
 * all-sessions revocation behind a password reset, and the strict parsing of permission saves.
 */
public class SystemUserManageServiceTest {

    private FakeUserDao userDao;
    private RecordingPermissionDao permissionDao;
    private RecordingLoginSessionService loginSessionService;
    private SystemUserManageService service;

    @Before
    public void setUp() {
        userDao = new FakeUserDao();
        permissionDao = new RecordingPermissionDao();
        loginSessionService = new RecordingLoginSessionService();
        service = new SystemUserManageService();
        setField(service, "systemUserDao", userDao);
        setField(service, "userPermissionDao", permissionDao);
        setField(service, "loginSessionService", loginSessionService);
        setField(service, "permissionService", newPermissionService(permissionDao));
    }

    @Test
    public void createRejectsADuplicateUsername() {
        userDao.users.put("test", user("test", "USER"));
        try {
            service.create(createRequest("test", "USER"));
            Assert.fail("expected duplicate rejection");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_ALREADY_EXISTS, e.getCode());
        }
    }

    /**
     * Regression: the name lookup before the insert is not atomic with it. A concurrent create of
     * the same username is turned away by the unique index, and that used to surface as a 500.
     */
    @Test
    public void createTurnsAConcurrentDuplicateIntoAlreadyExists() {
        userDao.failInsertWithDuplicate = true;
        try {
            service.create(createRequest("racing", "USER"));
            Assert.fail("expected duplicate rejection");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_ALREADY_EXISTS, e.getCode());
        }
    }

    /**
     * Regression: a body carrying only the id left MyBatis-Plus with no column to SET, and the
     * database answered a syntax error — a 500 for a harmless request. Nothing to change, nothing written.
     */
    @Test
    public void updateWithNothingToChangeWritesNothing() {
        userDao.users.put("test", user("test", "USER"));
        SystemUserUpdateRequest onlyId = new SystemUserUpdateRequest();
        onlyId.setId(user("test", null).getId());

        service.update(onlyId, "admin");

        Assert.assertTrue(userDao.updated.isEmpty());
    }

    /** Role and lock state equal to the stored ones are "unchanged" too. */
    @Test
    public void updateSendingTheStoredRoleAndLockStateWritesNothing() {
        userDao.users.put("test", user("test", "USER"));

        service.update(updateRequest("test", "USER", Boolean.FALSE), "admin");

        Assert.assertTrue(userDao.updated.isEmpty());
    }

    @Test
    public void updateStillWritesAProfileFieldOnItsOwn() {
        userDao.users.put("test", user("test", "USER"));
        SystemUserUpdateRequest request = new SystemUserUpdateRequest();
        request.setId(user("test", null).getId());
        request.setEmail("new@example.com");

        service.update(request, "admin");

        Assert.assertEquals(1, userDao.updated.size());
        Assert.assertEquals("new@example.com",
                userDao.updated.get(String.valueOf(user("test", null).getId())).getEmail());
    }

    /**
     * The "last usable ADMIN" count and the update below it are two statements. Without serialization
     * two concurrent requests could each see the other ADMIN as the remaining one and leave the system
     * without any; the single-replica manager serializes them on the service (see the method comment).
     */
    @Test
    public void updateIsSerializedSoTheLastAdminCheckAndTheUpdateAreOneStep() throws Exception {
        Assert.assertTrue(java.lang.reflect.Modifier.isSynchronized(SystemUserManageService.class
                .getMethod("update", SystemUserUpdateRequest.class, String.class).getModifiers()));
    }

    @Test
    public void createHashesAFreshSaltPerUser() {
        service.create(createRequest("newcomer", "USER"));
        service.create(createRequest("latecomer", "USER"));
        SystemUserEntity newcomer = userDao.users.get("newcomer");
        SystemUserEntity latecomer = userDao.users.get("latecomer");
        Assert.assertNotNull(newcomer);
        Assert.assertNotNull(latecomer);
        Assert.assertEquals(UserRole.USER.name(), newcomer.getRole());
        Assert.assertEquals(Boolean.FALSE, newcomer.getLocked());
        Assert.assertNotEquals("plain", newcomer.getPassword());
        Assert.assertTrue(newcomer.getPassword(), newcomer.getPassword().startsWith("$2"));
        // the stored hash verifies against the stored salt
        Assert.assertEquals(newcomer.getPassword(), PasswordUtils.encryptPassword("longenough", newcomer.getSalt()));
        Assert.assertEquals(latecomer.getPassword(), PasswordUtils.encryptPassword("longenough", latecomer.getSalt()));
        // one salt per user, even for the same password: a shared salt would turn one cracked hash
        // into every account behind that password
        Assert.assertNotNull(newcomer.getSalt());
        Assert.assertNotEquals("every user must get a salt of their own", newcomer.getSalt(), latecomer.getSalt());
        Assert.assertNotEquals(newcomer.getPassword(), latecomer.getPassword());
    }

    /** Fails unless {@code call} is refused with exactly the invalid-argument code. */
    private static void assertInvalidArgument(Runnable call) {
        CommonException refused = Assert.assertThrows(CommonException.class, call::run);
        Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, refused.getCode());
    }

    @Test
    public void updateRejectsChangingYourOwnRoleOrLock() {
        userDao.users.put("test", user("test", "ADMIN"));
        userDao.users.put("other", user("other", "USER"));

        SystemUserUpdateRequest selfRole = updateRequest("test", "USER", null);
        try {
            service.update(selfRole, "test");
            Assert.fail("expected self-role rejection");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }

        SystemUserUpdateRequest selfLock = updateRequest("test", null, Boolean.TRUE);
        try {
            service.update(selfLock, "test");
            Assert.fail("expected self-lock rejection");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void updateRejectsDemotingOrLockingTheLastUsableAdmin() {
        userDao.users.put("solo", user("solo", "ADMIN"));
        SystemUserUpdateRequest demote = updateRequest("solo", "USER", null);
        try {
            service.update(demote, "other-admin");
            Assert.fail("expected last-admin rejection");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }

        SystemUserUpdateRequest lock = updateRequest("solo", null, Boolean.TRUE);
        try {
            service.update(lock, "other-admin");
            Assert.fail("expected last-admin rejection");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        Assert.assertTrue(userDao.updated.isEmpty());
    }

    @Test
    public void updateDemotesWhenAnotherAdminRemains() {
        userDao.users.put("solo", user("solo", "ADMIN"));
        userDao.users.put("backup", user("backup", "ADMIN"));
        service.update(updateRequest("solo", "USER", null), "backup");
        Assert.assertEquals(UserRole.USER.name(),
                userDao.updated.get(String.valueOf(user("solo", null).getId())).getRole());
    }

    @Test
    public void updateCanUnlockAnotherAdminWhileYouAreTheOnlyUsableOne() {
        // Regression: unlocking a locked ADMIN counted as "removing a usable admin", so with a single
        // unlocked admin nobody could ever unlock a colleague — and the error blamed "last admin"
        SystemUserEntity peer = user("peer", "ADMIN");
        peer.setLocked(true);
        userDao.users.put("peer", peer);
        userDao.users.put("solo", user("solo", "ADMIN"));

        service.update(updateRequest("peer", null, Boolean.FALSE), "solo");

        Assert.assertEquals(Boolean.FALSE,
                userDao.updated.get(String.valueOf(peer.getId())).getLocked());
    }

    @Test
    public void updateCanDemoteALockedAdminWhileYouAreTheOnlyUsableOne() {
        SystemUserEntity peer = user("peer", "ADMIN");
        peer.setLocked(true);
        userDao.users.put("peer", peer);
        userDao.users.put("solo", user("solo", "ADMIN"));

        service.update(updateRequest("peer", "USER", null), "solo");

        Assert.assertEquals(UserRole.USER.name(),
                userDao.updated.get(String.valueOf(peer.getId())).getRole());
    }

    @Test
    public void updateOfAPlainUserNeedsNoAdminQuorum() {
        userDao.users.put("test", user("test", "USER"));
        service.update(updateRequest("test", "USER", Boolean.TRUE), "admin");
        Assert.assertEquals(Boolean.TRUE,
                userDao.updated.get(String.valueOf(user("test", null).getId())).getLocked());
    }

    @Test
    public void resetPasswordRotatesSaltAndRevokesEverySession() {
        userDao.users.put("test", user("test", "USER"));
        SystemUserResetPasswordRequest request = new SystemUserResetPasswordRequest();
        request.setUsername("test");
        request.setNewPassword("rotated-pass");
        service.resetPassword(request);

        Assert.assertEquals(1, loginSessionService.revokedAllUsernames.size());
        Assert.assertEquals("test", loginSessionService.revokedAllUsernames.get(0));
        // a reset rotates the salt together with the hash — the old credential is not reusable
        Assert.assertNotEquals("$2a$10$datapolyoldsalt000000000", userDao.updatedSalt.get("test"));
        Assert.assertNotEquals("old-hash", userDao.updatedPassword.get("test"));
        Assert.assertTrue(userDao.updatedPassword.get("test"), userDao.updatedPassword.get("test").startsWith("$2"));
    }

    @Test
    public void resetPasswordOfAnUnknownUserFails() {
        try {
            SystemUserResetPasswordRequest request = new SystemUserResetPasswordRequest();
            request.setUsername("ghost");
            request.setNewPassword("rotated-pass");
            service.resetPassword(request);
            Assert.fail("expected not-exists");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_USER_NOT_EXISTS, e.getCode());
        }
    }

    @Test
    public void permissionSaveRejectsUnknownModuleActionAndDuplicates() {
        userDao.users.put("test", user("test", "USER"));

        // a wrong module, a wrong action and a doubled module are all the caller's mistake: the
        // invalid-argument code, never an anonymous server error
        assertInvalidArgument(() -> service.replacePermissions(save("test", item("HACKME", "R"))));
        assertInvalidArgument(() -> service.replacePermissions(save("test", item("DATASOURCE", "Z"))));
        assertInvalidArgument(() -> service.replacePermissions(save("test",
                item("DATASOURCE", "R"), item("DATASOURCE", "C"))));
        Assert.assertTrue(permissionDao.replaced.isEmpty());
    }

    @Test
    public void permissionSaveKeepsAnExplicitEmptyRowAndJoinsActions() {
        userDao.users.put("test", user("test", "USER"));
        service.replacePermissions(save("test",
                item("DATASOURCE", Arrays.asList("R", "C", "U")),
                item("FIREWALL", new ArrayList<>())));

        List<UserPermissionEntity> rows = permissionDao.replaced.get("test");
        // the empty item is an explicit "nothing at all, read included", not a drop back to the default
        Assert.assertEquals(2, rows.size());
        Assert.assertEquals("DATASOURCE", rows.get(0).getModule());
        Assert.assertEquals("R,C,U", rows.get(0).getActions());
        Assert.assertEquals("FIREWALL", rows.get(1).getModule());
        Assert.assertEquals("", rows.get(1).getActions());
        Assert.assertEquals("test", rows.get(0).getUsername());
    }

    @Test
    public void effectiveMatrixOfAnotherAccountMarksDefaultsAndCustomizedModules() {
        userDao.users.put("test", user("test", "USER"));
        permissionDao.rows.add(UserPermissionEntity.builder()
                .username("test").module("FIREWALL").actions("").build());
        permissionDao.rows.add(UserPermissionEntity.builder()
                .username("test").module("DATASOURCE").actions("C").build());

        List<UserPermissionResponse> matrix = service.effectiveMatrix("test");

        Map<String, UserPermissionResponse> byModule = new HashMap<>();
        for (UserPermissionResponse entry : matrix) {
            byModule.put(entry.getModule(), entry);
        }
        Assert.assertEquals(PermissionModule.values().length, matrix.size());
        // no row: the read-only default, reported as not customized
        Assert.assertEquals(Collections.singletonList("R"), byModule.get("API").getActions());
        Assert.assertEquals(Boolean.FALSE, byModule.get("API").getCustomized());
        // an explicit row replaces the default exactly: C granted, R taken away
        Assert.assertEquals(Collections.singletonList("C"), byModule.get("DATASOURCE").getActions());
        Assert.assertEquals(Boolean.TRUE, byModule.get("DATASOURCE").getCustomized());
        // an explicit empty row revokes everything, read included
        Assert.assertTrue(byModule.get("FIREWALL").getActions().isEmpty());
        Assert.assertEquals(Boolean.TRUE, byModule.get("FIREWALL").getCustomized());
    }

    @Test
    public void permissionSaveWithoutItemsWipesEveryRow() {
        userDao.users.put("test", user("test", "USER"));
        UserPermissionSaveRequest request = new UserPermissionSaveRequest();
        request.setUsername("test");

        service.replacePermissions(request);

        List<UserPermissionEntity> rows = permissionDao.replaced.get("test");
        Assert.assertNotNull("the wholesale replace must still run (clearing all rows)", rows);
        Assert.assertTrue(rows.isEmpty());
    }

    private static PermissionService newPermissionService(UserPermissionDao userPermissionDao) {
        PermissionService permissionService = new PermissionService();
        setField(permissionService, "userPermissionDao", userPermissionDao);
        return permissionService;
    }

    private static SystemUserCreateRequest createRequest(String username, String role) {
        SystemUserCreateRequest request = new SystemUserCreateRequest();
        request.setUsername(username);
        request.setPassword("longenough");
        request.setRole(role);
        request.setRealName("Real " + username);
        return request;
    }

    private static SystemUserUpdateRequest updateRequest(String username, String role, Boolean locked) {
        SystemUserEntity target = user(username, null);
        SystemUserUpdateRequest request = new SystemUserUpdateRequest();
        request.setId(target.getId());
        request.setRole(role);
        request.setLocked(locked);
        return request;
    }

    private static UserPermissionSaveRequest save(String username, UserPermissionSaveRequest.Item... items) {
        UserPermissionSaveRequest request = new UserPermissionSaveRequest();
        request.setUsername(username);
        request.setItems(new ArrayList<>(Arrays.asList(items)));
        return request;
    }

    private static UserPermissionSaveRequest.Item item(String module, String... actions) {
        return item(module, Arrays.asList(actions));
    }

    private static UserPermissionSaveRequest.Item item(String module, List<String> actions) {
        UserPermissionSaveRequest.Item item = new UserPermissionSaveRequest.Item();
        item.setModule(module);
        item.setActions(actions);
        return item;
    }

    private static SystemUserEntity user(String username, String role) {
        SystemUserEntity entity = new SystemUserEntity();
        entity.setId((long) (username.hashCode() & 0xffffff));
        entity.setUsername(username);
        entity.setPassword("old-hash");
        entity.setSalt("$2a$10$datapolyoldsalt000000000");
        entity.setLocked(false);
        entity.setRole(role);
        return entity;
    }

    private static void setField(Object target, String name, Object value) {
        try {
            java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static class FakeUserDao extends SystemUserDao {

        private final Map<String, SystemUserEntity> users = new LinkedHashMap<>();
        private final Map<String, SystemUserEntity> updated = new LinkedHashMap<>();
        private final Map<String, String> updatedPassword = new LinkedHashMap<>();
        private final Map<String, String> updatedSalt = new LinkedHashMap<>();
        boolean failInsertWithDuplicate;

        @Override
        public SystemUserEntity getById(Long id) {
            for (SystemUserEntity user : users.values()) {
                if (user.getId().equals(id)) {
                    return user;
                }
            }
            return null;
        }

        @Override
        public SystemUserEntity findByUsername(String username) {
            return users.get(username);
        }

        @Override
        public void insert(SystemUserEntity userEntity) {
            if (failInsertWithDuplicate) {
                throw new org.springframework.dao.DuplicateKeyException("uk_username");
            }
            users.put(userEntity.getUsername(), userEntity);
        }

        @Override
        public long countUnlockedAdmins() {
            long count = 0;
            for (SystemUserEntity user : users.values()) {
                if (UserRole.ADMIN.name().equals(user.getRole()) && !Boolean.TRUE.equals(user.getLocked())) {
                    count++;
                }
            }
            return count;
        }

        @Override
        public void updateUser(SystemUserEntity user) {
            updated.put(String.valueOf(user.getId()), user);
            SystemUserEntity existing = users.get(user.getUsername());
            if (existing != null) {
                if (user.getRole() != null) {
                    existing.setRole(user.getRole());
                }
                if (user.getLocked() != null) {
                    existing.setLocked(user.getLocked());
                }
                if (user.getRealName() != null) {
                    existing.setRealName(user.getRealName());
                }
            }
        }

        @Override
        public void updateUserPasswordAndSalt(String username, String password, String salt) {
            updatedPassword.put(username, password);
            updatedSalt.put(username, salt);
        }
    }

    private static class RecordingPermissionDao extends UserPermissionDao {

        private final Map<String, List<UserPermissionEntity>> replaced = new LinkedHashMap<>();
        private final List<UserPermissionEntity> rows = new ArrayList<>();

        @Override
        public List<UserPermissionEntity> findByUsername(String username) {
            List<UserPermissionEntity> own = new ArrayList<>();
            for (UserPermissionEntity row : rows) {
                if (username.equals(row.getUsername())) {
                    own.add(row);
                }
            }
            return own;
        }

        @Override
        public void replaceByUsername(String username, List<UserPermissionEntity> rows) {
            replaced.put(username, rows);
        }
    }

    /** Records revocations without touching a table; the real class is exercised elsewhere. */
    private static class RecordingLoginSessionService extends LoginSessionService {

        private final List<String> revokedAllUsernames = new ArrayList<>();

        private RecordingLoginSessionService() {
            super(new LoginTokenDao() {
            }, 604800L);
        }

        @Override
        public void revokeAll(String username) {
            revokedAllUsernames.add(username);
        }
    }
}
