// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.testing;

import java.lang.reflect.Proxy;
import java.util.function.BiFunction;

/**
 * Factory of plain MyBatis-mapper stubs: a proxy of the mapper interface whose every method goes
 * through one {@code answer} function (method name and arguments in, result out). A
 * {@link RuntimeException} answer is thrown; a {@code null} answer on a primitive return type becomes
 * the type's default, as the proxy would otherwise fail with a NullPointerException.
 */
public final class StubMappers {

    private StubMappers() {
    }

    public static <M> M answering(Class<M> type, BiFunction<String, Object[], Object> answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            if ("hashCode".equals(method.getName())) {
                return System.identityHashCode(proxy);
            }
            if ("equals".equals(method.getName())) {
                return proxy == args[0];
            }
            if ("toString".equals(method.getName())) {
                return "stub-" + type.getSimpleName();
            }
            Object result = answer.apply(method.getName(), args);
            if (result instanceof RuntimeException) {
                throw (RuntimeException) result;
            }
            return null == result && method.getReturnType().isPrimitive()
                    ? defaultValue(method.getReturnType()) : result;
        }));
    }

    /**
     * What a proxy should answer for {@code type} when it has nothing: {@code null}, or the type's
     * default for a primitive — a proxy returning {@code null} for a primitive fails with a
     * NullPointerException.
     */
    public static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == char.class) {
            return (char) 0;
        }
        return null;
    }
}
