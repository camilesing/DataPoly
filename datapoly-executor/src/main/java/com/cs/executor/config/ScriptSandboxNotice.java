// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.executor.config;

import com.cs.core.exec.engine.impl.ScriptSandboxConfiguration;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;

/**
 * One WARN line at startup when the script sandbox is switched off — the escape hatch a broken script may
 * need, never a production setting. The executor also warns on the first execution with it off
 * (ScriptExecutorService); this one is for the operator reading the log of a start, before any script runs.
 */
@Slf4j
@Component
public class ScriptSandboxNotice {

    private final Environment environment;

    public ScriptSandboxNotice(Environment environment) {
        this.environment = environment;
    }

    @PostConstruct
    public void warnWhenTheSandboxIsOff() {
        if (!ScriptSandboxConfiguration.isSandboxEnabled(environment)) {
            log.warn("Script sandbox is disabled ({}=false): scripts run without the compile-time allowlist —"
                    + " the escape hatch for a broken script, never a production setting",
                    ScriptSandboxConfiguration.SANDBOX_ENABLED_KEY);
        }
    }
}
