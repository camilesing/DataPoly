// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine.impl;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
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
import java.nio.charset.StandardCharsets;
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
 *
 * <p>A script is refused before the parser sees it when it is longer than {@code datapoly.executor.script.max-length}
 * UTF-8 bytes (F2): the default is the width of {@code DATAPOLY_API_CONTEXT.sql_text} (MySQL {@code text},
 * 65,535 bytes — a longer script could not be stored anyway), and parsing megabytes of text on every save, debug
 * and call is the compile-time denial of service the limit rules out. {@link #check} answers the limit as one
 * diagnostic; {@link #compile} throws the argument error the save path turns into its refusal.
 */
public final class ScriptCompiler {

    /** What a refusal of the sandbox looks like in the compiler's message: the marker the sandbox tests read. */
    static final String SANDBOX_REJECTION_MARKER = "java.lang.SecurityException";

    /** {@code datapoly.executor.script.max-length}: the most UTF-8 bytes a script may have (0: no limit). */
    static final String KEY_MAX_LENGTH = "datapoly.executor.script.max-length";
    /** The i18n key of the refusal, three bundles. */
    static final String TOO_LONG_KEY = "api.script.too.long";
    /** The width of the column the script is stored in: MySQL {@code text} is 65,535 bytes. */
    static final long DEFAULT_MAX_LENGTH = 65_535L;

    private static final String SCRIPT_FILE_NAME = "Script.groovy";

    private ScriptCompiler() {
        throw new IllegalStateException("Utility class");
    }

    /** The limit in force: the property, the column width when it is blank or not a number; 0 means no limit. */
    static long maxLength() {
        String value = ScriptSandboxConfiguration.getProperty(KEY_MAX_LENGTH, String.valueOf(DEFAULT_MAX_LENGTH));
        try {
            return Math.max(0L, Long.parseLong(value.trim()));
        } catch (NumberFormatException e) {
            return DEFAULT_MAX_LENGTH;
        }
    }

    /** The length of the script in UTF-8 bytes (0 for null). */
    static long utf8Length(String script) {
        return null == script ? 0L : script.getBytes(StandardCharsets.UTF_8).length;
    }

    /** Whether the script is over the limit; a limit of 0 or below is no limit. */
    static boolean exceedsMaxLength(String script, long maxLength) {
        return maxLength > 0 && utf8Length(script) > maxLength;
    }

    /**
     * The length rule at the one entry every compilation goes through: a script over the limit is an argument
     * error naming its size and the limit — before the parser, the sandbox or the cache see a byte of it.
     */
    static void checkLength(String script) {
        long maxLength = maxLength();
        if (exceedsMaxLength(script, maxLength)) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, TOO_LONG_KEY,
                    utf8Length(script), maxLength);
        }
    }

    /**
     * Compiles the script into a class of its own loader; nothing runs. The loader is left open on the way out
     * (closing it takes the class out of Groovy's registry): a caller that keeps the class keeps the loader.
     */
    public static Class<?> compile(String script) throws CompilationFailedException {
        return compile(script, false);
    }

    /**
     * Same, or the debug compilation ({@code debug = true}): every statement gets {@code __dp.step(line)} in
     * front of it, so the class needs a {@link DebugHook} bound under {@code __dp} to run — the executor binds
     * one for a debug session, and the debug classes live in their own cache. The production compilation is
     * untouched by this path.
     */
    public static Class<?> compile(String script, boolean debug) throws CompilationFailedException {
        checkLength(script);
        return ScriptSandboxConfiguration.createGroovyClassLoader(debug).parseClass(script, SCRIPT_FILE_NAME);
    }

    /** Compiles the script and reports what is wrong with it: empty when it compiles (null and blank included). */
    public static List<ScriptDiagnostic> check(String script) {
        if (null == script) {
            return Collections.emptyList();
        }
        long maxLength = maxLength();
        if (exceedsMaxLength(script, maxLength)) {
            return Collections.singletonList(diagnostic(0, 0, tooLongMessage(utf8Length(script), maxLength), false));
        }
        try {
            compile(script);
            return Collections.emptyList();
        } catch (CompilationFailedException failure) {
            return diagnostics(failure);
        }
    }

    /** Every error of the failed compilation as a diagnostic, in the compiler's order (public: the script function registry reads a broken body's line). */
    public static List<ScriptDiagnostic> diagnostics(CompilationFailedException failure) {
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

    /**
     * The same text the argument error carries, for the diagnostic of {@link #check}: localized when a MessageSource
     * is reachable; without one the lookup answers the key itself, and the numbers are the point of the message.
     */
    static String tooLongMessage(long bytes, long maxLength) {
        String message = com.cs.common.util.I18nUtils.getMessage("api.script.too.long", bytes, maxLength);
        return TOO_LONG_KEY.equals(message)
                ? "The script is " + bytes + " UTF-8 bytes, over the limit of " + maxLength : message;
    }

    private static ScriptDiagnostic diagnostic(int line, int column, String message, boolean sandbox) {
        return ScriptDiagnostic.builder().line(line).column(column).message(message).sandbox(sandbox).build();
    }
}
