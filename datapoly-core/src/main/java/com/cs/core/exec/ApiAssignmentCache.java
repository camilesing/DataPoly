// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec;

import com.cs.persistence.entity.ApiAssignmentEntity;

public class ApiAssignmentCache {

    private static final ThreadLocal<ApiAssignmentEntity> THREAD_LOCAL = new ThreadLocal<>();

    public static void set(ApiAssignmentEntity entity) {
        THREAD_LOCAL.set(entity);
    }

    public static ApiAssignmentEntity get() {
        return THREAD_LOCAL.get();
    }

    public static void remove() {
        THREAD_LOCAL.remove();
    }
}
