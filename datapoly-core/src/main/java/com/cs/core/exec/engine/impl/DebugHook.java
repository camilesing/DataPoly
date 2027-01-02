// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine.impl;

/**
 * What a debug compilation calls: {@link DebugStepTransformation} puts {@code __dp.step(line)} in front of
 * every statement of the script, and the executor binds an implementation of this under {@code __dp} for a
 * debug run only. The production compilation carries no such call, so a production run never needs one.
 */
public interface DebugHook {

    /** The script is about to run the statement that starts on this line (1-based, the script's own numbering). */
    void step(int line);
}
