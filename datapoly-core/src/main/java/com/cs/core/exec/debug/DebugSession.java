// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.debug;

import com.cs.common.service.DisplayRecord;
import com.cs.core.dto.ErrorRecord;
import com.cs.core.dto.ExecuteSqlRecord;
import com.cs.core.dto.ScripDebugRecord;
import com.cs.core.exec.engine.impl.DebugHook;
import com.cs.core.exec.logger.DebugExecuteLogger;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A debug run's trace (B2): the events the script produces while it runs, kept for the browser to read in
 * order. Implements {@link DebugHook} — the debug compilation calls {@link #step} in front of every statement —
 * and, through {@link DebugExecuteLogger#feed}, receives the sql and print records the db and log modules write
 * into the debug list, so the trace shows a step and the SQL that ran after it in one sequence. No script text
 * is ever kept: a step is a line number, a print is what the script printed.
 *
 * <p>The buffer is a ring (2000 events): a long loop overwrites its oldest events, and the reader is told so
 * ({@link #wasTruncated}) — the trace is for watching a run, not for replaying a million iterations. The
 * session is not a thread and does not pause the script: the script runs under the API's timeout, the session
 * only records; {@link #stop} cancels the execution's future, which the ThreadInterrupt transform turns into
 * an interruption of the script thread.
 *
 * <p>Not a cache entry and not keyed by a token: {@link DebugSessionRegistry} holds the sessions of the JVM,
 * and the endpoints hand one out only to the user who opened it.
 */
@lombok.extern.slf4j.Slf4j
public final class DebugSession implements DebugHook, com.cs.core.exec.logger.DebugExecuteLogger.Listener,
        com.cs.core.exec.logger.DebugExecuteLogger.DebugSessionAware {

    /** The most events a session keeps; beyond, the oldest are overwritten. */
    public static final int MAX_EVENTS = 2000;

    public enum State { RUNNING, DONE, STOPPED, FAILED }

    private final String id;
    private final String user;
    private final long createdAt = System.currentTimeMillis();
    private final AtomicLong seq = new AtomicLong();
    private final Deque<DebugEvent> events = new ArrayDeque<>(MAX_EVENTS);
    private volatile boolean truncated;
    private volatile State state = State.RUNNING;
    private volatile long endedAt;
    /** The execution's future, bound by the executor when it submits the script; cancelled by {@link #stop}. */
    private final AtomicReference<Future<?>> future = new AtomicReference<>();
    /** The live readers (round 3, C3): every event as it is added; the SSE stream is one, and leaves when it ends. */
    private final List<Follower> followers = new java.util.concurrent.CopyOnWriteArrayList<>();

    DebugSession(String id, String user) {
        this.id = id;
        this.user = user;
    }

    public String getId() {
        return id;
    }

    public String getUser() {
        return user;
    }

    public State getState() {
        return state;
    }

    public long getCreatedAt() {
        return createdAt;
    }

    public long getEndedAt() {
        return endedAt;
    }

    /** Whether events were overwritten since the session began (the ring overflowed). */
    public boolean wasTruncated() {
        return truncated;
    }

    /** The last seq handed out; a reader starts after it. */
    public long lastSeq() {
        return seq.get();
    }

    /** Whether the session reached a terminal state. */
    public boolean isTerminal() {
        return state != State.RUNNING;
    }

    // ------------------------------------------------------------------ followers (the SSE stream)

    /** A live reader of the trace: called on the script's thread as events are added, so implementations hand off. */
    public interface Follower {
        void onEvent(DebugEvent event);

        /** The run is over and the terminal event went out; nothing follows. */
        void onEnd();
    }

    public void follow(Follower follower) {
        followers.add(follower);
    }

    public void unfollow(Follower follower) {
        followers.remove(follower);
    }

    // ------------------------------------------------------------------ the hook

    @Override
    public void step(int line) {
        DebugSessionMetrics.step();
        add(DebugEvent.builder().kind(DebugEvent.STEP).line(line).build());
    }

    /** The executor binds the execution's future here once it submitted the script. */
    @Override
    public void bound(Future<?> execution) {
        future.set(execution);
    }

    /** The executor hands the records over: this session is the logger's listener from here on (the script thread adopts it). */
    @Override
    public void listens(com.cs.core.exec.logger.DebugExecuteLogger.Listener listener) {
        // the session installs itself through install(); the executor's call confirms the hand-over, nothing to keep
    }

    /**
     * Stops the run: cancels the execution (the ThreadInterrupt transform interrupts the script thread at its
     * next loop or sleep). The executor marks the session stopped when the execution ends; a session that is
     * already over is left as it is.
     */
    public boolean stop() {
        Future<?> execution = future.get();
        if (null == execution || isTerminal()) {
            return false;
        }
        return execution.cancel(true);
    }

    // ------------------------------------------------------------------ the events

    /** What the debug list receives, the session receives too: installed on the request thread by the service. */
    @Override
    public void accept(DisplayRecord record) {
        if (record instanceof ExecuteSqlRecord) {
            ExecuteSqlRecord sql = (ExecuteSqlRecord) record;
            add(DebugEvent.builder().kind(DebugEvent.SQL).text(sql.getSql()).params(sql.getParameter())
                    .costs(sql.getCosts()).build());
        } else if (record instanceof ScripDebugRecord) {
            add(DebugEvent.builder().kind(DebugEvent.PRINT).text(((ScripDebugRecord) record).getDisplayText()).build());
        } else if (record instanceof ErrorRecord) {
            ErrorRecord error = (ErrorRecord) record;
            add(DebugEvent.builder().kind(DebugEvent.ERROR).line(error.getLine()).message(error.getMessage()).build());
        }
    }

    /** A log.info/warn/error line of the script's log module, as the trace shows it. */
    public void log(String level, String text) {
        add(DebugEvent.builder().kind(DebugEvent.LOG).level(level).text(text).build());
    }
    /** The session starts listening: the trace's first event, and one DEBUG line (the id, never the user). */
    public void install() {
        DebugExecuteLogger.feed(this);
        add(DebugEvent.builder().kind(DebugEvent.START).build());
        log.debug("Debug session {} started", id);
    }

    void uninstall() {
        DebugExecuteLogger.unfeed(this);
    }

    /** The run is over: the terminal event, and the state a reader sees. */
    void end(boolean stopped, boolean failed, long startedAt) {
        if (isTerminal()) {
            return;
        }
        this.endedAt = System.currentTimeMillis();
        this.state = stopped ? State.STOPPED : failed ? State.FAILED : State.DONE;
        add(DebugEvent.builder().kind(DebugEvent.DONE).stopped(stopped).elapsedMs(endedAt - startedAt).build());
        for (Follower follower : followers) {
            follower.onEnd();
        }
        DebugSessionMetrics.ended(state.name().toLowerCase(java.util.Locale.ROOT));
        // the id, how it ended, how much it traced: no user, no script, no event text
        log.debug("Debug session {} ended: {} events={} elapsed={}ms truncated={}", id, state, size(),
                endedAt - startedAt, truncated);
    }

    private void add(DebugEvent event) {
        event.setSeq(seq.incrementAndGet());
        event.setAt(System.currentTimeMillis());
        synchronized (events) {
            if (events.size() >= MAX_EVENTS) {
                events.pollFirst();
                truncated = true;
            }
            events.addLast(event);
        }
        // outside the ring's lock: a slow reader must not hold the script up, and a failing one is its own problem
        for (Follower follower : followers) {
            try {
                follower.onEvent(event);
            } catch (RuntimeException e) {
                log.debug("A trace follower failed on session {}: {}", id, e.toString());
            }
        }
    }

    /** The events after {@code afterSeq}, in order; at most {@code limit} of them. */
    public List<DebugEvent> eventsAfter(long afterSeq, int limit) {
        List<DebugEvent> found = new ArrayList<>();
        synchronized (events) {
            for (DebugEvent event : events) {
                if (event.getSeq() > afterSeq) {
                    found.add(event);
                    if (found.size() >= limit) {
                        break;
                    }
                }
            }
        }
        return found;
    }

    /** How many events the ring holds right now. */
    public int size() {
        synchronized (events) {
            return events.size();
        }
    }

    /** The ring's contents as a list, for a test. */
    public List<DebugEvent> snapshot() {
        List<DebugEvent> copy = new ArrayList<>();
        synchronized (events) {
            copy.addAll(events);
        }
        return Collections.unmodifiableList(copy);
    }

    @Override
    public String toString() {
        return "DebugSession{" + id + ", " + state + ", events=" + size() + (truncated ? ", truncated" : "") + "}";
    }
}
