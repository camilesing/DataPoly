// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine.impl;

import com.cs.core.dto.ScriptDiagnostic;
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

    @Test
    public void withTheSandboxOffAScriptTheSandboxRefusesCompiles() {
        ReflectionTestSupport.setStatic(ScriptSandboxConfiguration.class, "sandboxEnabled", Boolean.FALSE);
        Assert.assertEquals(Collections.emptyList(), ScriptCompiler.check("System.exit(0)"));
    }
}
