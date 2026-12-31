// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.deploy;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import ch.qos.logback.core.status.Status;
import com.cs.common.consts.Constants;
import com.cs.common.util.TraceIdUtils;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.*;

/**
 * The servlet services' logback configuration carries the trace id: the pattern prints the MDC key
 * the filter binds, so a line written while a request is handled shows the id the gateway printed
 * for it, and a line written elsewhere (startup, a scheduled job) shows an empty bracket rather
 * than a stale id. The real {@code logback-executor.xml} and {@code logback-manager.xml} are
 * configured here — only the log directory and the runtime file scan are neutralised, the way
 * {@link GatewayLogbackConfigTest} does it for the gateway.
 */
public class TraceIdLogbackConfigTest {

    private static final String[] RESOURCES = {"logback-executor.xml", "logback-manager.xml"};
    private static final String[] FILES = {"executor_server.log", "manager_server.log"};

    @Test
    public void everyLineShowsTheTraceIdBoundAtTheMomentItIsWritten() throws Exception {
        for (int i = 0; i < RESOURCES.length; i++) {
            checkOne(RESOURCES[i], FILES[i]);
        }
    }

    private void checkOne(String resource, String file) throws Exception {
        Path logHome = Files.createTempDirectory("logback-traceid-test");
        LoggerContext context = configure(resource, logHome);
        String traceId = TraceIdUtils.generate();

        // a line from a thread that serves no request, then one from a request the gateway stamped
        context.getLogger("com.cs.manager.SchedulingConfiguration").info("scheduled job without a request");
        context.getMDCAdapter().put(Constants.TRACE_ID_MDC_KEY, traceId);
        context.getLogger("com.cs.executor.filter.GatewaySourceFilter")
                .info("Rejected direct access to executor from [10.0.0.1]: untrusted source address");
        context.stop();

        List<String> lines = Files.readAllLines(logHome.resolve(file));
        assertEquals(resource + " → " + lines, 2, lines.size());
        assertTrue(resource + " → " + lines.get(0),
                lines.get(0).contains("[] [com.cs.manager.SchedulingConfiguration] - scheduled job without a request"));
        assertTrue(resource + " → " + lines.get(1), lines.get(1).contains(
                "[" + traceId + "] [com.cs.executor.filter.GatewaySourceFilter] - Rejected direct access"));
    }

    /** The shipped configuration with a private log directory and without the runtime file scan. */
    private LoggerContext configure(String resource, Path logHome) throws Exception {
        String xml;
        try (InputStream in = TraceIdLogbackConfigTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertNotNull("classpath resource " + resource, in);
            xml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        String property = "<property name=\"LOG_HOME\" value=\"./logs\"/>";
        assertTrue(xml, xml.contains(property));
        xml = xml.replace(property, "<property name=\"LOG_HOME\" value=\""
                + logHome.toString().replace("\\", "/") + "\"/>");
        xml = xml.replace("<configuration scan=\"true\" scanPeriod=\"5 seconds\">", "<configuration>");

        LoggerContext context = new LoggerContext();
        context.setName("logback-traceid-test");
        // a context built by hand must get what LogbackServiceProvider#initializeLoggerContext installs
        context.setMDCAdapter(new LogbackMDCAdapter());
        JoranConfigurator configurator = new JoranConfigurator();
        configurator.setContext(context);
        configurator.doConfigure(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));

        StringBuilder errors = new StringBuilder();
        for (Status status : context.getStatusManager().getCopyOfStatusList()) {
            if (status.getLevel() == Status.ERROR) {
                errors.append(status).append('\n');
            }
        }
        assertEquals(resource + ": logback could not apply the shipped configuration:" + errors, 0, errors.length());
        return context;
    }
}
