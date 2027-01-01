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
}
