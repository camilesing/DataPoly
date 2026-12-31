// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.util;

import cn.hutool.crypto.digest.BCrypt;
import org.junit.Test;

import static org.junit.Assert.*;

public class PasswordUtilsTest {

    @Test
    public void testEncryptPasswordVerifiesWithBcrypt() {
        String salt = BCrypt.gensalt();
        String hashed = PasswordUtils.encryptPassword("secret-123", salt);
        assertNotEquals("secret-123", hashed);
        assertTrue(BCrypt.checkpw("secret-123", hashed));
        assertFalse(BCrypt.checkpw("wrong-password", hashed));
    }

    @Test
    public void testUtilityConstructorIsCallable() throws Exception {
        // final utility class with the implicit default constructor: instantiate once
        assertNotNull(PasswordUtils.class.getDeclaredConstructor().newInstance());
    }
}
