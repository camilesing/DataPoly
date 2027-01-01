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
            JsonVarModule.class);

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
        moduleList.add(new ReqVarModule(params));
        moduleList.add(new DsVarModule(params, strategy, printSqlLog, dollarSubstitutionAllowed));
        moduleList.add(new DbVarModule(dataSource, productType, params, strategy, printSqlLog, dollarSubstitutionAllowed));
        return moduleList;
    }

    @Override
    public List<Object> execute(List<ApiContextEntity> scripts, Map<String, Object> params, NamingStrategyEnum strategy,
                                boolean dollarSubstitutionAllowed) {
        List<VarModuleInterface> varModuleList = getAllVarModules(params, strategy, dollarSubstitutionAllowed);
        // the API's own timeout when it set one, the global datapoly.executor.script.timeout-seconds otherwise
        long timeoutSeconds = null != scriptTimeoutSeconds && scriptTimeoutSeconds > 0
                ? scriptTimeoutSeconds : ScriptSandboxConfiguration.getScriptTimeoutSeconds();

        List<Object> results = new ArrayList<>();
        for (ApiContextEntity entity : scripts) {
            Binding binding = new Binding();
            params.forEach((k, v) -> binding.setProperty(k, v));
            varModuleList.forEach(m -> binding.setProperty(getModuleVarName(m), m));

            // the script's class comes from the compile cache (compiled in the pool thread, so a slow compile
            // counts against the timeout like the script itself); a cached class runs under the same runtime
            // guards the shells installed on every execution
            ScriptClassCache classCache = ScriptClassCache.shared();
            if (ScriptSandboxConfiguration.isSandboxEnabled()) {
                ScriptSandboxConfiguration.installRuntimeGuards();
            }
            Future<Object> future = null;
            // the debug panel's records live in a ThreadLocal on the request thread; hand the list
            // to the pool thread, otherwise log/db modules append to nothing and the panel stays empty
            final List<DisplayRecord> debugRecords = DebugExecuteLogger.current();
            // the trace id lives in the MDC of the request thread; handed over the same way, so the
            // script's own log/db lines (ExecuteSQL above all) are filed under the request they belong to
            final String traceId = MDC.get(Constants.TRACE_ID_MDC_KEY);
            try {
                future = scriptExecutor().submit(() -> {
                    try {
                        DebugExecuteLogger.adopt(debugRecords);
                        if (null != traceId) {
                            MDC.put(Constants.TRACE_ID_MDC_KEY, traceId);
                        }
                        // the script's own log.info/warn/error lines name the API they belong to
                        if (null != scriptApiRef) {
                            MDC.put(Constants.SCRIPT_API_MDC_KEY, scriptApiRef);
                        }
                        Class<?> scriptClass = classCache.compile(entity.getSqlText());
                        return (Object) InvokerHelper.createScript(scriptClass, binding).run();
                    } finally {
                        // same thread that began the transaction: releases pooled connections of
                        // scripts that never called tx.commit()/tx.rollback()
                        TxVarModule.rollbackLeftoversOnCurrentThread();
                        // the request thread's list and id must not leak into this pool thread's next task
                        DebugExecuteLogger.adopt(null);
                        MDC.remove(Constants.TRACE_ID_MDC_KEY);
                        MDC.remove(Constants.SCRIPT_API_MDC_KEY);
                    }
                });
                results.add(future.get(timeoutSeconds, TimeUnit.SECONDS));
            } catch (RejectedExecutionException e) {
                throw new CommonException(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS,
                        "Script execute rejected: too many concurrent scripts");
            } catch (TimeoutException e) {
                if (null != future) {
                    future.cancel(true);
                }
                throw new CommonException(ResponseErrorCode.ERROR_INTERNAL_ERROR,
                        String.format("Script execute timeout after [%d] seconds", timeoutSeconds));
            } catch (ExecutionException e) {
                Throwable cause = (null != e.getCause()) ? e.getCause() : e;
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

}
