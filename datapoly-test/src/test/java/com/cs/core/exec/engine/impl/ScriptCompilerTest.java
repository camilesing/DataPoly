// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine.impl;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.dto.ScriptDiagnostic;
import com.cs.testing.HutoolSpringStub;
import com.cs.testing.ReflectionTestSupport;
import com.cs.testing.RestoreStatic;
import groovy.lang.Script;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;

import java.util.Collections;
import java.util.List;

/**
 * {@link ScriptCompiler} compiles under the sandbox and runs nothing: a legal script is accepted, a syntax error
 * carries the parser's position, a sandbox refusal is flagged and placed at the refused expression, and the
 * compile-time closure of an annotation transform never runs. The published text of a refusal
 * ({@code java.lang.SecurityException: Script sandbox rejected ...}) is what ScriptSandboxBypassTest and
 * ScriptSandboxConfigurationTest pin; here the refusal is read as a diagnostic.
 */
public class ScriptCompilerTest {

    private static final String REJECTION_PREFIX = "Script sandbox rejected ";

    @Rule
    public RestoreStatic sandboxFlag = new RestoreStatic(ScriptSandboxConfiguration.class, "sandboxEnabled");

    private static ScriptDiagnostic onlyDiagnostic(String script) {
        List<ScriptDiagnostic> diagnostics = ScriptCompiler.check(script);
        Assert.assertEquals("one diagnostic for: " + script, 1, diagnostics.size());
        return diagnostics.get(0);
    }

    /** The sandbox's own refusals: flagged, and naming what was refused in brackets. */
    private static void assertRefusal(ScriptDiagnostic diagnostic, String refused) {
        Assert.assertTrue("the sandbox flag, message was: " + diagnostic.getMessage(), diagnostic.isSandbox());
        Assert.assertTrue("the message names the refusal and what was refused: " + diagnostic.getMessage(),
                diagnostic.getMessage().startsWith(REJECTION_PREFIX) && diagnostic.getMessage().contains("[" + refused));
    }

    @Test
    public void aLegalScriptIsAccepted() {
        Assert.assertEquals(Collections.emptyList(),
                ScriptCompiler.check("def rows = db.selectAll('select 1')\nreturn rows.size()"));
        Assert.assertEquals(Collections.emptyList(), ScriptCompiler.check(""));
        Assert.assertEquals(Collections.emptyList(), ScriptCompiler.check(null));
    }

    @Test
    public void compileYieldsTheClassAndRunsNothing() throws Exception {
        Class<?> clazz = ScriptCompiler.compile(
                "throw new IllegalStateException('the script ran while it was being compiled')\nreturn 1");
        Assert.assertTrue("a script class: " + clazz, Script.class.isAssignableFrom(clazz));
    }

    @Test
    public void aSyntaxErrorCarriesTheParserPosition() {
        ScriptDiagnostic diagnostic = onlyDiagnostic("def a = 1\nreturn a b\n");
        Assert.assertFalse("a plain syntax error is not a sandbox refusal", diagnostic.isSandbox());
        Assert.assertEquals(2, diagnostic.getLine());
        Assert.assertTrue("the column of the unexpected token: " + diagnostic.getColumn(), diagnostic.getColumn() > 0);
        Assert.assertTrue("the message names the token: " + diagnostic.getMessage(), diagnostic.getMessage().contains("b"));
    }

    @Test
    public void aRefusalIsFlaggedAndPlacedAtTheRefusedExpression() {
        ScriptDiagnostic diagnostic = onlyDiagnostic("def a = 1\nreturn System.exit(0)\n");
        // the text is the resolved expression, System having become java.lang.System
        assertRefusal(diagnostic, "java.lang.System.exit(0)");
        Assert.assertEquals(2, diagnostic.getLine());
        Assert.assertEquals("the refused call starts after 'return '", 8, diagnostic.getColumn());
    }

    @Test
    public void aPropertyRefusalIsPlacedAtTheProperty() {
        ScriptDiagnostic diagnostic = onlyDiagnostic("def n = 1\nreturn 'x'.class\n");
        assertRefusal(diagnostic, "x.class");
        Assert.assertEquals(2, diagnostic.getLine());
        Assert.assertEquals(8, diagnostic.getColumn());
    }

    /** The import allowlist is {@code SecureASTCustomizer}'s own check: it names the import, and has no node to place it. */
    @Test
    public void anImportOutsideTheAllowlistIsFlaggedWithoutAPosition() {
        ScriptDiagnostic diagnostic = onlyDiagnostic("import java.io.File\nreturn 1");
        Assert.assertTrue("the sandbox flag, message was: " + diagnostic.getMessage(), diagnostic.isSandbox());
        Assert.assertTrue("the message names the import: " + diagnostic.getMessage(),
                diagnostic.getMessage().contains("java.io.File"));
        Assert.assertEquals(0, diagnostic.getLine());
    }

    @Test
    public void anAnnotationRefusalIsFlaggedAndPlacedAtTheAnnotatedDeclaration() {
        ScriptDiagnostic diagnostic = onlyDiagnostic(
                "@groovy.transform.ASTTest(value = { }) def x = 1; return 'compiled'");
        assertRefusal(diagnostic, "groovy.transform.ASTTest on");
        Assert.assertTrue("the message names the rule: " + diagnostic.getMessage(),
                diagnostic.getMessage().contains("annotation"));
        Assert.assertEquals(1, diagnostic.getLine());
        Assert.assertTrue("the column of the annotated declaration: " + diagnostic.getColumn(),
                diagnostic.getColumn() > 0);
    }

    /** The probe flips if the closure of {@code @ASTTest} runs while compiling: the refusal comes first. */
    @Test
    public void theCompileTimeClosureOfAnAnnotationTransformNeverRuns() {
        ScriptSandboxBypassTest.COMPILE_TIME_PROBE.set(false);
        String probe = ScriptSandboxBypassTest.class.getName() + ".COMPILE_TIME_PROBE.set(true)";
        assertRefusal(onlyDiagnostic("@groovy.transform.ASTTest(value = { " + probe + " }) def x = 1; return 'compiled'"),
                "groovy.transform.ASTTest on");
        Assert.assertFalse("a compile-time closure ran although its annotation was refused",
                ScriptSandboxBypassTest.COMPILE_TIME_PROBE.get());
    }

    // ----------------------------------------------------------- the length limit (F2)

    private static String scriptOfBytes(int bytes) {
        // "return '" + n a's + "'": valid Groovy at any n, so only the length can refuse it
        int letters = bytes - "return ''".length();
        StringBuilder text = new StringBuilder(bytes).append("return '");
        for (int i = 0; i < letters; i++) {
            text.append('a');
        }
        return text.append("'").toString();
    }

    @Test
    public void aScriptIsMeasuredInUtf8BytesAgainstTheLimit() {
        Assert.assertEquals(0L, ScriptCompiler.utf8Length(null));
        Assert.assertEquals(1L, ScriptCompiler.utf8Length("a"));
        Assert.assertEquals("a CJK character is three bytes", 3L, ScriptCompiler.utf8Length("\u4e2d"));
        Assert.assertEquals("an emoji four", 4L, ScriptCompiler.utf8Length("\ud83d\ude00"));
        Assert.assertFalse(ScriptCompiler.exceedsMaxLength("ab", 2));
        Assert.assertTrue(ScriptCompiler.exceedsMaxLength("abc", 2));
        Assert.assertTrue(ScriptCompiler.exceedsMaxLength("\u4e2d", 2));
        Assert.assertFalse("a limit of 0 is no limit", ScriptCompiler.exceedsMaxLength(scriptOfBytes(70000), 0));
        Assert.assertFalse("nor a negative one", ScriptCompiler.exceedsMaxLength("abc", -1));
    }

    /** The default is the width of DATAPOLY_API_CONTEXT.sql_text (MySQL text): a longer script could not be stored. */
    @Test
    public void theDefaultLimitIsTheColumnWidth() {
        Assert.assertEquals(65535L, ScriptCompiler.maxLength());
        Assert.assertEquals(ScriptCompiler.DEFAULT_MAX_LENGTH, ScriptCompiler.maxLength());
    }

    @Test
    public void aScriptOverTheLimitIsRefusedBeforeTheParserSeesIt() throws Exception {
        String atTheLimit = scriptOfBytes(65535);
        Assert.assertEquals(65535L, ScriptCompiler.utf8Length(atTheLimit));
        Assert.assertTrue("a script of exactly the limit compiles", ScriptCompiler.check(atTheLimit).isEmpty());
        Assert.assertTrue(Script.class.isAssignableFrom(ScriptCompiler.compile(atTheLimit)));

        String over = scriptOfBytes(65536);
        List<ScriptDiagnostic> diagnostics = ScriptCompiler.check(over);
        Assert.assertEquals(1, diagnostics.size());
        Assert.assertEquals("no position: the refusal is not of a line", 0, diagnostics.get(0).getLine());
        Assert.assertFalse("not the sandbox's doing", diagnostics.get(0).isSandbox());
        Assert.assertTrue("the message names the size and the limit: " + diagnostics.get(0).getMessage(),
                diagnostics.get(0).getMessage().contains("65536") && diagnostics.get(0).getMessage().contains("65535"));
        try {
            ScriptCompiler.compile(over);
            Assert.fail("a script over the limit must not be compiled");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            // localized through the MessageSource in a running service; the key itself without a container
            Assert.assertTrue(e.getMessage(), e.getMessage().startsWith(ScriptCompiler.TOO_LONG_KEY)
                    || e.getMessage().contains("65536"));
        }
    }

    /** A long script that is almost all comment: bytes without a string literal (Groovy caps a literal at 65,535) or a big method (the JVM caps code at 64 KiB). */
    private static String commentScriptOfBytes(int bytes) {
        StringBuilder text = new StringBuilder(bytes).append("return 1\n");
        while (text.length() < bytes) {
            text.append("// ");
            for (int i = 0; i < 76; i++) {
                text.append('c');
            }
            text.append('\n');
        }
        return text.toString();
    }

    @Test
    public void theLimitFollowsThePropertyAndFallsBackToTheColumnWidth() throws Exception {
        try (HutoolSpringStub.Registration ignored = HutoolSpringStub.install(HutoolSpringStub.environment(
                java.util.Collections.singletonMap("datapoly.executor.script.max-length", "10")))) {
            Assert.assertEquals(10L, ScriptCompiler.maxLength());
            Assert.assertEquals(1, ScriptCompiler.check("return '1234567890'").size());
            Assert.assertTrue(ScriptCompiler.check("return '1'").isEmpty());
        }
        try (HutoolSpringStub.Registration ignored = HutoolSpringStub.install(HutoolSpringStub.environment(
                java.util.Collections.singletonMap("datapoly.executor.script.max-length", "0")))) {
            Assert.assertEquals("0 switches the limit off", 0L, ScriptCompiler.maxLength());
            List<ScriptDiagnostic> diagnostics = ScriptCompiler.check(commentScriptOfBytes(70000));
            Assert.assertTrue("no limit, no diagnostic: " + diagnostics, diagnostics.isEmpty());
            // over the default limit but under none: it compiles
            Assert.assertTrue(Script.class.isAssignableFrom(ScriptCompiler.compile(commentScriptOfBytes(70000))));
        }
        try (HutoolSpringStub.Registration ignored = HutoolSpringStub.install(HutoolSpringStub.environment(
                java.util.Collections.singletonMap("datapoly.executor.script.max-length", "not a number")))) {
            Assert.assertEquals("a value that is not a number falls back to the column width", 65535L, ScriptCompiler.maxLength());
        }
    }

    @Test
    public void withTheSandboxOffAScriptTheSandboxRefusesCompiles() {
        ReflectionTestSupport.setStatic(ScriptSandboxConfiguration.class, "sandboxEnabled", Boolean.FALSE);
        Assert.assertEquals(Collections.emptyList(), ScriptCompiler.check("System.exit(0)"));
    }
}
