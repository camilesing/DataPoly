// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.deploy;

import ch.qos.logback.classic.AsyncAppender;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.AsyncAppenderBase;
import ch.qos.logback.core.ConsoleAppender;
import ch.qos.logback.core.rolling.RollingFileAppender;
import ch.qos.logback.core.status.Status;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.BlockingQueue;

import static org.junit.Assert.*;

/**
 * The gateway ships two synchronous INFO lines per request ({@code ClientAddressFilter}: the access
 * line and the completion line, both with the trace id); its logback configuration must keep that
 * I/O off the request thread. The real {@code logback-gateway.xml} is
 * configured here (only the log directory and the runtime file scan are neutralised) and the
 * appenders are checked for what they promise: under pressure INFO may be dropped, WARN and ERROR
 * are never dropped.
 */
public class GatewayLogbackConfigTest {

    private static final String RESOURCE = "logback-gateway.xml";
    private static final int QUEUE_SIZE = 8192;
    private static final int DISCARDING_THRESHOLD = 1024;

    private Path logHome;
    private final List<LoggerContext> contexts = new ArrayList<>();

    @Before
    public void createLogHome() throws IOException {
        logHome = Files.createTempDirectory("logback-gateway-test");
    }

    @After
    public void stopContexts() {
        for (LoggerContext context : contexts) {
            context.stop();
        }
    }

    @Test
    public void rootLogsThroughAsyncAppendersOnly() throws Exception {
        Logger root = configure().getLogger(Logger.ROOT_LOGGER_NAME);

        Appender<ILoggingEvent> stdout = root.getAppender("ASYNC_STDOUT");
        Appender<ILoggingEvent> file = root.getAppender("ASYNC_FILE");
        assertTrue(String.valueOf(stdout), stdout instanceof AsyncAppender);
        assertTrue(String.valueOf(file), file instanceof AsyncAppender);

        // the plain appenders are reachable only through their async wrapper
        assertNull("STDOUT must not be attached to root directly", root.getAppender("STDOUT"));
        assertNull("FILE must not be attached to root directly", root.getAppender("FILE"));
        assertEquals(2, size(root.iteratorForAppenders()));
        assertTrue(String.valueOf(firstDelegate(stdout)), firstDelegate(stdout) instanceof ConsoleAppender);

        Appender<ILoggingEvent> rolling = firstDelegate(file);
        assertTrue(String.valueOf(rolling), rolling instanceof RollingFileAppender);
        assertEquals(logHome.resolve("gateway_server.log").toString(), ((RollingFileAppender<?>) rolling).getFile());
    }

    @Test
    public void asyncAppendersStateWhatMayBeDroppedAndWhatIsNeverLost() throws Exception {
        Logger root = configure().getLogger(Logger.ROOT_LOGGER_NAME);

        for (String name : new String[] {"ASYNC_STDOUT", "ASYNC_FILE"}) {
            AsyncAppender appender = (AsyncAppender) root.getAppender(name);
            // a burst buffer far above the default of 256
            assertEquals(name + " queueSize", QUEUE_SIZE, appender.getQueueSize());
            // below this remaining capacity INFO (the access log) starts being dropped ...
            assertEquals(name + " discardingThreshold", DISCARDING_THRESHOLD, appender.getDiscardingThreshold());
            // ... while a full queue blocks the caller instead of losing WARN/ERROR
            assertFalse(name + " neverBlock", appender.isNeverBlock());
            // the pattern carries no caller information: no stack walk per event
            assertFalse(name + " includeCallerData", appender.isIncludeCallerData());
        }
    }

    @Test
    public void accessLinesAndErrorsReachTheFileInOrder() throws Exception {
        LoggerContext context = configure();
        Logger gatewayLogger = context.getLogger("com.cs.gateway.filter.ClientAddressFilter");
        // the file is what this test is about: keep the expected ERROR line out of the suite's console
        root(context).getAppender("ASYNC_STDOUT").stop();

        gatewayLogger.info("access api from client : 10.0.0.1, path : /api/v1/orders, method : GET");
        gatewayLogger.info("access api from client : 10.0.0.2, path : /api/v1/orders, method : POST");
        gatewayLogger.error("expected ERROR line written by GatewayLogbackConfigTest");

        context.stop(); // drains the async queues (maxFlushTime)

        List<String> lines = Files.readAllLines(logHome.resolve("gateway_server.log"));
        assertEquals(lines.toString(), 3, lines.size());
        assertTrue(lines.get(0), lines.get(0).contains("[INFO ") && lines.get(0).endsWith("10.0.0.1, path : /api/v1/orders, method : GET"));
        assertTrue(lines.get(1), lines.get(1).contains("[INFO ") && lines.get(1).endsWith("10.0.0.2, path : /api/v1/orders, method : POST"));
        assertTrue(lines.get(2), lines.get(2).contains("[ERROR]") && lines.get(2).endsWith("expected ERROR line written by GatewayLogbackConfigTest"));
    }

    @Test
    public void underPressureInfoIsDiscardedWhileWarningsAndErrorsAreKept() throws Exception {
        LoggerContext context = configure();
        Logger logger = context.getLogger("pressure");
        AsyncAppender appender = (AsyncAppender) context.getLogger(Logger.ROOT_LOGGER_NAME).getAppender("ASYNC_FILE");
        appender.stop(); // no worker thread any more: the queue only changes through the calls below

        BlockingQueue<ILoggingEvent> queue = queueOf(appender);
        Method append = // generic erasure: append(E) is declared as append(Object)
        AsyncAppenderBase.class.getDeclaredMethod("append", Object.class);
        append.setAccessible(true);

        // a backlog that leaves the last 512 slots: below the 1024 threshold
        queue.clear();
        for (int i = 0; i < QUEUE_SIZE - 512; i++) {
            assertTrue(queue.add(event(logger, Level.INFO, "backlog " + i)));
        }
        int backlog = queue.size();
        assertTrue(backlog > 0);

        append.invoke(appender, event(logger, Level.INFO, "access api from client"));
        assertEquals("INFO is the level that gives way under pressure", backlog, queue.size());

        append.invoke(appender, event(logger, Level.WARN, "Token generate rate limited for client"));
        append.invoke(appender, event(logger, Level.ERROR, "Firewall rules unavailable for client"));
        assertEquals("WARN and ERROR are exempt from the threshold", backlog + 2, queue.size());
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    /** The shipped configuration with a private log directory and without the runtime file scan. */
    private LoggerContext configure() throws Exception {
        String xml;
        try (InputStream in = GatewayLogbackConfigTest.class.getClassLoader().getResourceAsStream(RESOURCE)) {
            assertNotNull("classpath resource " + RESOURCE, in);
            xml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        String property = "<property name=\"LOG_HOME\" value=\"./logs\"/>";
        assertTrue(xml, xml.contains(property));
        xml = xml.replace(property, "<property name=\"LOG_HOME\" value=\""
                + logHome.toString().replace("\\", "/") + "\"/>");
        xml = xml.replace("<configuration scan=\"true\" scanPeriod=\"5 seconds\">", "<configuration>");

        LoggerContext context = new LoggerContext();
        context.setName("logback-gateway-test");
        // a context built by hand must get what LogbackServiceProvider#initializeLoggerContext installs;
        // without the MDC adapter AsyncAppender throws while preparing the event and loses every line
        context.setMDCAdapter(new LogbackMDCAdapter());
        contexts.add(context);
        JoranConfigurator configurator = new JoranConfigurator();
        configurator.setContext(context);
        configurator.doConfigure(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));

        StringBuilder errors = new StringBuilder();
        for (Status status : context.getStatusManager().getCopyOfStatusList()) {
            if (status.getLevel() == Status.ERROR) {
                errors.append(status).append('\n');
            }
        }
        assertEquals("logback could not apply the shipped configuration:" + errors, 0, errors.length());
        return context;
    }

    private static Logger root(LoggerContext context) {
        return context.getLogger(Logger.ROOT_LOGGER_NAME);
    }

    private static LoggingEvent event(Logger logger, Level level, String message) {
        return new LoggingEvent(GatewayLogbackConfigTest.class.getName(), logger, level, message, null, null);
    }

    @SuppressWarnings("unchecked")
    private static Appender<ILoggingEvent> firstDelegate(Appender<ILoggingEvent> appender) {
        Iterator<Appender<ILoggingEvent>> delegates = ((AsyncAppender) appender).iteratorForAppenders();
        assertTrue("no delegate appender attached to " + appender, delegates.hasNext());
        Appender<ILoggingEvent> first = delegates.next();
        assertFalse("exactly one delegate expected for " + appender, delegates.hasNext());
        return first;
    }

    private static int size(Iterator<?> iterator) {
        int count = 0;
        for (; iterator.hasNext(); iterator.next()) {
            count++;
        }
        return count;
    }

    @SuppressWarnings("unchecked")
    private static BlockingQueue<ILoggingEvent> queueOf(AsyncAppender appender) throws Exception {
        Field field = AsyncAppenderBase.class.getDeclaredField("blockingQueue");
        field.setAccessible(true);
        return (BlockingQueue<ILoggingEvent>) field.get(appender);
    }
}
