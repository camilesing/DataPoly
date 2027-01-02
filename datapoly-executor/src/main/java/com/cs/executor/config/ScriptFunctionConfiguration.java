// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.executor.config;

import com.cs.core.exec.module.ScriptFunctionRegistry;
import com.cs.persistence.dao.ScriptFunctionDao;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The executor's registry of the shared script functions (D2): the one the online path executes through. It
 * loads the enabled rows from the executor's own view of the database and reloads past
 * {@code datapoly.script.function.refresh-seconds} — the manager's registry is its own, there is no channel
 * between the two (AGENTS.md §1), so a function saved on the manager is callable online within the interval.
 */
@Configuration
public class ScriptFunctionConfiguration {

    @Bean
    public ScriptFunctionRegistry scriptFunctionRegistry(ScriptFunctionDao scriptFunctionDao) {
        return new ScriptFunctionRegistry(scriptFunctionDao::listEnabled);
    }
}
