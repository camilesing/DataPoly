// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.cs.common.consts.Constants;
import com.cs.core.exec.logger.DebugExecuteLogger;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * The two destinations of the log module: print stays with the debug panel, info/warn/error go to the
 * server log at their level with the formatted message, a trailing throwable attached rather than
 * formatted, and the API's identity in front of the line when the executor put it in the MDC.
 */
public class LogVarModuleTest {

    private static final Logger LOGGER = (Logger) LoggerFactory.getLogger(LogVarModule.class);

    private final ListAppender<ILoggingEvent> lines = new ListAppender<>();
    private Level previousLevel;
    private final LogVarModule log = new LogVarModule();

    @Before
    public void captureTheServerLog() {
        previousLevel = LOGGER.getLevel();
        LOGGER.setLevel(Level.INFO);
        LOGGER.addAppender(lines);
        lines.start();
    }

    @After
    public void releaseTheServerLog() {
        LOGGER.detachAppender(lines);
        LOGGER.setLevel(previousLevel);
        MDC.remove(Constants.SCRIPT_API_MDC_KEY);
        DebugExecuteLogger.adopt(null);
    }

    private List<String> messages() {
        return lines.list.stream().map(ILoggingEvent::getFormattedMessage).collect(Collectors.toList());
    }

    @Test
    public void infoWarnAndErrorReachTheServerLogAtTheirLevel() {
        log.info("user {} bought {}", "alice", 2);
        log.warn("slow: {} ms", 1200);
        log.error("failed");
        log.info("plain");

        List<Level> levels = new ArrayList<>();
        for (ILoggingEvent event : lines.list) {
            levels.add(event.getLevel());
        }
        Assert.assertEquals(java.util.Arrays.asList(Level.INFO, Level.WARN, Level.ERROR, Level.INFO), levels);
        Assert.assertEquals(java.util.Arrays.asList("[script] user alice bought 2", "[script] slow: 1200 ms",
                "[script] failed", "[script] plain"), messages());
    }

    @Test
    public void aTrailingThrowableIsAttachedNotFormattedIntoTheMessage() {
        IllegalStateException cause = new IllegalStateException("cause");
        log.error("boom {}", "x", cause);

        Assert.assertEquals(java.util.Collections.singletonList("[script] boom x"), messages());
        Assert.assertNotNull(lines.list.get(0).getThrowableProxy());
        Assert.assertEquals("cause", lines.list.get(0).getThrowableProxy().getMessage());
    }

    @Test
    public void theLineNamesTheApiWhenTheExecutorPutItInTheMdc() {
        MDC.put(Constants.SCRIPT_API_MDC_KEY, "7/demo");
        log.warn("here");
        Assert.assertEquals(java.util.Collections.singletonList("[script 7/demo] here"), messages());
    }

    /** print is the debug panel's: nothing of it reaches the server log, and it does not need a logger at all. */
    @Test
    public void printStaysWithTheDebugPanel() {
        DebugExecuteLogger.init();
        log.print("to the panel");
        log.print("formatted {}", 1);
        Assert.assertTrue("print writes nothing to the server log: " + messages(), lines.list.isEmpty());
        Assert.assertEquals("both prints reached the panel", 2, DebugExecuteLogger.current().size());
    }
}
