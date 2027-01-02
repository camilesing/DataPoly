// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.debug;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;


/** A session's trace (B2): seq monotonic, the ring and its truncation flag, the event kinds, the end states, stopping. */
public class DebugSessionTest {

    @After
    public void cleanUp() {
        com.cs.core.exec.logger.DebugExecuteLogger.clear();
    }

    @Test
    public void seqIsMonotonicAndTheReaderGetsTheEventsAfterItsCursor() {
        DebugSession session = new DebugSession("s1", "alice");
        session.step(1);
        session.step(2);
        session.step(3);
        Assert.assertEquals(3L, session.lastSeq());
        List<DebugEvent> all = session.eventsAfter(0, 500);
        Assert.assertEquals(Arrays.asList(1L, 2L, 3L), Arrays.asList(all.get(0).getSeq(), all.get(1).getSeq(), all.get(2).getSeq()));
        Assert.assertEquals(DebugEvent.STEP, all.get(0).getKind());
        Assert.assertEquals(2, all.get(1).getLine());
        Assert.assertEquals("the cursor: what came after seq 1", 2, session.eventsAfter(1, 500).size());
        Assert.assertEquals("nothing new", 0, session.eventsAfter(3, 500).size());
        Assert.assertEquals("the limit caps the answer", 1, session.eventsAfter(0, 1).size());
        Assert.assertTrue("at is set on every event", all.stream().allMatch(e -> e.getAt() > 0));
    }

    @Test
    public void theRecordsOfTheDebugListBecomeSqlPrintAndErrorEvents() {
        DebugSession session = new DebugSession("s2", "alice");
        try {
            // the service's order: the list first, then the session installs itself onto the thread
            com.cs.core.exec.logger.DebugExecuteLogger.init();
            session.install();
            com.cs.core.exec.logger.DebugExecuteLogger.add("select 1", Arrays.asList(1, "a"), 7L);
            com.cs.core.exec.logger.DebugExecuteLogger.add("hello");
            com.cs.core.exec.logger.DebugExecuteLogger.addError(9, "boom", "script");
            com.cs.core.exec.logger.DebugExecuteLogger.log("WARN", "be careful");
            session.step(4);
            List<DebugEvent> events = session.eventsAfter(0, 500);
            Assert.assertEquals(Arrays.asList(DebugEvent.START, DebugEvent.SQL, DebugEvent.PRINT, DebugEvent.ERROR, DebugEvent.LOG, DebugEvent.STEP),
                    kinds(events));
            DebugEvent sql = events.get(1);
            Assert.assertEquals("select 1", sql.getText());
            Assert.assertEquals(Arrays.asList(1, "a"), sql.getParams());
            Assert.assertEquals(Long.valueOf(7), sql.getCosts());
            Assert.assertEquals("hello", events.get(2).getText());
            Assert.assertEquals(9, events.get(3).getLine());
            Assert.assertEquals("boom", events.get(3).getMessage());
            Assert.assertEquals("WARN", events.get(4).getLevel());
            Assert.assertEquals("be careful", events.get(4).getText());
            // the debug list itself is untouched by the session: the panel reads what it always read
            Assert.assertEquals(3, com.cs.core.exec.logger.DebugExecuteLogger.get().size());
        } finally {
            session.uninstall();
        }
        // uninstalled: nothing more reaches it
        com.cs.core.exec.logger.DebugExecuteLogger.add("after");
        Assert.assertEquals(6, session.size());
    }

    private static List<String> kinds(List<DebugEvent> events) {
        List<String> kinds = new java.util.ArrayList<>();
        for (DebugEvent event : events) {
            kinds.add(event.getKind());
        }
        return kinds;
    }

    @Test
    public void theRingOverwritesItsOldestAndSaysSo() {
        DebugSession session = new DebugSession("s3", "alice");
        for (int i = 0; i < DebugSession.MAX_EVENTS + 10; i++) {
            session.step(i + 1);
        }
        Assert.assertEquals(DebugSession.MAX_EVENTS, session.size());
        Assert.assertTrue(session.wasTruncated());
        List<DebugEvent> events = session.eventsAfter(0, DebugSession.MAX_EVENTS);
        Assert.assertEquals("the oldest kept is the 11th step", 11, events.get(0).getLine());
        Assert.assertEquals("the newest is the last", DebugSession.MAX_EVENTS + 10, events.get(events.size() - 1).getLine());
        Assert.assertEquals("seq still counts every event", DebugSession.MAX_EVENTS + 10L, session.lastSeq());
    }

    /** Round 3, C3: followers hear every event as it is added, are told when the run is over, and a failing one is dropped without a word. */
    @Test
    public void followersHearEveryEventAndTheEndAndAFailingOneIsTolerated() {
        DebugSession session = new DebugSession("s-follower", "alice");
        List<Long> heard = new java.util.ArrayList<>();
        List<String> ended = new java.util.ArrayList<>();
        DebugSession.Follower quiet = new DebugSession.Follower() {
            @Override
            public void onEvent(DebugEvent event) {
                heard.add(event.getSeq());
            }

            @Override
            public void onEnd() {
                ended.add("quiet");
            }
        };
        DebugSession.Follower broken = new DebugSession.Follower() {
            @Override
            public void onEvent(DebugEvent event) {
                throw new IllegalStateException("the reader went away");
            }

            @Override
            public void onEnd() {
                ended.add("broken");
            }
        };
        session.step(1);
        Assert.assertTrue("not following yet", heard.isEmpty());
        session.follow(broken);
        session.follow(quiet);
        session.step(2);
        session.log("info", "hi");
        Assert.assertEquals("every event after following, in order, the failing follower notwithstanding",
                java.util.Arrays.asList(2L, 3L), heard);
        session.unfollow(quiet);
        session.step(3);
        Assert.assertEquals("unfollowed: hears nothing more", java.util.Arrays.asList(2L, 3L), heard);
        session.follow(quiet);
        session.end(false, false, System.currentTimeMillis());
        Assert.assertEquals("the terminal event reached the follower (seq 5: step 3 took 4 while unfollowed), then the end",
                java.util.Arrays.asList(2L, 3L, 5L), heard);
        Assert.assertEquals(java.util.Arrays.asList("broken", "quiet"), ended);
    }
    @Test
    public void endRecordsTheTerminalStateOnceAndStopCancelsTheBoundFuture() throws Exception {
        DebugSession done = new DebugSession("s4", "alice");
        done.install();
        done.end(false, false, System.currentTimeMillis() - 5);
        Assert.assertEquals(DebugSession.State.DONE, done.getState());
        done.end(true, false, System.currentTimeMillis());
        Assert.assertEquals("ended once", DebugSession.State.DONE, done.getState());
        DebugEvent last = done.snapshot().get(done.snapshot().size() - 1);
        Assert.assertEquals(DebugEvent.DONE, last.getKind());
        Assert.assertEquals(Boolean.FALSE, last.getStopped());
        Assert.assertTrue(last.getElapsedMs() >= 5);

        DebugSession stopped = new DebugSession("s5", "alice");
        stopped.end(true, false, System.currentTimeMillis());
        Assert.assertEquals(DebugSession.State.STOPPED, stopped.getState());
        DebugSession failed = new DebugSession("s6", "alice");
        failed.end(false, true, System.currentTimeMillis());
        Assert.assertEquals(DebugSession.State.FAILED, failed.getState());
        Assert.assertTrue("a stopped session is terminal", stopped.isTerminal());

        // stop cancels the future the executor bound
        DebugSession running = new DebugSession("s7", "alice");
        CountDownLatch entered = new CountDownLatch(1);
        FutureTask<Void> task = new FutureTask<>(() -> {
            entered.countDown();
            Thread.sleep(60_000);
            return null;
        });
        Thread thread = new Thread(task, "debug-session-test-task");
        thread.setDaemon(true);
        Assert.assertFalse("nothing bound yet: nothing to stop", running.stop());
        running.bound(task);
        thread.start();
        Assert.assertTrue(entered.await(5, TimeUnit.SECONDS));
        Assert.assertTrue(running.stop());
        Assert.assertTrue(task.isCancelled());
        thread.join(5000);
        Assert.assertFalse("a terminal session does not stop again", running.stop() && true);
        running.end(true, false, System.currentTimeMillis());
        Assert.assertFalse(running.stop());
    }

    /** B4: the metrics count the steps and the end by result; the DEBUG lines name the id and nothing else. */
    @Test
    public void theMetricsAndTheLogLinesCarryTheIdAndTheResultAlone() {
        io.micrometer.core.instrument.simple.SimpleMeterRegistry registry = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        DebugSessionMetrics.registry(registry);
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(DebugSession.class);
        ch.qos.logback.classic.Level previous = logger.getLevel();
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> lines = new ch.qos.logback.core.read.ListAppender<>();
        logger.addAppender(lines);
        logger.setLevel(ch.qos.logback.classic.Level.DEBUG);
        lines.start();
        try {
            DebugSession session = new DebugSession("metrics-1", "alice-the-secret");
            session.install();
            session.step(1);
            session.step(2);
            session.step(2);
            session.end(true, false, System.currentTimeMillis() - 12);
            Assert.assertEquals(3D, registry.counter("datapoly.script.debug.steps").count(), 0D);
            Assert.assertEquals(1D, registry.counter("datapoly.script.debug.session", "result", "stopped").count(), 0D);
            Assert.assertEquals(0D, registry.counter("datapoly.script.debug.session", "result", "done").count(), 0D);
            Assert.assertEquals("a start line and an end line", 2, lines.list.size());
            String all = lines.list.get(0).getFormattedMessage() + lines.list.get(1).getFormattedMessage();
            Assert.assertTrue(all, all.contains("metrics-1") && all.contains("STOPPED"));
            Assert.assertFalse("the user never reaches the log", all.contains("alice-the-secret"));
            Assert.assertFalse("no event text", all.contains("step"));
        } finally {
            logger.detachAppender(lines);
            logger.setLevel(previous);
            DebugSessionMetrics.registry(null);
            registry.close();
        }
    }

    @Test
    public void noScriptTextIsEverKeptAndToStringIsDiscreet() {
        DebugSession session = new DebugSession("s8", "alice");
        session.step(7);
        Assert.assertFalse(session.toString().contains("alice"));
        Assert.assertEquals("s8", session.getId());
        Assert.assertEquals("alice", session.getUser());
        Assert.assertEquals(Collections.emptyList(), new DebugSession("s9", "bob").eventsAfter(0, 10));
    }
}
