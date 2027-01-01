// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine.impl;

import com.cs.testing.HutoolSpringStub;
import com.cs.testing.HutoolSpringStub.Registration;
import groovy.lang.*;
import org.codehaus.groovy.control.CompilationFailedException;
import org.codehaus.groovy.control.CompilerConfiguration;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

import static com.cs.testing.ReflectionTestSupport.setStatic;
import static com.cs.testing.ReflectionTestSupport.staticValue;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.Callable;

/**
 * Script sandbox and timeout test (S1): blacklisted capabilities are rejected at compile time, normal scripts still work,
 * and infinite-loop scripts can be interrupted by the thread (prerequisite for Future.cancel(true) to work).
 */
public class ScriptSandboxConfigurationTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    /** Written into the probe file and read back by the unsandboxed shell, proving the file probes really do IO. */
    private static final String PROBE_FILE_CONTENT = "dp-sandbox-file-probe";

    /**
     * Every compile-time check of SecureASTCustomizer throws a SecurityException, but Groovy surfaces it as a
     * MultipleCompilationErrorsException that carries it in the error text only (getCause() is empty). A plain compile
     * error (syntax, unknown variable) is the same exception type without this marker.
     */
    private static final String COMPILE_TIME_REJECTION_MARKER = "java.lang.SecurityException";

    private Object evaluate(String script) {
        GroovyShell shell = ScriptSandboxConfiguration.createGroovyShell(new Binding());
        return shell.evaluate(script);
    }

    /**
     * Accepts only what the sandbox itself produces: the compile-time checks ({@link CompilationFailedException}
     * carrying the marker) or the runtime metaclass guards (a direct {@link SecurityException}). Any other failure
     * means the probe broke on its own and says nothing about the sandbox.
     */
    private void assertRejected(String script) {
        try {
            evaluate(script);
            Assert.fail("Script should have been rejected by sandbox: " + script);
        } catch (CompilationFailedException expected) {
            Assert.assertTrue("compile failure, but not a sandbox rejection, for: " + script + " -> " + expected.getMessage(),
                    String.valueOf(expected.getMessage()).contains(COMPILE_TIME_REJECTION_MARKER));
        } catch (SecurityException expected) {
            // the runtime metaclass guard (command execution / reflection backstop)
        } catch (Exception notFromTheSandbox) {
            Assert.fail("Script failed for another reason than the sandbox for: " + script + " -> " + notFromTheSandbox);
        }
    }

    /**
     * Evaluates the probe with a shell that has no sandbox and fails the test when the probe cannot run there.
     * A rejection only proves something for a probe that would otherwise have run: a script that fails on its own
     * (private constructor, missing provider, ...) stays "rejected" even after its blacklist entry is deleted.
     */
    private Object evaluateWithoutSandbox(String script) {
        try {
            return new GroovyShell().evaluate(script);
        } catch (Throwable probeIsBroken) {
            Assert.fail("probe cannot run without the sandbox, so its rejection would prove nothing: " + script
                    + " -> " + probeIsBroken);
            return null;
        }
    }

    private void assertRejectedThoughEvaluatesTo(Object expectedWithoutSandbox, String script) {
        Assert.assertEquals("probe result without the sandbox for: " + script,
                expectedWithoutSandbox, evaluateWithoutSandbox(script));
        assertRejected(script);
    }

    private void assertRejectedThoughReturns(Class<?> expectedType, String script) {
        Object plain = evaluateWithoutSandbox(script);
        Assert.assertTrue("probe must return a " + expectedType.getSimpleName() + " without the sandbox for: " + script
                + " but returned " + plain, expectedType.isInstance(plain));
        assertRejected(script);
    }

    private static String groovyLiteral(String value) {
        return "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }

    /** A file that exists for the duration of the test, as a Groovy string literal. */
    private String existingProbeFile() throws IOException {
        File probe = temporaryFolder.newFile("sandbox-probe.txt");
        Files.write(probe.toPath(), PROBE_FILE_CONTENT.getBytes(StandardCharsets.UTF_8));
        return groovyLiteral(probe.getAbsolutePath());
    }

    @Test
    public void sandboxBlocksSystemExit() {
        assertRejected("System.exit(0)");
    }

    @Test
    public void sandboxBlocksRuntimeExec() {
        assertRejected("Runtime.getRuntime().exec('ls')");
    }

    @Test
    public void sandboxBlocksStringExecuteCommand() {
        assertRejected("'ls -la'.execute()");
        assertRejected("['sh','-c','ls'].execute()");
        // The compile-time receiver type of an untyped (def) variable holding a collection is Object; the runtime metaclass guard intercepts it
        assertRejected("def l = ['sh','-c','ls']; l.execute()");
        assertRejected("def l = new ArrayList(); l.add('ls'); l.execute()");
    }

    @Test
    public void sandboxBlocksReflection() {
        assertRejectedThoughEvaluatesTo(java.lang.Runtime.class, "Class.forName('java.lang.Runtime')");
        assertRejectedThoughEvaluatesTo(null, "import java.lang.reflect.Method; Method m = null");
    }

    @Test
    public void sandboxBlocksDynamicMethodNames() {
        // GString 动态方法名无法静态检查 —— fail-closed 拒绝，不允许绕过方法名黑名单
        // not run without the sandbox: it would launch a real command
        assertRejected("def n = 'execute'; 'ls'.\"$n\"()");
        assertRejectedThoughEvaluatesTo(java.lang.Runtime.class, "def n = 'forName'; Class.\"$n\"('java.lang.Runtime')");
    }

    /**
     * JNDI is a classic remote-class-loading entry. A lookup needs a reachable directory service, so the probes stop
     * at obtaining the contexts: a plain shell constructs both (the JDK initializes them lazily) and the sandbox must
     * refuse the blacklisted types.
     *
     * <p>Constructing a type of a star-import-blacklisted package (javax.naming) is refused twice, by the type name and
     * by the package, so the bare class reference is the probe that pins the type-name entry on its own.
     */
    @Test
    public void sandboxBlocksJndiEntryPoints() {
        assertRejectedThoughEvaluatesTo("javax.naming.InitialContext",
                "def c = javax.naming.InitialContext; return c.name");
        assertRejectedThoughReturns(javax.naming.Context.class, "new javax.naming.InitialContext()");
        assertRejectedThoughEvaluatesTo(null, "import javax.naming.Context; Context c = null");
        assertRejectedThoughReturns(javax.naming.directory.DirContext.class,
                "new javax.naming.directory.InitialDirContext()");
    }

    @Test
    public void sandboxBlocksReflectionThroughUntypedReceiver() {
        // def 变量编译期类型为 Object，绕过 receiversBlackList：方法名黑名单在编译期拦截
        assertRejected("def c = 'x'.class; c.newInstance()");
        assertRejected("def c = 'x'.class; c.getMethod('toString')");
        // 名单外方法在运行期由 java.lang.Class 元类守卫拦截
        assertRejected("def c = 'x'.class; c.getDeclaredMethods()");
        assertRejected("def c = 'x'.class; c.getResource('/')");
    }

    @Test
    public void sandboxBlocksFileAccess() throws Exception {
        String path = existingProbeFile();
        String viaIoFile = "new java.io.File(" + path + ").text";
        String viaNioFiles = "java.nio.file.Files.readString(java.nio.file.Path.of(" + path + "))";
        // both probes really read the file when the sandbox is off
        assertRejectedThoughEvaluatesTo(PROBE_FILE_CONTENT, viaIoFile);
        assertRejectedThoughEvaluatesTo(PROBE_FILE_CONTENT, viaNioFiles);
        // a call on a java.io / java.nio.file type is also refused by the star-import blacklist, so the bare class
        // references are the probes that pin these type-name entries on their own
        assertRejectedThoughEvaluatesTo("java.io.File", "def c = java.io.File; return c.name");
        assertRejectedThoughEvaluatesTo("java.nio.file.Files", "def c = java.nio.file.Files; return c.name");
    }

    @Test
    public void sandboxBlocksGroovyEval() {
        assertRejectedThoughEvaluatesTo(2, "Eval.me('1+1')");
        assertRejectedThoughEvaluatesTo(2, "new GroovyShell().evaluate('1+1')");
        // not run without the sandbox: it would terminate the test JVM
        assertRejected("new GroovyShell().evaluate('System.exit(0)')");
    }

    @Test
    public void sandboxBlocksMethodPointer() {
        assertRejectedThoughReturns(Integer.class, "def m = this.&hashCode; m()");
    }

    @Test
    public void sandboxBlocksThreadCreation() {
        assertRejectedThoughEvaluatesTo(null, "new Thread({}).start()");
        assertRejectedThoughEvaluatesTo(null, "Thread.sleep(100)");
    }

    @Test
    public void sandboxAllowsCommonScripts() {
        Assert.assertEquals("ABC", evaluate("'abc'.toUpperCase()"));
        Assert.assertEquals(3, evaluate("def list=[3,1,2]; return list.size()"));
        Assert.assertEquals("3", evaluate("def sum=0; [1,2].each{ sum += it }; return sum.toString()"));
        Object formatted = evaluate(
                "def df = new java.text.SimpleDateFormat('yyyy-MM-dd'); return df.format(new java.util.Date()) != null");
        Assert.assertEquals(Boolean.TRUE, formatted);
        Assert.assertEquals("5", evaluate("def m=new java.util.HashMap(); m.put('k',5); return m.get('k').toString()"));
    }

    @Test
    public void timeoutDefaultsApplied() {
        Assert.assertTrue(ScriptSandboxConfiguration.isSandboxEnabled());
        Assert.assertEquals(60L, ScriptSandboxConfiguration.getScriptTimeoutSeconds());
    }

    /**
     * Infinite-loop scripts respond to thread interruption: verifies the ThreadInterrupt compilation customizer + Future.cancel(true) interruption chain.
     */
    @Test
    public void infiniteLoopScriptIsInterruptible() throws Exception {
        GroovyShell shell = ScriptSandboxConfiguration.createGroovyShell(new Binding());
        CountDownLatch started = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean running = new java.util.concurrent.atomic.AtomicBoolean();
        shell.setVariable("running", running);
        AtomicReference<Throwable> interruptedBy = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                started.countDown();
                // the script announces that it is inside the loop: a script that failed to compile would
                // throw before, and the test could not tell that from an interrupted loop
                shell.evaluate("running.set(true)\nwhile(true) { }\n");
                failure.set(new AssertionError("infinite loop finished unexpectedly"));
            } catch (Throwable t) {
                interruptedBy.set(t);
            }
        });
        worker.setDaemon(true);
        worker.start();
        Assert.assertTrue(started.await(5, TimeUnit.SECONDS));
        // interrupt only once the script is inside its loop: sent right after the start signal it landed
        // during compilation, the loop never ran, and the test passed all the same
        long loopDeadline = System.currentTimeMillis() + 5000L;
        while (!running.get() && System.currentTimeMillis() < loopDeadline) {
            Thread.sleep(10L);
        }
        Assert.assertTrue("the script must be inside its loop before the interrupt lands", running.get());
        worker.interrupt();
        worker.join(5000);
        Assert.assertFalse("worker should terminate after interrupt", worker.isAlive());
        Assert.assertTrue("the loop was running when the interrupt landed", running.get());
        Assert.assertNotNull("the interrupt surfaced as an exception", interruptedBy.get());
        Assert.assertFalse("not a compile error: " + interruptedBy.get(),
                interruptedBy.get() instanceof org.codehaus.groovy.control.CompilationFailedException);
        Assert.assertNull("infinite loop should not finish normally", failure.get());
    }

    // ------------------------------------------------------------------ cache/DCL branches

    private static Object readStatic(String fieldName) {
        return staticValue(ScriptSandboxConfiguration.class, fieldName);
    }

    private static void writeStatic(String fieldName, Object value) {
        setStatic(ScriptSandboxConfiguration.class, fieldName, value);
    }

    /**
     * Drives the second (inside-lock) null check of the double-checked caches: the worker
     * passes the outer check while the monitor is held by this thread, the cached value is
     * installed from outside while the worker still waits on the monitor, so the worker
     * must take the already-cached value instead of recomputing.
     */
    private static void assertSecondLockCheckSeesTheCachedValue(
            String fieldName, Object clearedValue, Object cachedValue, Callable<Object> reader)
            throws Exception {
        Object original = readStatic(fieldName);
        writeStatic(fieldName, clearedValue);
        try {
            AtomicReference<Object> observed = new AtomicReference<>();
            AtomicReference<Throwable> workerFailure = new AtomicReference<>();
            Thread worker = new Thread(() -> {
                try {
                    observed.set(reader.call());
                } catch (Throwable t) {
                    workerFailure.set(t);
                }
            }, "dcl-worker");
            // hold the class monitor so the worker blocks after passing the outer null check
            synchronized (ScriptSandboxConfiguration.class) {
                worker.start();
                long deadline = System.currentTimeMillis() + 5000L;
                while (worker.getState() != Thread.State.BLOCKED
                        && System.currentTimeMillis() < deadline) {
                    Thread.sleep(10L);
                }
                Assert.assertEquals("worker must be parked on the class monitor",
                        Thread.State.BLOCKED, worker.getState());
                writeStatic(fieldName, cachedValue);
            }
            worker.join(5000L);
            Assert.assertNull("worker must not fail: " + workerFailure.get(), workerFailure.get());
            Assert.assertEquals("the pre-cached value must be reused", cachedValue, observed.get());
        } finally {
            writeStatic(fieldName, original);
        }
    }

    @Test
    public void enabledFlagSecondLockCheckReusesTheCachedValue() throws Exception {
        assertSecondLockCheckSeesTheCachedValue("sandboxEnabled", null, Boolean.FALSE,
                (Callable<Object>) ScriptSandboxConfiguration::isSandboxEnabled);
    }

    @Test
    public void timeoutSecondLockCheckReusesTheCachedValue() throws Exception {
        assertSecondLockCheckSeesTheCachedValue("timeoutSeconds", null, 17L,
                (Callable<Object>) ScriptSandboxConfiguration::getScriptTimeoutSeconds);
    }

    /**
     * The guard installation takes the same double-checked path: a caller that passed the outer check
     * with the flag still unset, and waited on the monitor while it was set, completes without failing.
     * Whether it re-ran the guard scripts is not observable from outside the class, so it is not claimed.
     */
    @Test
    public void runtimeGuardSecondLockCheckCompletesWithTheFlagSetMeanwhile() throws Exception {
        Method install = ScriptSandboxConfiguration.class.getDeclaredMethod("installRuntimeGuards");
        install.setAccessible(true);
        // original flag state is restored by the helper
        assertSecondLockCheckSeesTheCachedValue("runtimeCommandGuardInstalled",
                Boolean.FALSE, Boolean.TRUE,
                (Callable<Object>) () -> {
                    install.invoke(null);
                    return Boolean.TRUE;
                });
    }

    // ------------------------------------------------------------------ shared compiler configuration

    @Test
    public void compilerConfigurationIsBuiltOnceAndShared() {
        Assert.assertSame("every shell compiles on the one configuration built at first use",
                ScriptSandboxConfiguration.compilerConfiguration(), ScriptSandboxConfiguration.compilerConfiguration());
    }

    @Test
    public void compilerConfigurationSecondLockCheckReusesTheCachedValue() throws Exception {
        assertSecondLockCheckSeesTheCachedValue("compilerConfiguration", null, new CompilerConfiguration(),
                (Callable<Object>) ScriptSandboxConfiguration::compilerConfiguration);
    }

    @Test
    public void createGroovyShellWithoutSandboxBuildsAPlainShell() throws Exception {
        Object original = readStatic("sandboxEnabled");
        writeStatic("sandboxEnabled", Boolean.FALSE);
        try {
            GroovyShell plain = ScriptSandboxConfiguration.createGroovyShell(new Binding());
            // a blacklisted reference compiles fine when the sandbox is switched off
            Assert.assertNotNull(plain.parse("System.exit(0)"));
            Assert.assertEquals(Integer.valueOf(3), (Integer) plain.evaluate("1+2"));
        } finally {
            writeStatic("sandboxEnabled", original);
        }
    }

    @Test
    public void blankPropertyValuesFallBackToTheDefaults() throws Exception {
        // blank: must be treated as unset
        Map<String, String> properties = new HashMap<>();
        properties.put("datapoly.executor.script.sandbox-enabled", "   ");
        properties.put("datapoly.executor.script.timeout-seconds", "   ");
        Object previousEnabled = readStatic("sandboxEnabled");
        Object previousTimeout = readStatic("timeoutSeconds");
        // the lookups are cached after their first read: with a value already cached the property is never
        // consulted, and the blank-fallback branch stayed untested whenever an earlier test ran first
        writeStatic("sandboxEnabled", null);
        writeStatic("timeoutSeconds", null);
        try (Registration ignored = HutoolSpringStub.install(HutoolSpringStub.environment(properties))) {
            Assert.assertTrue("blank value must fall back to the enabled default",
                    ScriptSandboxConfiguration.isSandboxEnabled());
            Assert.assertEquals("blank value must fall back to the timeout default",
                    60L, ScriptSandboxConfiguration.getScriptTimeoutSeconds());
        } finally {
            writeStatic("sandboxEnabled", previousEnabled);
            writeStatic("timeoutSeconds", previousTimeout);
        }
    }

    // ------------------------------------------------------------------ ClassExpression checker branch

    @Test
    public void propertyValuesAreCachedAfterTheFirstLookup() throws Exception {
        // the outer null check of the double-checked lock: a second call must reuse the cache. Reading the
        // same value twice proved nothing (it holds without a cache too); a changed environment does: the
        // cached value survives it.
        Object first = ScriptSandboxConfiguration.isSandboxEnabled();
        long timeout = ScriptSandboxConfiguration.getScriptTimeoutSeconds();
        Map<String, String> changed = new HashMap<>();
        changed.put("datapoly.executor.script.sandbox-enabled", "false");
        changed.put("datapoly.executor.script.timeout-seconds", "1");
        try (Registration ignored = HutoolSpringStub.install(HutoolSpringStub.environment(changed))) {
            Assert.assertEquals("the enabled flag is cached", first, ScriptSandboxConfiguration.isSandboxEnabled());
            Assert.assertEquals("the timeout is cached", timeout, ScriptSandboxConfiguration.getScriptTimeoutSeconds());
        }
    }

    @Test
    public void configuredPropertyValuesAreUsedWhenPresent() throws Exception {
        Map<String, String> properties = new HashMap<>();
        properties.put("datapoly.executor.script.sandbox-enabled", "true");
        properties.put("datapoly.executor.script.timeout-seconds", "33");
        Object previousEnabled = readStatic("sandboxEnabled");
        Object previousTimeout = readStatic("timeoutSeconds");
        // the lookups are cached after their first read: with a value already cached the property is never
        // consulted, and the blank-fallback branch stayed untested whenever an earlier test ran first
        writeStatic("sandboxEnabled", null);
        writeStatic("timeoutSeconds", null);
        try (Registration ignored = HutoolSpringStub.install(HutoolSpringStub.environment(properties))) {
            writeStatic("sandboxEnabled", null);
            writeStatic("timeoutSeconds", null);
            Assert.assertTrue("a configured value must win over the default",
                    ScriptSandboxConfiguration.isSandboxEnabled());
            Assert.assertEquals("a configured timeout must win over the default",
                    33L, ScriptSandboxConfiguration.getScriptTimeoutSeconds());
        } finally {
            writeStatic("sandboxEnabled", previousEnabled);
            writeStatic("timeoutSeconds", previousTimeout);
        }
    }

    @Test
    public void classLiteralOfAnAllowedTypePassesTheChecker() {
        // a bare class reference is visited as a ClassExpression: allowed types return true
        Assert.assertEquals(Integer.valueOf(3),
                evaluate("def c = java.math.BigDecimal; return c.valueOf(3).intValue()"));
    }

    @Test
    public void classLiteralOfABlacklistedTypeIsRejected() {
        assertRejectedThoughEvaluatesTo("java.lang.System", "def c = java.lang.System; return c.name");
        assertRejectedThoughEvaluatesTo("java.lang.Runtime", "def c = java.lang.Runtime; return c.name");
    }

}
