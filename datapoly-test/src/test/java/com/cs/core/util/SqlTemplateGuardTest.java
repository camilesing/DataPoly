// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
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
    public void perApiSwitchDefaultsOff() {
        // Defaults (dollar-enabled=true, open-dollar-forbidden=true)
        Assert.assertTrue(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE, Boolean.TRUE, true, true));
        Assert.assertTrue(SqlTemplateGuard.isDollarSubstitutionAllowed(null, Boolean.TRUE, true, true));
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE, Boolean.FALSE, true, true));
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE, null, true, true));
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.TRUE, Boolean.TRUE, true, true));
    }

    @Test
    public void globalSwitchDisablesAll() {
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE, Boolean.TRUE, false, true));
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.TRUE, Boolean.TRUE, false, true));
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(null, Boolean.TRUE, false, false));
    }

    @Test
    public void openForbiddenSwitchCanBeRelaxed() {
        // With open enforcement disabled, public APIs are also allowed when they opted in
        Assert.assertTrue(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.TRUE, Boolean.TRUE, true, false));
        Assert.assertTrue(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE, Boolean.TRUE, true, false));
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.TRUE, null, true, false));
    }

    @Test
    public void noSpringContextFallsBackToSafeDefaults() {
        spring.close();
        try {
            // Environment read failure falls back to defaults (true/true):
            // public APIs rejected, non-public APIs allowed only with explicit opt-in
            Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.TRUE, Boolean.TRUE));
            Assert.assertTrue(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE, Boolean.TRUE));
            Assert.assertTrue(SqlTemplateGuard.isDollarSubstitutionAllowed(null, Boolean.TRUE));
            Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE, Boolean.FALSE));
            Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE, null));
        } finally {
            installEnvironment();
        }
    }

    @Test
    public void missingOrEmptyPropertyValuesFallBackToDefaults() {
        // property absent from the environment
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.TRUE, Boolean.TRUE));
        Assert.assertTrue(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE, Boolean.TRUE));
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE, Boolean.FALSE));
        // property present but empty
        SPRING_PROPERTIES.put(KEY_DOLLAR_ENABLED, "");
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.TRUE, Boolean.TRUE));
        Assert.assertTrue(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE, Boolean.TRUE));
    }

    @Test
    public void propertyValuesAreTrimmedBeforeParsing() {
        SPRING_PROPERTIES.put(KEY_DOLLAR_ENABLED, " false ");
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE, Boolean.TRUE));

        SPRING_PROPERTIES.put(KEY_DOLLAR_ENABLED, "TRUE");
        Assert.assertTrue(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE, Boolean.TRUE));
    }

    @Test
    public void nonBooleanValueDegradesToDefaultWithNoBehaviorChange() {
        // a typo must not widen or narrow the policy: default (true) stays in effect
        SPRING_PROPERTIES.put(KEY_DOLLAR_ENABLED, "yes");
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.TRUE, Boolean.TRUE));
        Assert.assertTrue(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE, Boolean.TRUE));
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE, Boolean.FALSE));
    }

    @Test
    public void openForbiddenSwitchIsReadFromTheEnvironmentToo() {
        SPRING_PROPERTIES.put(KEY_OPEN_DOLLAR_FORBIDDEN, "false");
        // public APIs allowed once the forced prohibition is turned off and the API opted in
        Assert.assertTrue(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.TRUE, Boolean.TRUE));

        SPRING_PROPERTIES.put(KEY_OPEN_DOLLAR_FORBIDDEN, "garbage");
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.TRUE, Boolean.TRUE));

        SPRING_PROPERTIES.put(KEY_OPEN_DOLLAR_FORBIDDEN, "false");
        SPRING_PROPERTIES.put(KEY_DOLLAR_ENABLED, "false");
        // but the global switch still wins
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.TRUE, Boolean.TRUE));
        Assert.assertFalse(SqlTemplateGuard.isDollarSubstitutionAllowed(Boolean.FALSE, Boolean.TRUE));
    }
}
