// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.util;

import cn.hutool.extra.spring.SpringUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;

/**
 * SQL template ${} literal substitution policy (S3):
 * <ul>
 *   <li>per-API switch {@code dollar_allowed} (default false): a SQL template may use ${} only when the API
 *       explicitly opts in through the interface configuration;</li>
 *   <li>{@code datapoly.executor.sql.dollar-enabled} (default true): global switch; when disabled, SQL templates of all APIs
 *       forbid ${} (the escape/compat path is to switch to #{} parameterization);</li>
 *   <li>{@code datapoly.executor.sql.open-dollar-forbidden} (default true): open=true public APIs
 *       forcibly forbid ${} even when the API switch is on — their request parameters come from end users,
 *       and ${} concatenation is an injection surface.</li>
 * </ul>
 * The engine is not a Spring bean; config is read lazily from the Environment (same pattern as PageSizeUtils).
 */
@Slf4j
public final class SqlTemplateGuard {

    private static final String KEY_DOLLAR_ENABLED = "datapoly.executor.sql.dollar-enabled";
    private static final String KEY_OPEN_DOLLAR_FORBIDDEN = "datapoly.executor.sql.open-dollar-forbidden";
    private static final boolean DEFAULT_DOLLAR_ENABLED = true;
    private static final boolean DEFAULT_OPEN_DOLLAR_FORBIDDEN = true;

    private SqlTemplateGuard() {
    }

    public static boolean isDollarSubstitutionAllowed(Boolean openApi, Boolean dollarAllowed) {
        return isDollarSubstitutionAllowed(openApi, dollarAllowed,
                getProperty(KEY_DOLLAR_ENABLED, DEFAULT_DOLLAR_ENABLED),
                getProperty(KEY_OPEN_DOLLAR_FORBIDDEN, DEFAULT_OPEN_DOLLAR_FORBIDDEN));
    }

    /**
     * Pure decision function (package-visible for unit tests): allowed iff the API opted in, the global switch
     * is on, and (the API is not public, or public APIs are not forcibly forbidden).
     */
    static boolean isDollarSubstitutionAllowed(Boolean openApi, Boolean dollarAllowed,
                                               boolean dollarEnabled, boolean openDollarForbidden) {
        boolean open = Boolean.TRUE.equals(openApi);
        return Boolean.TRUE.equals(dollarAllowed) && dollarEnabled && !(open && openDollarForbidden);
    }

    private static boolean getProperty(String key, boolean defaultValue) {
        try {
            Environment environment = SpringUtil.getBean(Environment.class);
            String value = environment.getProperty(key);
            if (null == value || value.isEmpty()) {
                return defaultValue;
            }
            String trimmed = value.trim();
            if (!"true".equalsIgnoreCase(trimmed) && !"false".equalsIgnoreCase(trimmed)) {
                // a typo silently degrades to a boolean default; surface it instead
                log.warn("Property [{}] has non-boolean value [{}], falling back to {}",
                        key, trimmed, defaultValue);
                return defaultValue;
            }
            return Boolean.parseBoolean(trimmed);
        } catch (Exception e) {
            log.warn("Failed to read property [{}] from the environment, falling back to {}: {}",
                    key, defaultValue, e.getMessage());
            return defaultValue;
        }
    }

}
