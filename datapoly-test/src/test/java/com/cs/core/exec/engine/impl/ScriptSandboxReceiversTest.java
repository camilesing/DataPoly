// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine.impl;

import groovy.lang.Binding;
import groovy.lang.GroovyShell;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

/**
 * Regression matrix: Groovy dispatches by the concrete class of the receiver and DGM execute() exists
 * on every List and on StringBuffer/StringBuilder — the runtime guard once covered the ArrayList
 * family only, so List.of(...), an unmodifiable List or a StringBuilder ran commands unchecked.
 * Every standard receiver of {@code execute()} is probed the same way.
 */
@RunWith(Parameterized.class)
public class ScriptSandboxReceiversTest {

    /** Not a real command: if a guard is missing the script must fail with something other than "ran". */
    private static final String HARMLESS = "dp-sandbox-probe-not-a-command";

    @Parameterized.Parameters(name = "{0}")
    public static Object[][] receivers() {
        String h = "'" + HARMLESS + "'";
        return new Object[][]{
                {"Arrays.asList", "def o = (Object) java.util.Arrays.asList(" + h + "); o.execute()"},
                {"Collections.singletonList", "def o = (Object) java.util.Collections.singletonList(" + h + "); o.execute()"},
                {"Collections.unmodifiableList", "def o = (Object) java.util.Collections.unmodifiableList(new ArrayList()); o.execute()"},
                {"Collections.emptyList", "def o = (Object) java.util.Collections.emptyList(); o.execute()"},
                {"Collections.nCopies", "def o = (Object) java.util.Collections.nCopies(1, " + h + "); o.execute()"},
                {"Collections.synchronizedList", "def o = (Object) java.util.Collections.synchronizedList(new ArrayList()); o.execute()"},
                {"CopyOnWriteArrayList", "def o = (Object) new java.util.concurrent.CopyOnWriteArrayList(); o.execute()"},
                {"List.of, one element", "def l = java.util.List.of(" + h + "); l.execute()"},
                {"List.of, empty", "def l = java.util.List.of(); l.execute()"},
                {"List.of, two elements", "def l = java.util.List.of(" + h + ", 'x'); l.execute()"},
                {"asImmutable", "def l = [" + h + "].asImmutable(); l.execute()"},
                {"asUnmodifiable", "def l = [" + h + "].asUnmodifiable(); l.execute()"},
                {"ArrayList.subList", "def l = new ArrayList().subList(0, 0); l.execute()"},
                {"LinkedList.subList", "def l = new java.util.LinkedList().subList(0, 0); l.execute()"},
                {"CopyOnWriteArrayList.subList", "def l = new java.util.concurrent.CopyOnWriteArrayList().subList(0, 0); l.execute()"},
                {"List.of(...).subList", "def l = java.util.List.of(" + h + ").subList(0, 1); l.execute()"},
                {"StringBuffer", "def o = (Object) new StringBuffer(" + h + "); o.execute()"},
                {"StringBuilder", "def o = (Object) new StringBuilder(" + h + "); o.execute()"},
        };
    }

    private final String receiver;
    private final String script;

    public ScriptSandboxReceiversTest(String receiver, String script) {
        this.receiver = receiver;
        this.script = script;
    }

    private static Object evaluate(String script) {
        GroovyShell shell = ScriptSandboxConfiguration.createGroovyShell(new Binding());
        return shell.evaluate(script);
    }

    @Test
    public void executeIsBlockedOnThisReceiver() {
        try {
            evaluate(script);
            Assert.fail("the command ran on a " + receiver + ": " + script);
        } catch (SecurityException | org.codehaus.groovy.control.CompilationFailedException blocked) {
            // the runtime metaclass guard, or already the compile-time check
        } catch (Exception gotThrough) {
            Assert.fail("command execution got past the sandbox on a " + receiver + " for: " + script + " -> " + gotThrough);
        }
    }
}
