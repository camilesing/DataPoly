// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.datatask;

import com.cs.core.dto.DataTaskSaveRequest;
import com.cs.persistence.dao.DataTaskParamEnumDao;
import org.junit.Test;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertNotNull;

/**
 * A definition and its enum values are written together, and every enum group is replaced as a
 * unit on a table that carries no unique index — both only hold inside a transaction. The
 * manual refresh and the scheduler reach the DAO with no transaction of their own, and the unit
 * tests run on hand-written fakes that bypass Spring's proxy, so the annotations are pinned here.
 */
public class DataTaskEnumTransactionContractTest {

    @Test
    public void definitionWritesAndEnumReplacementsAreTransactional() throws Exception {
        assertTransactional(DataTaskService.class, "create", DataTaskSaveRequest.class);
        assertTransactional(DataTaskService.class, "update", DataTaskSaveRequest.class);
        assertTransactional(DataTaskService.class, "delete", Long.class);
        assertTransactional(DataTaskParamEnumDao.class, "replaceByDefId", Long.class, Map.class);
        assertTransactional(DataTaskParamEnumDao.class, "replaceByParam", Long.class, String.class, List.class);
    }

    private static void assertTransactional(Class<?> type, String method, Class<?>... parameterTypes)
            throws Exception {
        Transactional transactional = type.getMethod(method, parameterTypes).getAnnotation(Transactional.class);
        assertNotNull(type.getSimpleName() + "." + method + " must run in a transaction", transactional);
        assertArrayEquals(type.getSimpleName() + "." + method + " must roll back on every exception",
                new Class<?>[]{Exception.class}, transactional.rollbackFor());
    }
}
