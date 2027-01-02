// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine;

import com.cs.common.enums.ProductTypeEnum;
import com.zaxxer.hikari.HikariDataSource;

import java.util.Collections;
import java.util.Map;

public abstract class AbstractExecutorEngine implements ApiExecutorEngine {

    protected HikariDataSource dataSource;
    protected ProductTypeEnum productType;
    protected boolean printSqlLog;
    /** The per-API script timeout in seconds, null for the global one; read by the script engine only. */
    protected Long scriptTimeoutSeconds;
    /** The API the execution belongs to, for the script's own log lines; read by the script engine only. */
    protected String scriptApiRef;
    /** What a failure of this engine's script is recorded as (ErrorRecord.source); the API's own script by default. */
    protected String scriptSource = com.cs.core.dto.ErrorRecord.SOURCE_SCRIPT;
    /** What the request carried, for the script's req module; null for a run without a request (debug). */
    protected com.cs.core.exec.module.RequestView requestView;
    /** The body as the extractor parsed it; for a debug run the parameter table. */
    protected Object rawBody;
    /** What the script decided about the response through the resp module; set by the script engine after it ran. */
    protected com.cs.core.exec.module.ScriptResponseOverride responseOverride;
    /** The debug run's step hook; null for an ordinary execution. Read by the script engine only. */
    protected com.cs.core.exec.engine.impl.DebugHook debugHook;
    /** The shared script functions ({@code fn}); null where the service wired none. Read by the script engine only. */
    protected com.cs.core.exec.module.ScriptFunctionRegistry functionRegistry;
    /** Extra script variables (the post script's result); empty when none. Read by the script engine only. */
    protected Map<String, Object> bindingExtras = Collections.emptyMap();

    @Override
    public void setBindingExtras(Map<String, Object> extras) {
        this.bindingExtras = null == extras ? Collections.emptyMap() : extras;
    }

    @Override
    public void setFunctionRegistry(com.cs.core.exec.module.ScriptFunctionRegistry registry) {
        this.functionRegistry = registry;
    }

    @Override
    public void setDebugHook(com.cs.core.exec.engine.impl.DebugHook hook) {
        this.debugHook = hook;
    }

    @Override
    public com.cs.core.exec.module.ScriptResponseOverride getResponseOverride() {
        return responseOverride;
    }

    public AbstractExecutorEngine(HikariDataSource dataSource, ProductTypeEnum productType) {
        this.dataSource = dataSource;
        this.productType = productType;
        this.printSqlLog = true;
    }

    @Override
    public void setPrintSqlLog(boolean printSqlLog) {
        this.printSqlLog = printSqlLog;
    }

    @Override
    public void setScriptTimeoutSeconds(Long scriptTimeoutSeconds) {
        this.scriptTimeoutSeconds = scriptTimeoutSeconds;
    }

    @Override
    public void setScriptApiRef(String scriptApiRef) {
        this.scriptApiRef = scriptApiRef;
    }

    @Override
    public void setScriptSource(String scriptSource) {
        this.scriptSource = scriptSource;
    }

    @Override
    public void setRequestContext(com.cs.core.exec.module.RequestView view, Object rawBody) {
        this.requestView = view;
        this.rawBody = rawBody;
    }
}
