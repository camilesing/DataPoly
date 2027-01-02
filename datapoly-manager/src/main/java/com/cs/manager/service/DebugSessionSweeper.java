// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.service;

import com.cs.core.exec.debug.DebugSessionRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Sweeps the debug sessions that are over and idle (B2) once a minute — the sweep also runs on every access;
 * this one is for a manager nobody debugs on for a while.
 */
@Slf4j
@Service
public class DebugSessionSweeper {

    @Scheduled(fixedDelay = 60_000L, initialDelay = 60_000L)
    public void sweep() {
        DebugSessionRegistry.getInstance().sweep();
    }
}
