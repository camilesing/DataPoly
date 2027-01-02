// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.logger;

import com.cs.common.service.DisplayRecord;
import com.cs.core.dto.ErrorRecord;
import com.cs.core.dto.ExecuteSqlRecord;
import com.cs.core.dto.ScripDebugRecord;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public final class DebugExecuteLogger {

    /** Who receives every record the debug list receives: a debug session (B2). */
    public interface Listener {

        void accept(DisplayRecord record);
    }

    private static final ThreadLocal<List<DisplayRecord>> threadLocal = new ThreadLocal<>();
    /** The debug session receiving every record (and the log module's lines); null outside a session. */
    private static final ThreadLocal<Listener> fed = new ThreadLocal<>();

    public static void init() {
        // concurrent list: after a script timeout the request thread walks the records while the
        // abandoned script thread may still be appending to the very same list
        threadLocal.set(new CopyOnWriteArrayList<>());
        fed.remove();
    }

    /** A session receiving every record from now on, on this thread (and on the script thread through {@link #adopt}). */
    public static void feed(Listener listener) {
        fed.set(listener);
    }

    public static void unfeed(Listener listener) {
        if (fed.get() == listener) {
            fed.remove();
        }
    }

    /** The listener bound on this thread, for handing it to the script thread beside the list. */
    public static Listener listener() {
        return fed.get();
    }

    /** Binds a listener another thread captured with {@link #listener()}; null drops the binding again. */
    public static void adoptListener(Listener listener) {
        if (null != listener) {
            fed.set(listener);
        } else {
            fed.remove();
        }
    }

    /**
     * A log.info/warn/error line of the script: the server log got it already; the fed session gets it as a
     * trace event. Nothing goes to the debug list — print keeps that place.
     */
    public static void log(String level, String text) {
        Listener listener = fed.get();
        if (listener instanceof DebugSessionAware) {
            ((DebugSessionAware) listener).log(level, text);
        }
    }

    /** What a listener offers beyond the records: the log module's lines, by level. */
    public interface DebugSessionAware {

        void log(String level, String text);
    }

    private static void feed(DisplayRecord record) {
        Listener listener = fed.get();
        if (null != listener) {
            listener.accept(record);
        }
    }

    /**
     * Raw list bound to the current thread — the instance itself, so a worker thread can append to
     * it through {@link #adopt(List)}; null when this thread never called {@link #init()}.
     */
    public static List<DisplayRecord> current() {
        return threadLocal.get();
    }

    /**
     * Binds a list that was captured with {@link #current()} on another thread; null drops the
     * binding of the current thread again.
     */
    public static void adopt(List<DisplayRecord> list) {
        if (null != list) {
            threadLocal.set(list);
        } else {
            threadLocal.remove();
        }
    }

    public static void add(String sql, List parameters, Long costs) {
        add(new ExecuteSqlRecord(sql, parameters, costs));
    }

    public static void add(String text) {
        add(new ScripDebugRecord(text));
    }

    private static void add(DisplayRecord record) {
        List<DisplayRecord> list = threadLocal.get();
        if (null != list) {
            list.add(record);
        }
        feed(record);
    }

    /**
     * A script's run-time failure: one more record in the list the request thread reads, so the editor's error
     * line survives the thread change the way the sql and print records do — and one event of the fed session
     * even on a run without a list. The list is the one the script thread adopted.
     */
    public static void addError(int line, String message, String source) {
        add(new ErrorRecord(line, message, source));
    }

    /** The first run-time failure of the current list, null when the run did not fail on a script. */
    public static ErrorRecord lastError() {
        for (DisplayRecord record : get()) {
            if (record instanceof ErrorRecord) {
                return (ErrorRecord) record;
            }
        }
        return null;
    }

    public static List<DisplayRecord> get() {
        List<DisplayRecord> list = threadLocal.get();
        if (null == list) {
            return Collections.emptyList();
        }
        return list;
    }

    public static void clear() {
        threadLocal.remove();
        fed.remove();
    }
}
