// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.util;

import cn.hutool.crypto.digest.BCrypt;

/**
 * Password utility
 */
public final class PasswordUtils {

    public static String encryptPassword(String password, String credentialsSalt) {
        return BCrypt.hashpw(password, credentialsSalt);
    }

    /** A fresh bcrypt salt for a new credential (user creation, admin password reset). */
    public static String newSalt() {
        return BCrypt.gensalt();
    }

}
