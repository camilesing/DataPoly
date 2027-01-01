// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.executor.config;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.cs.core.exec.engine.impl.ScriptSandboxConfiguration;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.Assert.*;

/** The executor's startup notice: one WARN line when the sandbox is off, none when it is on or unset. */
public class ScriptSandboxNoticeTest {

    private Logger logger;
    private Level previous;
    private ListAppender<ILoggingEvent> lines;

    @Before
    public void setUp() {
        logger = (Logger) LoggerFactory.getLogger(ScriptSandboxNotice.class);
        previous = logger.getLevel();
        logger.setLevel(Level.WARN);
        lines = new ListAppender<>();
        logger.addAppender(lines);
        lines.start();
    }

    @After
    public void tearDown() {
        logger.detachAppender(lines);
        logger.setLevel(previous);
    }

    @Test
    public void theOffSwitchLogsOneWarningNamingTheKey() {
        MockEnvironment off = new MockEnvironment().withProperty(ScriptSandboxConfiguration.SANDBOX_ENABLED_KEY, "false");
        new ScriptSandboxNotice(off).warnWhenTheSandboxIsOff();
        assertEquals(1, lines.list.size());
        assertEquals(Level.WARN, lines.list.get(0).getLevel());
        assertTrue(lines.list.get(0).getFormattedMessage(), lines.list.get(0).getFormattedMessage()
                .contains(ScriptSandboxConfiguration.SANDBOX_ENABLED_KEY));
    }

    @Test
    public void theDefaultAndTheOnSwitchLogNothing() {
        new ScriptSandboxNotice(new MockEnvironment()).warnWhenTheSandboxIsOff();
        new ScriptSandboxNotice(new MockEnvironment().withProperty(ScriptSandboxConfiguration.SANDBOX_ENABLED_KEY, "true"))
                .warnWhenTheSandboxIsOff();
        assertTrue(lines.list.isEmpty());
    }
}
