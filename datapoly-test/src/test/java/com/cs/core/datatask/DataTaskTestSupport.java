// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.datatask;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.testing.ReflectionTestSupport;

/**
 * Minimal helper of the hand-written-fake test style used across this repo: reflection injection (a thin
 * delegate to the shared {@link ReflectionTestSupport}, kept so the data-task tests keep their one
 * import), and the one refusal assertion the service tests share.
 */
public final class DataTaskTestSupport {

    private DataTaskTestSupport() {
    }

    public static void setField(Object target, String name, Object value) {
        ReflectionTestSupport.setField(target, name, value);
    }

    /**
     * Runs an action that must refuse with exactly this code, and hands the exception back for further
     * assertions. {@code catch (CommonException expected) {}} accepted any refusal at all — including the
     * one of a different guard than the test was written for.
     */
    public static CommonException assertThrows(ResponseErrorCode expectedCode, Runnable action) {
        try {
            action.run();
        } catch (CommonException e) {
            if (expectedCode != e.getCode()) {
                throw new AssertionError("expected CommonException " + expectedCode + " but got " + e.getCode(), e);
            }
            return e;
        }
        throw new AssertionError("expected CommonException " + expectedCode + ", but nothing was thrown");
    }
}
