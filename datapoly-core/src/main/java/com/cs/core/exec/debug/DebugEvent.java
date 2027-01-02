// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.debug;

import lombok.Builder;
import lombok.Data;

/**
 * One entry of a debug session's trace (B2): what the script did, in order, with no script text. The kinds:
 * {@code start} (the run began), {@code step} (the script is about to run the statement at {@code line}),
 * {@code sql} (a db module statement, with its parameters and cost in ms), {@code print} ({@code log.print}),
 * {@code log} (a {@code log.info/warn/error} line, with its level), {@code error} (the failure, at its line),
 * {@code done} (the run ended: stopped, failed or completed, with its elapsed time). {@code seq} is monotonic
 * per session; a reader asks for the events after the last seq it saw. SQL parameter values and print text
 * carry the same sensitivity as the debug panel's log — they reach the browser of the user who runs the
 * session and never go to the server log.
 */
@Data
@Builder
public class DebugEvent {

    public static final String START = "start";
    public static final String STEP = "step";
    public static final String SQL = "sql";
    public static final String PRINT = "print";
    public static final String LOG = "log";
    public static final String ERROR = "error";
    public static final String DONE = "done";

    private long seq;
    private String kind;
    /** The wall clock of the event, epoch milliseconds. */
    private long at;
    /** The script line of a step or an error; 0 for the others. */
    private int line;
    /** The text of a print/log event, the SQL of an sql event. */
    private String text;
    /** The message of an error event. */
    private String message;
    /** The level of a log event (INFO/WARN/ERROR); null for the others. */
    private String level;
    /** The bound parameters of an sql event, as the debug panel renders them; null for the others. */
    private Object params;
    /** The cost of an sql event in ms; null for the others. */
    private Long costs;
    /** Whether the run was stopped by the user (done). */
    private Boolean stopped;
    /** How long the run took (done). */
    private Long elapsedMs;
}
