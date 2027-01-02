// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import com.cs.common.consts.Constants;
import com.cs.common.service.VarModuleInterface;
import com.cs.core.exec.annotation.*;
import com.cs.core.exec.annotation.Module;
import com.cs.core.exec.logger.DebugExecuteLogger;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.helpers.FormattingTuple;
import org.slf4j.helpers.MessageFormatter;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@NoArgsConstructor
@Module(LogVarModule.VAR_NAME)
public class LogVarModule implements VarModuleInterface {

    protected static final String VAR_NAME = "log";

    @Override
    public String getVarModuleName() {
        return VAR_NAME;
    }

    @Comment("comment.log.print")
    public void print(@Comment("comment.param.message") String message) {
        DebugExecuteLogger.add(message);
    }

    @Comment("comment.log.print")
    public void print(@Comment("comment.param.message") String message, @Comment("comment.param.arguments") Object... arguments) {
        // https://blog.csdn.net/weixin_44792849/article/details/131854226
        // a trailing Throwable is not part of the formatted message: keep it out of the
        // caller-visible debug log and surface it in the server log instead
        FormattingTuple tuple = MessageFormatter.arrayFormat(message, arguments);
        DebugExecuteLogger.add(tuple.getMessage());
        if (null != tuple.getThrowable()) {
            log.error("Script log printed with throwable: {}", tuple.getMessage(), tuple.getThrowable());
        }
    }

    /**
     * The server log, and only the server log: a script chooses these for what an operator should see
     * after the request is gone; {@link #print} stays what the debugging author reads in the panel. The
     * line carries the trace id (the script pool thread runs under the request's MDC) and the API's
     * identity when the executor knew it.
     */
    @Comment("comment.log.info")
    public void info(@Comment("comment.param.message") String message, @Comment("comment.param.arguments") Object... arguments) {
        FormattingTuple tuple = MessageFormatter.arrayFormat(message, arguments);
        log.info(line(tuple), tuple.getThrowable());
        DebugExecuteLogger.log("INFO", tuple.getMessage());
    }

    @Comment("comment.log.warn")
    public void warn(@Comment("comment.param.message") String message, @Comment("comment.param.arguments") Object... arguments) {
        FormattingTuple tuple = MessageFormatter.arrayFormat(message, arguments);
        log.warn(line(tuple), tuple.getThrowable());
        DebugExecuteLogger.log("WARN", tuple.getMessage());
    }

    @Comment("comment.log.error")
    public void error(@Comment("comment.param.message") String message, @Comment("comment.param.arguments") Object... arguments) {
        FormattingTuple tuple = MessageFormatter.arrayFormat(message, arguments);
        log.error(line(tuple), tuple.getThrowable());
        DebugExecuteLogger.log("ERROR", tuple.getMessage());
    }

    private static String line(FormattingTuple tuple) {
        String api = MDC.get(Constants.SCRIPT_API_MDC_KEY);
        return (null == api ? "[script] " : "[script " + api + "] ") + tuple.getMessage();
    }
}
