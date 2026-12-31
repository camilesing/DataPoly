// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.testing;

import java.lang.reflect.Field;

/**
 * Reflection helpers of the hand-written-fake test style used across this repo: field injection on an
 * instance and on a static, plus read-back of either. Every lookup walks the class hierarchy, so a field
 * declared on a superclass is reached the same way as one on the exact class; a name that exists nowhere
 * fails with {@link IllegalStateException} rather than a checked exception, so callers need no
 * {@code throws} clause for it.
 */
public final class ReflectionTestSupport {

    private ReflectionTestSupport() {
    }

    /** Writes {@code value} into the instance field {@code name} of {@code target}. */
    public static void setField(Object target, String name, Object value) {
        Field field = findField(target.getClass(), name);
        try {
            field.setAccessible(true);
            field.set(target, value);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("failed injecting field '" + name + "'", e);
        }
    }

    /** Reads the instance field {@code name} of {@code target}. */
    @SuppressWarnings("unchecked")
    public static <T> T fieldValue(Object target, String name) {
        Field field = findField(target.getClass(), name);
        try {
            field.setAccessible(true);
            return (T) field.get(target);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("failed reading field '" + name + "'", e);
        }
    }

    /** Reads the static field {@code name} of {@code type}. */
    @SuppressWarnings("unchecked")
    public static <T> T staticValue(Class<?> type, String name) {
        Field field = findField(type, name);
        try {
            field.setAccessible(true);
            return (T) field.get(null);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("failed reading static field '" + name + "'", e);
        }
    }

    /**
     * Writes the static field {@code name} of {@code type} and hands back a handle whose {@code close()}
     * puts the previous value back, so a test that swaps a static restores it however it exits. A test
     * that never swapped anything has nothing to close, which is why the handle is returned rather than
     * the swap being registered for a later teardown.
     */
    public static AutoCloseable setStatic(Class<?> type, String name, Object value) {
        Field field = findField(type, name);
        try {
            field.setAccessible(true);
            Object previous = field.get(null);
            field.set(null, value);
            return () -> field.set(null, previous);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("failed writing static field '" + name + "'", e);
        }
    }

    private static Field findField(Class<?> type, String name) {
        for (Class<?> cursor = type; cursor != null; cursor = cursor.getSuperclass()) {
            try {
                return cursor.getDeclaredField(name);
            } catch (NoSuchFieldException e) {
                // keep walking up the hierarchy
            }
        }
        throw new IllegalStateException("no field '" + name + "' on " + type.getName());
    }
}
