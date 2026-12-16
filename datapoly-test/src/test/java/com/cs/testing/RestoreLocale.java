// Use of this source code is governed by a BSD-style license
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
