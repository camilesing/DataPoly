// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.config;

import com.cs.core.exec.module.ScriptFunctionRegistry;
import com.cs.persistence.dao.ScriptFunctionDao;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The manager's registry of the shared script functions (D2): the one the debug path executes through. It loads
 * the enabled rows from the manager's own database — the executor has a registry of its own on the same table,
 * there is no channel between the two (AGENTS.md §1); a save on the manager invalidates this one, and the
 * executor's picks the change up within its refresh interval.
 */
@Configuration
public class ScriptFunctionConfiguration {

    @Bean
    public ScriptFunctionRegistry scriptFunctionRegistry(ScriptFunctionDao scriptFunctionDao) {
        return new ScriptFunctionRegistry(scriptFunctionDao::listEnabled);
    }
}
