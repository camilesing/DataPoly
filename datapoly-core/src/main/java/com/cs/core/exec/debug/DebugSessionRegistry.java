// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.debug;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The debug sessions of the JVM (B2): bounded (64), evicted idle, never keyed by a token. A session belongs to
 * the user who opened it — {@link #get} answers it to that user only — and lives until its run is over and it
 * has been idle for a while, or until the bound is reached and the oldest has to go. Not {@code CacheUtils}:
 * a session is JVM state of the manager, not a cached value. The sweep runs on access and from the manager's
 * scheduler ({@link #sweep}); the idle TTL is the script timeout's upper bound plus a minute, so a session
 * whose run is still going under the longest timeout allowed is never swept from under it.
 */
public final class DebugSessionRegistry {

    /** The most sessions kept at once; an opening beyond evicts the oldest that is over. */
    public static final int MAX_SESSIONS = 64;
    /** The longest a script may run (the per-API bound), in seconds. */
    public static final long LONGEST_RUN_SECONDS = 86_400L;
    /** How long a finished session stays readable: the longest run plus a minute, so a reader that polls after
     * the end still finds the last events. */
    public static final long IDLE_MILLIS = (LONGEST_RUN_SECONDS + 60L) * 1000L;

    private static final DebugSessionRegistry INSTANCE = new DebugSessionRegistry();

    private final Map<String, DebugSession> sessions = new LinkedHashMap<>(16, 0.75f, false);

    private DebugSessionRegistry() {
    }

    public static DebugSessionRegistry getInstance() {
        return INSTANCE;
    }

    /** Opens a session for the user; the oldest one that is over is evicted when the bound is reached. */
    public synchronized DebugSession open(String user) {
        if (null == user || user.isEmpty()) {
            // a session without an owner would answer to anyone: the caller is authenticated, the name is required
            throw new IllegalArgumentException("a debug session needs the user who opens it");
        }
        sweep();
        if (sessions.size() >= MAX_SESSIONS) {
            Iterator<DebugSession> oldest = sessions.values().iterator();
            while (sessions.size() >= MAX_SESSIONS && oldest.hasNext()) {
                DebugSession candidate = oldest.next();
                if (candidate.isTerminal()) {
                    oldest.remove();
                }
            }
            // every session still running and the bound is reached: the one opened first goes, running or not
            if (sessions.size() >= MAX_SESSIONS) {
                DebugSession first = sessions.values().iterator().next();
                first.stop();
                sessions.remove(first.getId());
            }
        }
        DebugSession session = new DebugSession(UUID.randomUUID().toString().replace("-", ""), user);
        sessions.put(session.getId(), session);
        return session;
    }

    /** The session for its own user; null when there is none, it is gone, or it belongs to someone else. */
    public synchronized DebugSession get(String id, String user) {
        if (null == id) {
            return null;
        }
        DebugSession session = sessions.get(id);
        // no name, no session: an anonymous caller gets nothing, whoever opened it
        if (null == session || null == user || !user.equals(session.getUser())) {
            return null;
        }
        sweep();
        return session;
    }

    /** Drops the sessions that are over and idle; what {@link #open} and {@link #get} do on access. */
    public synchronized int sweep() {
        long now = System.currentTimeMillis();
        int dropped = 0;
        Iterator<DebugSession> it = sessions.values().iterator();
        while (it.hasNext()) {
            DebugSession session = it.next();
            if (session.isTerminal() && now - session.getEndedAt() > IDLE_MILLIS) {
                it.remove();
                dropped++;
            }
        }
        return dropped;
    }

    /** Ends the session's run: the terminal state and event, then the listener is uninstalled. */
    public synchronized void end(DebugSession session, boolean stopped, boolean failed, long startedAt) {
        session.end(stopped, failed, startedAt);
        session.uninstall();
    }

    /** Sessions held right now; for a test. */
    public synchronized int size() {
        return sessions.size();
    }

    /** The sessions in opening order; for a test. */
    public synchronized List<DebugSession> all() {
        return new ArrayList<>(sessions.values());
    }

    /** Forgets everything; for a test. */
    public synchronized void clear() {
        for (DebugSession session : sessions.values()) {
            session.uninstall();
        }
        sessions.clear();
    }
}
