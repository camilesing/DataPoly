// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.testing;

import org.junit.rules.ExternalResource;

import java.io.InputStream;
import java.io.PrintStream;

/**
 * JUnit 4 rule for tests that swap the standard streams (System.setOut / setErr / setIn) to capture
 * what code under test writes: it puts the streams back after the test however it ends, so a failure
 * in the middle no longer leaves every later test printing into somebody's buffer.
 */
public final class RestoreStandardStreams extends ExternalResource {
    private PrintStream out;
    private PrintStream err;
    private InputStream in;

    @Override
    protected void before() {
        out = System.out;
        err = System.err;
        in = System.in;
    }

    @Override
    protected void after() {
        System.setOut(out);
        System.setErr(err);
        System.setIn(in);
    }
}
