// Use of this source code is governed by a BSD-style license
package com.cs.core.datatask;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;

import java.lang.reflect.Field;

/**
 * Minimal helper of the hand-written-fake test style used across this repo: reflection injection, and
 * the one refusal assertion the service tests share.
 */
public final class DataTaskTestSupport {

    private DataTaskTestSupport() {
    }

    public static void setField(Object target, String name, Object value) {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                field.set(target, value);
                return;
            } catch (NoSuchFieldException e) {
                type = type.getSuperclass();
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("failed injecting field '" + name + "'", e);
            }
        }
        throw new IllegalStateException("no field '" + name + "' on " + target.getClass().getName());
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
