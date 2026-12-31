// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.testing;

import org.junit.rules.ExternalResource;

import java.util.Locale;

/** JUnit 4 rule that puts the default locale back the way it was before every test. */
public final class RestoreLocale extends ExternalResource {
    private Locale before;

    @Override
    protected void before() {
        before = Locale.getDefault();
    }

    @Override
    protected void after() {
        Locale.setDefault(before);
    }
}
