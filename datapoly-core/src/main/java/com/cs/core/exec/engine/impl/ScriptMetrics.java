// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine.impl;

import cn.hutool.extra.spring.SpringUtil;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/**
 * What the script engine measures, through Micrometer:
 * <ul>
 *   <li>{@code datapoly.script.compile{result=hit|miss|rejected}} — every compilation the executor asks for, by
 *   whether the compile cache served it, it compiled, or the sandbox refused it;</li>
 *   <li>{@code datapoly.script.execute} — a timer over the executions that ran (success or script failure);
 *   a timeout or a pool rejection is counted on its own instead;</li>
 *   <li>{@code datapoly.script.rejected} — the pool was full (the caller got 429);</li>
 *   <li>{@code datapoly.script.timeout} — an execution was cut by its timeout.</li>
 * </ul>
 * The registry is the Spring context's (core carries actuator, so every service has one auto-configured and the
 * executor's management port exposes it under /actuator/metrics). Without a context or a registry — a plain unit
 * test — nothing is recorded: observation is never a dependency of execution. No script text, parameter value or
 * API name reaches a tag: the only tag is a compile's result.
 */
final class ScriptMetrics {

    static final String COMPILE = "datapoly.script.compile";
    static final String EXECUTE = "datapoly.script.execute";
    static final String REJECTED = "datapoly.script.rejected";
    static final String TIMEOUT = "datapoly.script.timeout";
    static final String RESULT_TAG = "result";
    static final String HIT = "hit";
    static final String MISS = "miss";
    static final String REFUSED = "rejected";

    /** Resolved from the context on first use; null when there is none, looked for again on the next use. */
    private static volatile MeterRegistry registry;

    private ScriptMetrics() {
        throw new IllegalStateException("Utility class");
    }

    private static MeterRegistry registry() {
        MeterRegistry found = registry;
        if (null == found) {
            synchronized (ScriptMetrics.class) {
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

    /** A compilation the cache served. */
    static void cacheHit() {
        count(COMPILE, RESULT_TAG, HIT);
    }

    /** A compilation that ran: a miss of the cache, or the cache being off. */
    static void compiled() {
        count(COMPILE, RESULT_TAG, MISS);
    }

    /** A text the sandbox refused (or that does not parse): never cached, counted here. */
    static void compileRefused() {
        count(COMPILE, RESULT_TAG, REFUSED);
    }

    /** The pool answered 429: the queue was full. */
    static void rejected() {
        count(REJECTED);
    }

    /** An execution was cut by its timeout. */
    static void timedOut() {
        count(TIMEOUT);
    }

    /**
     * The start of one execution, or null when there is no registry; stop it with {@link #executed} once the
     * script is through. A sample is bound to the registry it was started on.
     */
    static Timer.Sample startExecute() {
        MeterRegistry found = registry();
        return null == found ? null : Timer.start(found);
    }

    /** Records the execution's duration; nothing when there is no registry or the sample was never started. */
    static void executed(Timer.Sample sample) {
        MeterRegistry found = registry();
        if (null != found && null != sample) {
            sample.stop(found.timer(EXECUTE));
        }
    }

    private static void count(String name, String... tags) {
        MeterRegistry found = registry();
        if (null == found) {
            return;
        }
        io.micrometer.core.instrument.Counter.Builder builder = io.micrometer.core.instrument.Counter.builder(name);
        for (int i = 0; i < tags.length; i += 2) {
            builder = builder.tag(tags[i], tags[i + 1]);
        }
        builder.register(found).increment();
    }
}
