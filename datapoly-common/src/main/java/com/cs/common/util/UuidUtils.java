// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.util;

import lombok.experimental.UtilityClass;

import java.util.UUID;

/**
 * UUID utility
 */
@UtilityClass
public final class UuidUtils {

    public static String generateUuid() {
        return UUID.randomUUID().toString().replace("-", "");
    }

}
