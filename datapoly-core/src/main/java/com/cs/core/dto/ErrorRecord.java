// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import com.cs.common.service.DisplayRecord;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * A script that failed at run time, placed at the line of the script class it failed on: the first frame of
 * the script's own class in the failure's stack (a closure's frames count, they are inner classes of the
 * script). {@code line} is 0 when no such frame exists — the failure came out of a module the script called,
 * and the editor has no line to mark. {@code source} tells the engine script from a post script (F4).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ErrorRecord implements DisplayRecord {

    public static final String SOURCE_SCRIPT = "script";
    public static final String SOURCE_POST = "post";

    private int line;
    private String message;
    private String source;

    @Override
    public String getDisplayText() {
        return "==>     Error: " + (line > 0 ? "line " + line + ": " : "") + message;
    }
}
