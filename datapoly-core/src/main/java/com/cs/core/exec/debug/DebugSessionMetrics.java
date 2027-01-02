// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.debug;

import cn.hutool.extra.spring.SpringUtil;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * What the debug sessions measure, through Micrometer (B4):
 * <ul>
 *   <li>{@code datapoly.script.debug.session{result=done|stopped|failed}} — a debug run into a session, by how it
 *   ended;</li>
 *   <li>{@code datapoly.script.debug.steps} — every step the debug compilation's hook reported, so the volume
 *   of a traced run is visible without reading it.</li>
 * </ul>
 * The registry is the Spring context's, as the script engine's metrics; without one nothing is recorded. No
 * session id, user, line or text reaches a tag: the only tag is a session's result.
 */
final class DebugSessionMetrics {

    static final String SESSION = "datapoly.script.debug.session";
    static final String STEPS = "datapoly.script.debug.steps";
    static final String RESULT_TAG = "result";

    private static volatile MeterRegistry registry;

    private DebugSessionMetrics() {
        throw new IllegalStateException("Utility class");
    }

    private static MeterRegistry registry() {
        MeterRegistry found = registry;
        if (null == found) {
            synchronized (DebugSessionMetrics.class) {
                found = registry;
                if (null == found) {
                    try {
                        found = SpringUtil.getBean(MeterRegistry.class);
                    } catch (Exception e) {
                        // no context (a plain unit test): nothing is recorded
                        return null;
                    }
                    registry = found;
                }
            }
        }
        return found;
    }

    /** For the tests: a registry to record into, null for none. */
    static void registry(MeterRegistry chosen) {
        registry = chosen;
    }

    static void step() {
        MeterRegistry found = registry();
        if (null != found) {
            found.counter(STEPS).increment();
        }
    }

    static void ended(String result) {
        MeterRegistry found = registry();
        if (null != found) {
            found.counter(SESSION, RESULT_TAG, result).increment();
        }
    }
}
