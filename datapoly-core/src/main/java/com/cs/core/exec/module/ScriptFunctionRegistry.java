// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.exec.engine.impl.ScriptCompiler;
import com.cs.persistence.entity.ScriptFunctionEntity;
import com.cs.persistence.util.JsonUtils;
import lombok.extern.slf4j.Slf4j;
import org.codehaus.groovy.control.CompilationFailedException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * The shared script functions a script may call as {@code fn.name(args...)} (D2). One registry per service — the
 * manager's (the debug path) and the executor's (the online path) — each loading the {@code enabled} rows of
 * {@code DATAPOLY_SCRIPT_FUNCTION} from its own database through the {@link ScriptFunctionDao} the service
 * already has: no manager-to-executor channel (AGENTS.md §1), the executor sees a change within the refresh
 * interval, the way {@code ExecutorMetadataCache} does for datasources.
 *
 * <p>Every body is compiled once per load under the sandbox ({@link ScriptCompiler#compile(String)}), the same
 * check the save path applies: a body that does not compile or that the sandbox refuses is <em>broken</em> — one
 * WARN naming the function and the line, never the text — and a call to it is an argument error naming the
 * function. The refresh is lazy: {@link #get} compares the clock with the last load and reloads past the interval
 * ({@code datapoly.script.function.refresh-seconds}, 10), so a quiet executor asks nothing. {@link #names} and
 * {@link #all} are what the completion and the usage listing read.
 */
@Slf4j
public class ScriptFunctionRegistry {

    /** {@code datapoly.script.function.refresh-seconds}: how long a loaded registry stands before the next ask reloads it. */
    public static final String KEY_REFRESH_SECONDS = "datapoly.script.function.refresh-seconds";
    static final long DEFAULT_REFRESH_SECONDS = 10L;

    /** One loaded function: its compiled body, its declaration, or why it is broken. */
    public static final class CompiledFunction {

        private final ScriptFunctionEntity entity;
        private final Class<?> scriptClass;
        private final List<FunctionParameter> parameters;
        private final String broken;

        CompiledFunction(ScriptFunctionEntity entity, Class<?> scriptClass, List<FunctionParameter> parameters, String broken) {
            this.entity = entity;
            this.scriptClass = scriptClass;
            this.parameters = parameters;
            this.broken = broken;
        }

        public String getName() {
            return entity.getName();
        }

        public ScriptFunctionEntity getEntity() {
            return entity;
        }

        /** Null when broken. */
        public Class<?> getScriptClass() {
            return scriptClass;
        }

        public List<FunctionParameter> getParameters() {
            return parameters;
        }

        /** Why the body cannot run (the compile diagnostic's line and reason), null when it can. */
        public String getBroken() {
            return broken;
        }

        public boolean isBroken() {
            return null != broken;
        }
    }

    private final Supplier<List<ScriptFunctionEntity>> loader;
    private volatile Map<String, CompiledFunction> functions = Collections.emptyMap();
    /** Whether a load happened at all — an empty table is a load too, not a reason to ask again on every call. */
    private volatile boolean loaded;
    private volatile long loadedAt;
    private final AtomicLong loadedCount = new AtomicLong();

    public ScriptFunctionRegistry(Supplier<List<ScriptFunctionEntity>> loader) {
        this.loader = loader;
    }

    /** How many loads happened since the registry was built — a test reads it to tell a reload from a cached answer. */
    public long loadedCount() {
        return loadedCount.get();
    }

    /** Forces the next {@link #get} to reload. */
    public void invalidate() {
        loaded = false;
    }

    /** The refresh interval in force: the property, 10 seconds when blank or not a number. */
    static long refreshSeconds() {
        String value = com.cs.core.exec.engine.impl.ScriptSandboxConfiguration.getProperty(KEY_REFRESH_SECONDS,
                String.valueOf(DEFAULT_REFRESH_SECONDS));
        try {
            return Math.max(0L, Long.parseLong(value.trim()));
        } catch (NumberFormatException e) {
            return DEFAULT_REFRESH_SECONDS;
        }
    }

    private Map<String, CompiledFunction> current() {
        long interval = refreshSeconds() * 1000L;
        Map<String, CompiledFunction> held = functions;
        if (!loaded || System.currentTimeMillis() - loadedAt >= interval) {
            synchronized (this) {
                if (!loaded || System.currentTimeMillis() - loadedAt >= interval) {
                    held = reload();
                }
            }
        }
        return held;
    }

    private Map<String, CompiledFunction> reload() {
        Map<String, CompiledFunction> fresh = new LinkedHashMap<>();
        List<ScriptFunctionEntity> rows;
        try {
            rows = loader.get();
        } catch (RuntimeException e) {
            // the database is unreachable: keep what was loaded, a WARN names nothing of the bodies; the
            // next ask after the interval tries again
            log.warn("Script function registry could not reload: {}", e.getMessage());
            loaded = true;
            loadedAt = System.currentTimeMillis();
            return functions;
        }
        for (ScriptFunctionEntity entity : null == rows ? Collections.<ScriptFunctionEntity>emptyList() : rows) {
            if (null == entity || null == entity.getName() || null == entity.getScript()) {
                continue;
            }
            List<FunctionParameter> parameters = parametersOf(entity);
            try {
                Class<?> clazz = ScriptCompiler.compile(entity.getScript());
                fresh.put(entity.getName(), new CompiledFunction(entity, clazz, parameters, null));
            } catch (CompilationFailedException failure) {
                List<com.cs.core.dto.ScriptDiagnostic> diagnostics = ScriptCompiler.diagnostics(failure);
                String why = "line " + diagnostics.stream().mapToInt(com.cs.core.dto.ScriptDiagnostic::getLine).max().orElse(0)
                        + ": " + diagnostics.stream().findFirst().map(com.cs.core.dto.ScriptDiagnostic::getMessage).orElse("does not compile");
                log.warn("Script function [{}] is broken: {}", entity.getName(), why);
                fresh.put(entity.getName(), new CompiledFunction(entity, null, parameters, why));
            } catch (RuntimeException failure) {
                // the length limit or anything else the compiler refuses before parsing
                log.warn("Script function [{}] is broken: {}", entity.getName(), failure.getMessage());
                fresh.put(entity.getName(), new CompiledFunction(entity, null, parameters, failure.getMessage()));
            }
        }
        functions = Collections.unmodifiableMap(fresh);
        loaded = true;
        loadedAt = System.currentTimeMillis();
        loadedCount.incrementAndGet();
        return functions;
    }

    /** The declaration of a row's parameters: the JSON list, or empty when the column is blank or not a list (public: the management service reads it). */
    public static List<FunctionParameter> parametersOf(ScriptFunctionEntity entity) {
        String json = entity.getParameters();
        if (null == json || json.trim().isEmpty()) {
            return Collections.emptyList();
        }
        try {
            List<FunctionParameter> declared = JsonUtils.toBeanType(json, new com.fasterxml.jackson.core.type.TypeReference<List<FunctionParameter>>() {
            });
            List<FunctionParameter> parameters = new ArrayList<>();
            for (FunctionParameter parameter : declared) {
                if (null != parameter && null != parameter.getName() && !parameter.getName().trim().isEmpty()) {
                    parameters.add(parameter);
                }
            }
            return Collections.unmodifiableList(parameters);
        } catch (Exception e) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "script.function.parameters.invalid: " + entity.getName());
        }
    }

    /** The function by name, null when there is none (a disabled or deleted function is none). */
    public CompiledFunction get(String name) {
        return null == name ? null : current().get(name);
    }

    /** Every function, broken ones included, by name. */
    public Map<String, CompiledFunction> all() {
        return current();
    }

    /** The names a script may call, sorted: what the completion lists. */
    public List<String> names() {
        List<String> names = new ArrayList<>();
        for (CompiledFunction function : current().values()) {
            if (!function.isBroken()) {
                names.add(function.getName());
            }
        }
        Collections.sort(names);
        return names;
    }
}
