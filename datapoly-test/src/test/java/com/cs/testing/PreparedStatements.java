// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.testing;

import java.lang.reflect.Proxy;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;

/**
 * A {@link PreparedStatement} that records what a TypeHandler sets on it instead of talking to a
 * database: every {@code set*} call's value, in call order, and the one set last.
 */
public final class PreparedStatements {

    private PreparedStatements() {
    }

    public static Capturing capturing() {
        return new Capturing();
    }

    /** The recording statement: hand {@link #statement()} to the handler, read {@link #last()} afterwards. */
    public static final class Capturing {
        private final List<Object> values = new ArrayList<>();
        private final PreparedStatement statement;

        Capturing() {
            statement = (PreparedStatement) Proxy.newProxyInstance(PreparedStatements.class.getClassLoader(),
                    new Class<?>[]{PreparedStatement.class}, (proxy, method, args) -> {
                        if (method.getName().startsWith("set") && null != args && args.length > 1) {
                            values.add(args[1]);
                            return null;
                        }
                        if ("hashCode".equals(method.getName())) {
                            return System.identityHashCode(proxy);
                        }
                        if ("equals".equals(method.getName())) {
                            return proxy == args[0];
                        }
                        if ("toString".equals(method.getName())) {
                            return "capturingPreparedStatement";
                        }
                        return StubMappers.defaultValue(method.getReturnType());
                    });
        }

        public PreparedStatement statement() {
            return statement;
        }

        /** The value of the most recent {@code set*} call, {@code null} when there was none. */
        public Object last() {
            return values.isEmpty() ? null : values.get(values.size() - 1);
        }

        /** Every value set so far, in call order. */
        public List<Object> values() {
            return values;
        }
    }
}
