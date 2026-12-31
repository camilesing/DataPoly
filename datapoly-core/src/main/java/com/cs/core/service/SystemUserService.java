// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.service;

import cn.hutool.core.bean.BeanUtil;
import com.cs.common.dto.AccessToken;
import com.cs.common.exception.*;
import com.cs.common.util.*;
import com.cs.core.dto.SystemUserDetailResponse;
import com.cs.persistence.dao.SystemUserDao;
import com.cs.persistence.entity.SystemUserEntity;
import org.springframework.stereotype.Service;

import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Objects;

@Service
public class SystemUserService {

    /**
     * Anti-enumeration on login failure: when the user does not exist, still run one bcrypt with a fixed salt to equalize timing across branches.
     * The salt must be a valid bcrypt salt ($2a$10$ + 22 alphanumeric chars).
     */
    private static final String DUMMY_BCRYPT_SALT = "$2a$10$DATAPOLYDUMMY0000000000";

    /** Password length policy shared with the admin console DTO validation (8-64 characters). */
    private static final int PASSWORD_MIN_LENGTH = 8;
    private static final int PASSWORD_MAX_LENGTH = 64;

    @Resource
    private SystemUserDao systemUserDao;

    @Resource
    private LoginSessionService loginSessionService;

    public AccessToken login(String username, String password) {
        SystemUserEntity user = systemUserDao.findByUsername(username);
        if (Objects.isNull(user)) {
            // Both branches return the same code and message with equal timing, preventing username enumeration (codes 7/8 no longer differ)
            PasswordUtils.encryptPassword(password, DUMMY_BCRYPT_SALT);
            throw new CommonException(ResponseErrorCode.ERROR_USER_PASSWORD_WRONG, "auth.login.failed");
        }

        String encryptPassword = PasswordUtils.encryptPassword(password, user.getSalt());
        if (!isEqualsConstantTime(encryptPassword, user.getPassword())) {
            throw new CommonException(ResponseErrorCode.ERROR_USER_PASSWORD_WRONG, "auth.login.failed");
        }
        // Judged only after the password matched: checked before it, the lock state would leak to anyone
        // who merely knows a username, while a wrong password must keep answering the same generic failure
        if (Boolean.TRUE.equals(user.getLocked())) {
            throw new CommonException(ResponseErrorCode.ERROR_ACCESS_FORBIDDEN, "auth.token.user.locked");
        }

        String token = loginSessionService.issue(user);
        AccessToken accessTokenWrapper = new AccessToken(user.getRealName(), user.getUsername(), token,
                System.currentTimeMillis() / 1000, loginSessionService.getTtlSeconds(), user.getRole());
        return accessTokenWrapper;
    }

    public void logout(HttpServletRequest request) {
        loginSessionService.revoke(TokenUtils.getRequestToken(request));
    }

    public SystemUserDetailResponse getUserDetailById(Long id) {
        SystemUserEntity user = systemUserDao.getById(id);
        if (Objects.isNull(user)) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, "id=" + id);
        }
        SystemUserDetailResponse detailResponse = new SystemUserDetailResponse();
        BeanUtil.copyProperties(user, detailResponse);
        return detailResponse;
    }

    public SystemUserDetailResponse getUserDetailByUsername(String username) {
        SystemUserEntity user = findByUsername(username);
        if (Objects.isNull(user)) {
            throw new CommonException(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, "username=" + username);
        }

        SystemUserDetailResponse detailResponse = new SystemUserDetailResponse();
        BeanUtil.copyProperties(user, detailResponse);
        return detailResponse;
    }

    public void changeOwnPassword(HttpServletRequest request, String oldPassword, String newPassword) {
        // Same rule as the admin console (SystemUserCreateRequest / SystemUserResetPasswordRequest carry
        // @Size(min = 8, max = 64)): a self-service change must not be the way around it
        if (null == newPassword || newPassword.length() < PASSWORD_MIN_LENGTH
                || newPassword.length() > PASSWORD_MAX_LENGTH) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "user.password.length.invalid");
        }
        String username = request.getAttribute("username").toString();
        SystemUserEntity systemUserEntity = findByUsername(username);
        if (Objects.isNull(systemUserEntity)) {
            throw new CommonException(ResponseErrorCode.ERROR_USER_NOT_EXISTS, username);
        }

        String encryptOldPassword = PasswordUtils
                .encryptPassword(oldPassword, systemUserEntity.getSalt());
        if (!isEqualsConstantTime(encryptOldPassword, systemUserEntity.getPassword())) {
            throw new CommonException(ResponseErrorCode.ERROR_USER_PASSWORD_WRONG, username);
        }

        String encryptNewPassword = PasswordUtils
                .encryptPassword(newPassword, systemUserEntity.getSalt());
        systemUserDao.updateUserPassword(username, encryptNewPassword);
        // The password just changed, so every session opened with the old one dies with it —
        // except the session making this request, which the user would otherwise lose to their own action
        loginSessionService.revokeAll(username, TokenUtils.getRequestToken(request));
    }

    private static boolean isEqualsConstantTime(String a, String b) {
        if (null == a || null == b) {
            return false;
        }
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    public SystemUserEntity findByUsername(String username) {
        return systemUserDao.findByUsername(username);
    }
}
