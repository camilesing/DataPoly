// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * Collects what one logger prints at WARN while a block runs, for the tests that pin down
 * "a server-side fault must leave a trace with its stack trace, a business failure must not"
 * and "what an unauthenticated caller chooses must not forge log lines". Always detach.
 */
public final class WarnLogCapture {

    private final Logger logger;
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    private WarnLogCapture(Class<?> loggerOwner) {
        this.logger = (Logger) LoggerFactory.getLogger(loggerOwner);
    }

    /** Starts capturing {@code loggerOwner}'s logger; the matching {@link #detach()} is the caller's job. */
    public static WarnLogCapture attach(Class<?> loggerOwner) {
        WarnLogCapture capture = new WarnLogCapture(loggerOwner);
        capture.appender.start();
        capture.logger.addAppender(capture.appender);
        return capture;
    }

    /** The captured WARN events, in order. */
    public List<ILoggingEvent> events() {
        List<ILoggingEvent> events = new ArrayList<>();
        for (ILoggingEvent event : appender.list) {
            if (Level.WARN.equals(event.getLevel())) {
                events.add(event);
            }
        }
        return events;
    }

    /** Formatted messages of the captured WARN events. */
    public List<String> messages() {
        List<String> messages = new ArrayList<>();
        for (ILoggingEvent event : events()) {
            messages.add(event.getFormattedMessage());
        }
        return messages;
    }

    /** The captured WARN events that carry a throwable, i.e. printed with a stack trace. */
    public List<ILoggingEvent> withThrowable() {
        List<ILoggingEvent> traced = new ArrayList<>();
        for (ILoggingEvent event : events()) {
            if (null != event.getThrowableProxy()) {
                traced.add(event);
            }
        }
        return traced;
    }

    public void detach() {
        logger.detachAppender(appender);
        appender.stop();
    }
}
