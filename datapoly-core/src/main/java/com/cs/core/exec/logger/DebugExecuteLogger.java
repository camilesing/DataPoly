// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.logger;

import com.cs.common.service.DisplayRecord;
import com.cs.core.dto.*;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

public final class DebugExecuteLogger {

    private static final ThreadLocal<List<DisplayRecord>> threadLocal = new ThreadLocal<>();

    public static void init() {
        // concurrent list: after a script timeout the request thread walks the records while the
        // abandoned script thread may still be appending to the very same list
        threadLocal.set(new CopyOnWriteArrayList<>());
    }

    /**
     * Raw list bound to the current thread — the instance itself, so a worker thread can append
     * to it through {@link #adopt(List)}; null when this thread never called {@link #init()}.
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
        List<DisplayRecord> list = threadLocal.get();
        if (null != list) {
            list.add(new ExecuteSqlRecord(sql, parameters, costs));
        }
    }

    public static void add(String text) {
        List<DisplayRecord> list = threadLocal.get();
        if (null != list) {
            list.add(new ScripDebugRecord(text));
        }
    }

    /**
     * A script's run-time failure: one more record in the list the request thread reads, so the editor's error
     * line survives the thread change the way the sql and print records do. The list is the one the script thread
     * adopted; a run without a debug list records nothing, the failure travels as the exception itself.
     */
    public static void addError(int line, String message, String source) {
        List<DisplayRecord> list = threadLocal.get();
        if (null != list) {
            list.add(new ErrorRecord(line, message, source));
        }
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
    }
}
