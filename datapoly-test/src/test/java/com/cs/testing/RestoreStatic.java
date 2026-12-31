// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.testing;

import org.junit.rules.ExternalResource;

/**
 * JUnit 4 rule that puts the named static fields of a class back to the value they had before every test;
 * a test that swaps a static for a fake only has to name the field here instead of restoring it by hand.
 */
public final class RestoreStatic extends ExternalResource {
    private final Class<?> type;
    private final String[] names;
    private Object[] before;

    public RestoreStatic(Class<?> type, String... names) {
        this.type = type;
        this.names = names.clone();
    }

    @Override
    protected void before() {
        before = new Object[names.length];
        for (int i = 0; i < names.length; i++) {
            before[i] = ReflectionTestSupport.staticValue(type, names[i]);
        }
    }

    @Override
    protected void after() {
        for (int i = 0; i < names.length; i++) {
            ReflectionTestSupport.setStatic(type, names[i], before[i]);
        }
    }
}
