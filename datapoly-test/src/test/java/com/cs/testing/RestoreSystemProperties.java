// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.testing;

import org.junit.rules.ExternalResource;

import java.util.Properties;

/**
 * JUnit 4 rule for tests that touch process-wide state: it snapshots the system properties before every
 * test and puts the whole set back afterwards, so a test no longer has to remember what it changed and a
 * failure in the middle of a test no longer leaks the change into whatever runs next.
 */
public final class RestoreSystemProperties extends ExternalResource {
    private Properties before;

    @Override
    protected void before() {
        before = (Properties) System.getProperties().clone();
    }

    @Override
    protected void after() {
        System.setProperties((Properties) before.clone());
    }
}
