// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine.impl;

import cn.hutool.extra.spring.SpringUtil;
import com.cs.common.consts.Constants;
import com.cs.common.enums.*;
import com.cs.common.exception.*;
import com.cs.common.service.DisplayRecord;
import com.cs.common.service.VarModuleInterface;
import com.cs.core.dto.ErrorRecord;
import com.cs.core.dto.ScriptDiagnostic;
import com.cs.core.dto.ScriptEditorCompletion;
import com.cs.core.exec.annotation.Module;
import com.cs.core.exec.engine.AbstractExecutorEngine;
import com.cs.core.exec.logger.DebugExecuteLogger;
import com.cs.core.exec.module.*;
import com.cs.persistence.entity.ApiContextEntity;
import com.zaxxer.hikari.HikariDataSource;
import groovy.lang.*;
import lombok.extern.slf4j.Slf4j;
import org.codehaus.groovy.control.CompilationFailedException;
import org.codehaus.groovy.runtime.InvokerHelper;
import org.slf4j.MDC;
import org.springframework.core.env.Environment;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

@Slf4j
public class ScriptExecutorService extends AbstractExecutorEngine {

    private static final String KEY_POOL_CORE_SIZE = "datapoly.executor.script.pool-core-size";
    private static final String KEY_POOL_MAX_SIZE = "datapoly.executor.script.pool-max-size";
    private static final String KEY_QUEUE_CAPACITY = "datapoly.executor.script.queue-capacity";

    public static List<ScriptEditorCompletion> syntax = new ArrayList<>();
    public static List<Class> modules = Arrays.asList(
            EnvVarModule.class,
            HttpModule.class,
            LogVarModule.class,
            DbVarModule.class,
            TxVarModule.class,
            DsVarModule.class,
            ReqVarModule.class,
            CacheVarModule.class,
            JsonVarModule.class,
            XmlVarModule.class,
            YamlVarModule.class,
            RespVarModule.class,
            FnVarModule.class);

    static {
        syntax.add(
                ScriptEditorCompletion.builder()
                        .meta("foreach")
                        .caption("foreach")
                        .value("for(item in collection){\n\t\n}")
                        .build());
        syntax.add(
                ScriptEditorCompletion.builder()
                        .meta("for")
                        .caption("fori")
                        .value("for(i=0;i< ;i++){\n\t\n}")
                        .build());
        syntax.add(
                ScriptEditorCompletion.builder()
                        .meta("for")
                        .caption("for")
                        .value("for( ){\n\t\n}")
                        .build());
        syntax.add(
                ScriptEditorCompletion.builder()
                        .meta("if")
                        .caption("if")
                        .value("if( ){\n\n}")
                        .build());
        syntax.add(
                ScriptEditorCompletion.builder()
                        .meta("if")
                        .caption("ifelse")
                        .value("if( ){\n\t\n}else{\n\t\n}")
                        .build());
        syntax.add(
                ScriptEditorCompletion.builder()
                        .meta("import")
                        .caption("import")
                        .value("import ")
                        .build());
        syntax.add(
                ScriptEditorCompletion.builder()
                        .meta("continue")
                        .caption("continue")
                        .value("continue;")
                        .build());
        syntax.add(
                ScriptEditorCompletion.builder()
                        .meta("break")
                        .caption("break")
                        .value("break;")
                        .build());
    }

    /** Flipped by the one warning an executor logs the first time a script runs with the sandbox off. */
    private static volatile boolean sandboxOffWarned;

    static void warnWhenTheSandboxIsOff() {
        if (!ScriptSandboxConfiguration.isSandboxEnabled() && !sandboxOffWarned) {
            synchronized (ScriptExecutorService.class) {
                if (sandboxOffWarned) {
                    return;
                }
                sandboxOffWarned = true;
            }
            log.warn("Script sandbox is disabled ({}=false): scripts run without the compile-time allowlist —"
                    + " the escape hatch for a broken script, never a production setting",
                    ScriptSandboxConfiguration.SANDBOX_ENABLED_KEY);
        }
    }

    public static String getModuleVarName(Class clazz) {
        if (clazz.isAnnotationPresent(Module.class)) {
            Module annotation = (Module) clazz.getAnnotation(Module.class);
            return annotation.value();
        }
        return "unknown";
    }

    ////////////////////////////////////////////////////////////////////////////////////////

    private static final AtomicInteger THREAD_COUNTER = new AtomicInteger(0);

    private static final ThreadFactory SCRIPT_THREAD_FACTORY = runnable -> {
        Thread thread = new Thread(runnable, "script-executor-" + THREAD_COUNTER.incrementAndGet());
        thread.setDaemon(true);
        return thread;
    };

    /**
     * Dedicated bounded thread pool for script execution: provides execution timeout and interruption via Future.get(timeout) (S1).
     * Rejects when the queue is full to prevent script pile-up from exhausting request threads. Built on first use
     * from {@code datapoly.executor.script.pool-core-size / pool-max-size / queue-capacity}, which default to the
     * processor count, twice that and 256; the configuration is read once, the pool is never resized.
     */
    private static volatile ThreadPoolExecutor scriptExecutor;

    static ThreadPoolExecutor scriptExecutor() {
        if (null == scriptExecutor) {
            synchronized (ScriptExecutorService.class) {
                if (null == scriptExecutor) {
                    scriptExecutor = buildScriptExecutor();
                }
            }
        }
        return scriptExecutor;
    }

    private static ThreadPoolExecutor buildScriptExecutor() {
        int processors = Runtime.getRuntime().availableProcessors();
        int coreSize = Math.max(1, ScriptSandboxConfiguration.intProperty(KEY_POOL_CORE_SIZE, processors));
        // a maximum under the core size is not a smaller pool but an invalid one: the core size wins
        int maxSize = Math.max(coreSize, ScriptSandboxConfiguration.intProperty(KEY_POOL_MAX_SIZE, 2 * processors));
        int queueCapacity = Math.max(1, ScriptSandboxConfiguration.intProperty(KEY_QUEUE_CAPACITY, 256));
        ThreadPoolExecutor executor = new ThreadPoolExecutor(coreSize, maxSize, 60L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCapacity), SCRIPT_THREAD_FACTORY, new ThreadPoolExecutor.AbortPolicy());
        executor.allowCoreThreadTimeOut(true);
        log.info("Script thread pool built: core={}, max={}, queue capacity={}", coreSize, maxSize, queueCapacity);
        return executor;
    }

    public ScriptExecutorService(HikariDataSource dataSource, ProductTypeEnum productType) {
        super(dataSource, productType);
    }

    private String getModuleVarName(VarModuleInterface varModule) {
        return varModule.getVarModuleName();
    }

    private List<VarModuleInterface> getAllVarModules(Map<String, Object> params, NamingStrategyEnum strategy,
                                                      boolean dollarSubstitutionAllowed) {
        List<VarModuleInterface> moduleList = new ArrayList<>();
        Map<String, VarModuleInterface> moduleBeans = SpringUtil.getBeansOfType(VarModuleInterface.class);
        for (Class<?> moduleClass : modules) {
            for (VarModuleInterface bean : moduleBeans.values()) {
                if (moduleClass.isAssignableFrom(bean.getClass())) {
                    moduleList.add(bean);
                    break;
                }
            }
        }
        // per-execution instance: HttpModule keeps mutable builder state, a shared bean would
        // let concurrent scripts corrupt each other's request
        moduleList.add(new HttpModule());
        // env is allowlist-scoped: scripts only see properties published under
        // datapoly.script.env.*, never the raw Environment (Redis password, AES key, ...)
        moduleList.add(new EnvVarModule(SpringUtil.getBean(Environment.class),
                EnvVarModule.SCRIPT_ENV_PREFIX));
        // the request as the script may see it: no request on the debug path, where getBody() answers the parameter table
        moduleList.add(null == requestView
                ? new ReqVarModule(params)
                : new ReqVarModule(params, requestView, true, rawBody));
        moduleList.add(new DsVarModule(params, strategy, printSqlLog, dollarSubstitutionAllowed));
        moduleList.add(new DbVarModule(dataSource, productType, params, strategy, printSqlLog, dollarSubstitutionAllowed));
        // what the script decides about the response: one per execution, read by the executor after the run
        responseOverride = new ScriptResponseOverride();
        moduleList.add(new RespVarModule(responseOverride));
        // the shared functions: fn.name(...) runs a body in this thread with the very module instances above —
        // same transaction, same connection, same debug records; null registry = no functions wired (fn.names is empty)
        Map<String, Object> callerModules = new LinkedHashMap<>();
        for (VarModuleInterface module : moduleList) {
            callerModules.put(module.getVarModuleName(), module);
        }
        moduleList.add(new FnVarModule(functionRegistry, callerModules));
        return moduleList;
    }

    @Override
    public List<Object> execute(List<ApiContextEntity> scripts, Map<String, Object> params, NamingStrategyEnum strategy,
                                boolean dollarSubstitutionAllowed) {
        List<VarModuleInterface> varModuleList = getAllVarModules(params, strategy, dollarSubstitutionAllowed);
        warnWhenTheSandboxIsOff();
        // the API's own timeout when it set one, the global datapoly.executor.script.timeout-seconds otherwise
        long timeoutSeconds = null != scriptTimeoutSeconds && scriptTimeoutSeconds > 0
                ? scriptTimeoutSeconds : ScriptSandboxConfiguration.getScriptTimeoutSeconds();

        List<Object> results = new ArrayList<>();
        for (ApiContextEntity entity : scripts) {
            Binding binding = new Binding();
            params.forEach((k, v) -> binding.setProperty(k, v));
            // the post script's extras (result) are script variables only: bound, never request parameters
            bindingExtras.forEach((k, v) -> binding.setProperty(k, v));
            varModuleList.forEach(m -> binding.setProperty(getModuleVarName(m), m));
            // a debug run binds the step hook under __dp and compiles the text with the step calls (its own
            // cache); without a hook nothing changes: the production compilation, the production cache
            final boolean debug = null != debugHook;
            if (debug) {
                binding.setProperty(DebugStepTransformation.HOOK_VARIABLE, debugHook);
            }

            // the script's class comes from the compile cache (compiled in the pool thread, so a slow compile
            // counts against the timeout like the script itself); a cached class runs under the same runtime
            // guards the shells installed on every execution
            ScriptClassCache classCache = debug ? ScriptClassCache.debug() : ScriptClassCache.shared();
            if (ScriptSandboxConfiguration.isSandboxEnabled()) {
                ScriptSandboxConfiguration.installRuntimeGuards();
            }
            Future<Object> future = null;
            // the debug panel's records live in a ThreadLocal on the request thread; hand the list
            // to the pool thread, otherwise log/db modules append to nothing and the panel stays empty
            final List<DisplayRecord> debugRecords = DebugExecuteLogger.current();
            // the debug session's listener rides along with the list: the script thread's sql and print
            // records reach the session's trace the same way they reach the panel
            final DebugExecuteLogger.Listener debugListener = DebugExecuteLogger.listener();
            // the trace id lives in the MDC of the request thread; handed over the same way, so the
            // script's own log/db lines (ExecuteSQL above all) are filed under the request they belong to
            final String traceId = MDC.get(Constants.TRACE_ID_MDC_KEY);
            io.micrometer.core.instrument.Timer.Sample execution = ScriptMetrics.startExecute();
            // the class the compiler answered, for the failure's line: the script thread hands it back through
            // this holder, the request thread reads it when the execution failed
            final AtomicReference<Class<?>> compiledClass = new AtomicReference<>();
            try {
                future = scriptExecutor().submit(() -> {
                    try {
                        DebugExecuteLogger.adopt(debugRecords);
                        DebugExecuteLogger.adoptListener(debugListener);
                        if (null != traceId) {
                            MDC.put(Constants.TRACE_ID_MDC_KEY, traceId);
                        }
                        // the script's own log.info/warn/error lines name the API they belong to
                        if (null != scriptApiRef) {
                            MDC.put(Constants.SCRIPT_API_MDC_KEY, scriptApiRef);
                        }
                        Class<?> scriptClass = classCache.compile(entity.getSqlText());
                        compiledClass.set(scriptClass);
                        return (Object) InvokerHelper.createScript(scriptClass, binding).run();
                    } catch (RuntimeException | Error t) {
                        // placed at the script's line when the failure came out of the script itself; the debug
                        // list is the request thread's (adopted above), so the editor sees it
                        DebugExecuteLogger.addError(scriptLineOf(t, compiledClass.get()), t.toString(),
                                null == scriptSource ? ErrorRecord.SOURCE_SCRIPT : scriptSource);
                        throw t;
                    } finally {
                        // same thread that began the transaction: releases pooled connections of
                        // scripts that never called tx.commit()/tx.rollback()
                        TxVarModule.rollbackLeftoversOnCurrentThread();
                        // the request thread's list and id must not leak into this pool thread's next task
                        DebugExecuteLogger.adopt(null);
                        DebugExecuteLogger.adoptListener(null);
                        MDC.remove(Constants.TRACE_ID_MDC_KEY);
                        MDC.remove(Constants.SCRIPT_API_MDC_KEY);
                    }
                });
                if (debug) {
                    // the session may stop the run: cancelling this future is what interrupts the script thread
                    debugHook.bound(future);
                }
                results.add(future.get(timeoutSeconds, TimeUnit.SECONDS));
                ScriptMetrics.executed(execution);
            } catch (java.util.concurrent.CancellationException e) {
                // the run was stopped from its debug session: not a timeout, not a failure of the script
                throw new CommonException(ResponseErrorCode.ERROR_INTERNAL_ERROR, "Script execute stopped");
            } catch (RejectedExecutionException e) {
                ScriptMetrics.rejected();
                // one line per refusal: the pool is full, the caller got 429 (the trace id is in the log pattern)
                log.warn("Script execution rejected: the script pool and its queue are full (api={})", scriptApiRef);
                throw new CommonException(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS,
                        "Script execute rejected: too many concurrent scripts");
            } catch (TimeoutException e) {
                ScriptMetrics.timedOut();
                log.warn("Script execution timed out after {} seconds (api={})", timeoutSeconds, scriptApiRef);
                if (null != future) {
                    future.cancel(true);
                }
                throw new CommonException(ResponseErrorCode.ERROR_INTERNAL_ERROR,
                        String.format("Script execute timeout after [%d] seconds", timeoutSeconds));
            } catch (ExecutionException e) {
                // the script ran and failed: its duration counts like a success's
                ScriptMetrics.executed(execution);
                Throwable cause = (null != e.getCause()) ? e.getCause() : e;
                if (!(cause instanceof CompilationFailedException)) {
                    // the API and the script's line, never the text: a run-time failure used to be logged as an
                    // anonymous 500 with the full stack and no hint of where in the script it came from
                    int line = scriptLineOf(cause, compiledClass.get());
                    log.warn("Script failed at run time (api={}, line={}): {}", scriptApiRef, line, cause.getClass().getName());
                }
                if (cause instanceof CompilationFailedException) {
                    // a script that does not compile reached execution: the save path validates, so this is a
                    // stored text the sandbox has since stopped admitting. The line only — the message quotes
                    // the script
                    log.warn("Script compile failed at run time (api={}, line={})", scriptApiRef,
                            ScriptCompiler.diagnostics((CompilationFailedException) cause).stream()
                                    .mapToInt(ScriptDiagnostic::getLine).max().orElse(0));
                }
                if (cause instanceof CompilationFailedException || cause instanceof RuntimeException) {
                    throw (RuntimeException) cause;
                }
                if (cause instanceof Error) {
                    // an Error (e.g. StackOverflowError of a runaway recursion) is rethrown as is;
                    // the old single branch cast it to RuntimeException and reported a ClassCastException
                    throw (Error) cause;
                }
                throw new RuntimeException(cause);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                if (null != future) {
                    future.cancel(true);
                }
                throw new CommonException(ResponseErrorCode.ERROR_INTERNAL_ERROR, "Script execute interrupted");
            }
        }
        return results;
    }

    /**
     * The line of the script a failure came from: the first frame of the script's own class in the failure's
     * stack trace — a closure's frames count, the compiler makes them inner classes of the script class
     * ({@code Script$_run_closure1}). Zero when no such frame exists: the failure came out of a module the script
     * called, and there is no line to mark. The cause chain is walked, so a failure the Groovy runtime wraps
     * (an InvokerInvocationException around the script's own throw) is still placed.
     */
    static int scriptLineOf(Throwable failure, Class<?> scriptClass) {
        if (null == scriptClass) {
            return 0;
        }
        String prefix = scriptClass.getName();
        Throwable t = failure;
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        while (null != t && seen.add(t)) {
            for (StackTraceElement frame : t.getStackTrace()) {
                if (frame.getClassName().equals(prefix) || frame.getClassName().startsWith(prefix + "$")) {
                    return Math.max(frame.getLineNumber(), 0);
                }
            }
            t = t.getCause();
        }
        return 0;
    }

}
