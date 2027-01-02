// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine.impl;

import groovy.lang.Binding;
import groovy.lang.Script;
import org.codehaus.groovy.control.CompilationFailedException;
import org.codehaus.groovy.runtime.InvokerHelper;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * The debug compilation (B1): every statement of the script gets {@code __dp.step(line)} in front of it — the
 * body, methods, closures, the branches of every control statement, and a one-line branch wrapped into a block —
 * the classes live in their own cache under their own key prefix, the sandbox refuses in debug mode exactly
 * what it refuses in production, and a debug class needs the hook to run.
 */
public class DebugCompileTest {

    private final List<Integer> steps = new ArrayList<>();

    @After
    public void cleanUp() {
        
    }

    private Object run(String text) {
        return run(text, Collections.emptyMap());
    }

    private Object run(String text, java.util.Map<String, Object> params) {
        Binding binding = new Binding();
        params.forEach(binding::setProperty);
        binding.setProperty(DebugStepTransformation.HOOK_VARIABLE, (DebugHook) steps::add);
        Class<?> clazz = ScriptCompiler.compile(text, true);
        return InvokerHelper.createScript(clazz, binding).run();
    }

    @Test
    public void everyStatementIsPrecededByExactlyOneStepIncludingClosureBodies() {
        Object answer = run(String.join("\n",
                "def a = 1",                 // 1
                "def f = { x ->",            // 2
                "  def y = x * 2",           // 3
                "  return y",                // 4
                "}",                         // 5
                "if (a == 1) {",             // 6
                "  a = 2",                   // 7
                "} else {",                  // 8
                "  a = 3",                   // 9
                "}",                         // 10
                "for (i in [1, 2]) {",       // 11
                "  a += i",                  // 12
                "}",                         // 13
                "while (a < 10) {",          // 14
                "  a += 1",                  // 15
                "}",                         // 16
                "try {",                     // 17
                "  a = a / 0",               // 18
                "} catch (Exception e) {",   // 19
                "  a = 0",                   // 20
                "} finally {",               // 21
                "  a += 1",                  // 22
                "}",                         // 23
                "switch (a) {",              // 24
                "  case 1:",                 // 25
                "    a = 100",               // 26
                "    break",                 // 27
                "  default:",                // 28
                "    a = 200",               // 29
                "}",                         // 30
                "if (a > 0) a = 400",        // 31: a one-line branch, wrapped
                "return f(a)"));              // 32
        Assert.assertEquals(800, ((Number) answer).intValue());
        // the loop's own line is heard when the loop is entered, its body once per iteration; the catch
        // statement is not a statement of a block, its body is; a one-line branch is wrapped, so its step
        // sits at the branch's own line; the closure's lines are heard when it is called, not when declared.
        // Groovy places the first statement of a finally block and of a default clause at the keyword's line
        Assert.assertEquals("steps: " + steps, Arrays.asList(
                1, 2,
                6, 7,
                11, 12, 12,
                14, 15, 15, 15, 15, 15,
                17, 18, 20, 21,
                24, 26, 27,
                31, 31,
                32, 3, 4), steps);
    }

    @Test
    public void theHookIsHeardOncePerStatementAndMethodsOfTheScriptToo() {
        Object answer = run(String.join("\n",
                "def helper(n) {",     // 1
                "  def m = n + 1",     // 2
                "  return m",          // 3
                "}",
                "class Helper {",
                "  def twice(n) {",
                "    return n * 2",    // 7
                "  }",
                "}",
                "return helper(new Helper().twice(1))"));  // 10
        Assert.assertEquals("twice(1) is 2, helper(2) is 3", 3, ((Number) answer).intValue());
        // the script's own method is instrumented and heard when called (its declaration is not a statement
        // of the body, so the trace enters it at the first line of its body); the class's method is not (no
        // binding there) and runs outside the trace
        Assert.assertEquals("steps: " + steps, Arrays.asList(10, 2, 3), steps);
    }

    @Test
    public void aDebugClassNeedsTheHookAndIsNeverServedFromTheProductionCache() throws Exception {
        String text = "return 'probe-debug-" + System.nanoTime() + "'";
        Class<?> again = ScriptClassCache.debug().compile(text);
        Assert.assertSame("the debug cache serves the same class for the same text", again, ScriptClassCache.debug().compile(text));
        Class<?> debug = ScriptCompiler.compile(text, true);
        Assert.assertNotSame("a direct compile is another loader; the cache is what the executor uses", debug, again);
        Class<?> production = ScriptClassCache.shared().compile(text);
        Assert.assertNotSame("another class, another loader", debug, production);
        long before = ScriptClassCache.shared().size();
        ScriptClassCache.debug().compile(text);
        Assert.assertEquals("the production cache did not grow", before, ScriptClassCache.shared().size());
        Assert.assertTrue("the debug cache is bounded, 32 by default", ScriptClassCache.debug().maximumSize() == 32L);
        // the production class runs without a hook; the debug class does not
        Assert.assertTrue(String.valueOf(InvokerHelper.createScript(production, new Binding()).run()).startsWith("probe-debug-"));
        try {
            InvokerHelper.createScript(debug, new Binding()).run();
            Assert.fail("a debug class without the hook must not run");
        } catch (RuntimeException expected) {
            // MissingPropertyException: no such property __dp
        }
    }

    @Test
    public void theSandboxRefusesInDebugModeWhatItRefusesInProduction() {
        for (String payload : new String[]{
                "return System.exit(0)",
                "return 'ls'.execute()",
                "return 'x'.class",
                "return '1+1'.evaluate()",
                "import java.io.File; return 1",
                "@ASTTest(println 'pwned') def x = 1\nreturn x"}) {
            try {
                ScriptCompiler.compile(payload, false);
                Assert.fail("production must refuse: " + payload);
            } catch (CompilationFailedException expected) {
                // the sandbox
            }
            try {
                ScriptCompiler.compile(payload, true);
                Assert.fail("debug must refuse too: " + payload);
            } catch (CompilationFailedException expected) {
                // the sandbox, same rule
            }
        }
        Assert.assertTrue("nothing ran: the hook heard no step", steps.isEmpty());
    }

    @Test
    public void aScriptMayNameTheHookVariableItself() {
        // a script that writes __dp itself compiles (the variable is a binding variable like any other) and
        // runs when the hook is bound: the step calls of its own statements are still injected
        Object answer = run("def seen = __dp.step(99)\nreturn seen");
        Assert.assertNull("the hook answers nothing", answer);
        Assert.assertEquals(Arrays.asList(1, 99, 2), steps);
    }
}
