// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.logger;

import java.util.Map;

public class RequestParamLogger {

    private static final ThreadLocal<Map<String, Object>> threadLocal = new ThreadLocal<>();

    public static void set(Map<String, Object> requestParams) {
        threadLocal.set(requestParams);
    }

    public static Map<String, Object> getAndClear() {
        Map<String, Object> r = threadLocal.get();
        threadLocal.remove();
        return r;
    }

}
