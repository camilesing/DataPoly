// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.util;

import lombok.experimental.UtilityClass;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The one judge of what a trace id is. Both the gateway and the servlet services take the value a
 * request carries under {@link Constants#REQUEST_HEADER_TRACE_ID} when it is shaped like an id, and
 * mint their own otherwise — a caller that sent none, or one that sent something that must never
 * reach a log line. So an external caller's well-formed id is the one the whole chain runs under;
 * the gateway's own id is simply the one it minted for a caller that brought none.
 */
@UtilityClass
public class TraceIdUtils {

    /** The longest id a request may carry: the gateway's own UUIDs are 36 characters. */
    public static final int MAX_LENGTH = 64;

    /**
     * The characters an id may be written with. Anything else — a line break, a bracket, a space —
     * would let a caller forge or break a log line, so such a value is replaced, never logged.
     */
    private static final Pattern WELL_FORMED = Pattern.compile("[0-9A-Za-z._-]{1," + MAX_LENGTH + "}");

    /** A fresh id: a random UUID in its canonical lower-case form. */
    public static String generate() {
        return UUID.randomUUID().toString();
    }

    /** The id a request carries when it is well formed, a fresh one otherwise. */
    public static String resolve(String incoming) {
        if (null == incoming) {
            return generate();
        }
        String candidate = incoming.trim();
        return WELL_FORMED.matcher(candidate).matches() ? candidate : generate();
    }

    public static boolean isWellFormed(String value) {
        return null != value && WELL_FORMED.matcher(value).matches();
    }
}
