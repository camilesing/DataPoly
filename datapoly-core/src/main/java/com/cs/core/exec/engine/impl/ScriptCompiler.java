// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine.impl;

import com.cs.core.dto.ScriptDiagnostic;
import groovy.lang.GroovyClassLoader;
import org.codehaus.groovy.control.CompilationFailedException;
import org.codehaus.groovy.control.ErrorCollector;
import org.codehaus.groovy.control.Janitor;
import org.codehaus.groovy.control.MultipleCompilationErrorsException;
import org.codehaus.groovy.control.messages.ExceptionMessage;
import org.codehaus.groovy.control.messages.LocatedMessage;
import org.codehaus.groovy.control.messages.Message;
import org.codehaus.groovy.control.messages.SimpleMessage;
import org.codehaus.groovy.control.messages.SyntaxErrorMessage;
import org.codehaus.groovy.syntax.CSTNode;
import org.codehaus.groovy.syntax.SyntaxException;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Compiles a script without running it, under the configuration and the parent loader that
 * {@link ScriptSandboxConfiguration} builds the executing shells on: what this accepts compiles at run time too, and
 * every compile-time sandbox refusal surfaces here first, as a {@link ScriptDiagnostic} with the position of the
 * refused node. A syntax error comes from the parser with its line and column; a sandbox refusal reaches the
 * compiler's error collector as the {@link SecurityException} the check threw, which carries no position, so the
 * position rides on the exception instead ({@link ScriptSandboxConfiguration.SandboxRejection}). Nothing is
 * executed: a script whose body only throws compiles.
 */
public final class ScriptCompiler {

    /** What a refusal of the sandbox looks like in the compiler's message: the marker the sandbox tests read. */
    static final String SANDBOX_REJECTION_MARKER = "java.lang.SecurityException";

    private static final String SCRIPT_FILE_NAME = "Script.groovy";

    private ScriptCompiler() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Compiles the script into a class of its own loader; nothing runs. The loader is left open on the way out
     * (closing it takes the class out of Groovy's registry): a caller that keeps the class keeps the loader.
     */
    public static Class<?> compile(String script) throws CompilationFailedException {
        return ScriptSandboxConfiguration.createGroovyClassLoader().parseClass(script, SCRIPT_FILE_NAME);
    }

    /** Compiles the script and reports what is wrong with it: empty when it compiles (null and blank included). */
    public static List<ScriptDiagnostic> check(String script) {
        if (null == script) {
            return Collections.emptyList();
        }
        try {
            compile(script);
            return Collections.emptyList();
        } catch (CompilationFailedException failure) {
            return diagnostics(failure);
        }
    }

    /** Every error of the failed compilation as a diagnostic, in the compiler's order. */
    static List<ScriptDiagnostic> diagnostics(CompilationFailedException failure) {
        if (!(failure instanceof MultipleCompilationErrorsException)) {
            return Collections.singletonList(diagnostic(0, 0, String.valueOf(failure.getMessage()), false));
        }
        ErrorCollector collector = ((MultipleCompilationErrorsException) failure).getErrorCollector();
        List<ScriptDiagnostic> diagnostics = new ArrayList<>(collector.getErrorCount());
        for (int i = 0; i < collector.getErrorCount(); i++) {
            diagnostics.add(diagnostic(collector.getError(i)));
        }
        return diagnostics;
    }

    private static ScriptDiagnostic diagnostic(Message message) {
        if (message instanceof SyntaxErrorMessage) {
            SyntaxException cause = ((SyntaxErrorMessage) message).getCause();
            String text = String.valueOf(cause.getOriginalMessage());
            return diagnostic(cause.getLine(), cause.getStartColumn(), text, text.contains(SANDBOX_REJECTION_MARKER));
        }
        if (message instanceof ExceptionMessage) {
            // what the sandbox's checks threw: a refusal is a SecurityException, its position rides on a SandboxRejection
            Exception cause = ((ExceptionMessage) message).getCause();
            boolean sandbox = cause instanceof SecurityException
                    || String.valueOf(cause.getMessage()).contains(SANDBOX_REJECTION_MARKER);
            int line = 0;
            int column = 0;
            if (cause instanceof ScriptSandboxConfiguration.SandboxRejection) {
                ScriptSandboxConfiguration.SandboxRejection rejection =
                        (ScriptSandboxConfiguration.SandboxRejection) cause;
                line = rejection.line();
                column = rejection.column();
            }
            return diagnostic(line, column, String.valueOf(cause.getMessage()), sandbox);
        }
        if (message instanceof LocatedMessage) {
            CSTNode where = ((LocatedMessage) message).getContext();
            return diagnostic(null == where ? 0 : where.getStartLine(), null == where ? 0 : where.getStartColumn(),
                    String.valueOf(((LocatedMessage) message).getMessage()), false);
        }
        if (message instanceof SimpleMessage) {
            return diagnostic(0, 0, String.valueOf(((SimpleMessage) message).getMessage()), false);
        }
        return diagnostic(0, 0, render(message), false);
    }

    /** A message kind this does not know, as its own rendering: the only text there is. */
    private static String render(Message message) {
        StringWriter text = new StringWriter();
        Janitor janitor = new Janitor();
        try {
            message.write(new PrintWriter(text), janitor);
        } finally {
            janitor.cleanup();
        }
        return text.toString().trim();
    }

    private static ScriptDiagnostic diagnostic(int line, int column, String message, boolean sandbox) {
        return ScriptDiagnostic.builder().line(line).column(column).message(message).sandbox(sandbox).build();
    }
}
