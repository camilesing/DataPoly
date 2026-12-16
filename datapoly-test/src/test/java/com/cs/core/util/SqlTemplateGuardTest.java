// Copyright tang.  All rights reserved.
// Use of this source code is governed by a BSD-style license
package com.cs.core.util;

import com.cs.testing.HutoolSpringStub;
import com.cs.testing.HutoolSpringStub.Registration;
import org.junit.*;

import java.util.HashMap;
import java.util.Map;

public class SqlTemplateGuardTest {

    private static final String KEY_DOLLAR_ENABLED = "datapoly.executor.sql.dollar-enabled";
    private static final String KEY_OPEN_DOLLAR_FORBIDDEN = "datapoly.executor.sql.open-dollar-forbidden";

    /** Mutable property source behind the stub Environment. */
    private static final Map<String, String> SPRING_PROPERTIES = new HashMap<>();

    /** What {@link #installEnvironment()} registered; closed after every test so the registry holds what it held before. */
    private Registration spring;

    @Before
    public void installEnvironment() {
        SPRING_PROPERTIES.clear();
        spring = HutoolSpringStub.install(HutoolSpringStub.environment(SPRING_PROPERTIES));
    }

    @After
    public void uninstallEnvironment() {
        spring.close();
    }

    @Test
    public void defaultsForbidDollarOnlyForOpenApis() {
        // Defaults (dollar-enabled=true, open-dollar-forbidden=true)
        Assert.assertTrue(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE, true, true));
        Assert.assertTrue(SqlTemplateGuard.isDollarSubstitutionAllowed(null, true, true));
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.TRUE, true, true));
    }

    @Test
    public void globalSwitchDisablesAll() {
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE, false, true));
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.TRUE, false, true));
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(null, false, false));
    }

    @Test
    public void openForbiddenSwitchCanBeRelaxed() {
        // With open enforcement disabled, public APIs are also allowed (escape hatch restoring the old unguarded behavior)
        Assert.assertTrue(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.TRUE, true, false));
        Assert.assertTrue(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE, true, false));
    }

    @Test
    public void noSpringContextFallsBackToSafeDefaults() {
        spring.close();
        try {
            // Environment read failure falls back to defaults (true/true),
            // i.e. public APIs rejected, non-public APIs allowed
            Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.TRUE));
            Assert.assertTrue(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE));
            Assert.assertTrue(SqlTemplateGuard.isDollarSubstitutionAllowed(null));
        } finally {
            installEnvironment();
        }
    }

    @Test
    public void missingOrEmptyPropertyValuesFallBackToDefaults() {
        // property absent from the environment
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.TRUE));
        Assert.assertTrue(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE));
        // property present but empty
        SPRING_PROPERTIES.put(KEY_DOLLAR_ENABLED, "");
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.TRUE));
        Assert.assertTrue(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE));
    }

    @Test
    public void propertyValuesAreTrimmedBeforeParsing() {
        SPRING_PROPERTIES.put(KEY_DOLLAR_ENABLED, " false ");
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE));

        SPRING_PROPERTIES.put(KEY_DOLLAR_ENABLED, "TRUE");
        Assert.assertTrue(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE));
    }

    @Test
    public void nonBooleanValueDegradesToDefaultWithNoBehaviorChange() {
        // a typo must not widen or narrow the policy: default (true) stays in effect
        SPRING_PROPERTIES.put(KEY_DOLLAR_ENABLED, "yes");
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.TRUE));
        Assert.assertTrue(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE));
    }

    @Test
    public void openForbiddenSwitchIsReadFromTheEnvironmentToo() {
        SPRING_PROPERTIES.put(KEY_OPEN_DOLLAR_FORBIDDEN, "false");
        // public APIs allowed once the forced prohibition is turned off
        Assert.assertTrue(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.TRUE));

        SPRING_PROPERTIES.put(KEY_OPEN_DOLLAR_FORBIDDEN, "garbage");
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.TRUE));

        SPRING_PROPERTIES.put(KEY_OPEN_DOLLAR_FORBIDDEN, "false");
        SPRING_PROPERTIES.put(KEY_DOLLAR_ENABLED, "false");
        // but the global switch still wins
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.TRUE));
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE));
    }
}
