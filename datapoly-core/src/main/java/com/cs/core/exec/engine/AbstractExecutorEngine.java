// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine;

import com.cs.common.enums.ProductTypeEnum;
import com.zaxxer.hikari.HikariDataSource;

public abstract class AbstractExecutorEngine implements ApiExecutorEngine {

    protected HikariDataSource dataSource;
    protected ProductTypeEnum productType;
    protected boolean printSqlLog;
    /** The per-API script timeout in seconds, null for the global one; read by the script engine only. */
    protected Long scriptTimeoutSeconds;
    /** The API the execution belongs to, for the script's own log lines; read by the script engine only. */
    protected String scriptApiRef;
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
    public void setRequestContext(com.cs.core.exec.module.RequestView view, Object rawBody) {
        this.requestView = view;
        this.rawBody = rawBody;
    }
}
