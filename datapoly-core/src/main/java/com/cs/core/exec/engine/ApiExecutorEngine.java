// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine;

import com.cs.common.enums.NamingStrategyEnum;
import com.cs.persistence.entity.ApiContextEntity;

import java.util.*;

public interface ApiExecutorEngine {

    void setPrintSqlLog(boolean printSqlLog);

    /**
     * The per-API script timeout in seconds, null for the global one. Only the SCRIPT engine acts on it; the SQL
     * and GraphQL engines ignore it, which is why the default does nothing.
     */
    default void setScriptTimeoutSeconds(Long scriptTimeoutSeconds) {
        // not a script engine
    }

    /** The API the execution belongs to ("<id>/<name>"), for the script's own log lines; the script engine alone uses it. */
    default void setScriptApiRef(String scriptApiRef) {
        // not a script engine
    }

    /**
     * What a run-time failure of this engine's script is recorded as ({@code ErrorRecord.source}): the API's own
     * script ({@code script}, the default) or its post script ({@code post}) — the debug editor marks the one
     * that failed. The script engine alone uses it.
     */
    default void setScriptSource(String scriptSource) {
        // not a script engine
    }

    /**
     * What the request carried (method, headers, client address) and its parsed body, for the script's {@code req}
     * module; the script engine alone uses it. The SQL and GraphQL engines ignore it, which is why the default
     * does nothing.
     */
    default void setRequestContext(com.cs.core.exec.module.RequestView view, Object rawBody) {
        // not a script engine
    }

    /**
     * Extra script variables beyond the request parameters and the modules — the post script's {@code result}; the
     * script engine alone binds them, and they are not request parameters (req never sees them).
     */
    default void setBindingExtras(Map<String, Object> extras) {
        // not a script engine
    }

    /**
     * The shared script functions of the service ({@code fn.name(...)}), null where none are wired (the SQL and
     * GraphQL engines never read it). The script engine alone uses it.
     */
    default void setFunctionRegistry(com.cs.core.exec.module.ScriptFunctionRegistry registry) {
        // not a script engine
    }

    /**
     * The hook a debug run's compilation calls in front of every statement ({@code __dp.step(line)}); null for
     * an ordinary execution, which compiles and runs the production way. The script engine alone uses it.
     */
    default void setDebugHook(com.cs.core.exec.engine.impl.DebugHook hook) {
        // not a script engine
    }

    /**
     * What the script decided about the response through the {@code resp} module; null from an engine that
     * decides nothing (SQL, GraphQL). Read after {@link #execute}.
     */
    default com.cs.core.exec.module.ScriptResponseOverride getResponseOverride() {
        // not a script engine
        return null;
    }

    /**
     * @param dollarSubstitutionAllowed whether the SQL template allows ${} literal substitution (S3 decision, computed by the caller
     *        from the API open state and the global switches); the script engine passes it through to the db module
     */
    List<Object> execute(List<ApiContextEntity> scripts, Map<String, Object> params, NamingStrategyEnum strategy,
                         boolean dollarSubstitutionAllowed);
}
