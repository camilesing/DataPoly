// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.util;

import com.cs.common.consts.Constants;
import lombok.experimental.UtilityClass;

@UtilityClass
public final class ApiPathUtils {

    public static String getFullPath(String path) {
        if (path.startsWith("/")) {
            path = path.substring(1);
        }
        return String.format("/%s/%s", Constants.API_PATH_PREFIX, path);
    }
}
