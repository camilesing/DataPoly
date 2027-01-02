// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.common.service.VarModuleInterface;
import com.cs.core.exec.annotation.Comment;
import com.cs.core.exec.annotation.Module;
import com.cs.core.exec.module.ScriptFunctionRegistry.CompiledFunction;
import groovy.lang.Binding;
import groovy.lang.GroovyObjectSupport;
import org.codehaus.groovy.runtime.InvokerHelper;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The {@code fn} module (D2, decisions ⑧ A / ⑨ A): {@code fn.name(args...)} calls a shared script function.
 * Dispatch is by the method's name — the registry's — and the arguments bind either in the declaration's order
 * or by name ({@code fn.name([n: 3])}); a required parameter left out — or given null — is an argument error, an optional one
 * without a value takes its declared default (converted like the API input parameters), or null.
 *
 * <p>The body runs <em>in the calling thread</em>, not on the script pool: the same transaction, the same
 * connection, the same debug records. Its binding is its own declared parameters plus <b>the caller's very
 * module instances</b> ({@code db}, {@code tx}, {@code http}, {@code req}, …) and {@code fn} — so a function's
 * {@code db.*} joins the caller's transaction and its SQL lands in the same trace — and nothing else: the caller's
 * request parameters and local variables are not inherited (a function reads its request through {@code req},
 * like any module would). Recursion is bounded by the depth alone: a call stack deeper than {@link #MAX_DEPTH} (8)
 * is an argument error naming the chain — which is where a runaway recursion, direct or mutual, ends.
 */
@Module(FnVarModule.VAR_NAME)
public class FnVarModule extends GroovyObjectSupport implements VarModuleInterface {

    protected static final String VAR_NAME = "fn";
    /** The deepest a call stack may go: a function calling functions calling functions. */
    public static final int MAX_DEPTH = 8;

    private static final ThreadLocal<List<String>> CALL_STACK = new ThreadLocal<>();

    private final ScriptFunctionRegistry registry;
    /** The caller's modules by binding name, handed over by the executor when it builds this module. */
    private final Map<String, Object> callerModules;

    public FnVarModule(ScriptFunctionRegistry registry, Map<String, Object> callerModules) {
        this.registry = registry;
        this.callerModules = null == callerModules ? new HashMap<>() : callerModules;
    }

    @Override
    public String getVarModuleName() {
        return VAR_NAME;
    }

    /** The names a script may call; for the completion and a test. */
    @Comment("comment.fn.names")
    public List<String> names() {
        return null == registry ? new ArrayList<>() : registry.names();
    }

    /** Every function's declaration, for the completion catalog: {name, description, returns, parameters[]}. */
    @Comment("comment.fn.all")
    public List<Map<String, Object>> all() {
        List<Map<String, Object>> docs = new ArrayList<>();
        if (null == registry) {
            return docs;
        }
        for (CompiledFunction function : registry.all().values()) {
            if (function.isBroken()) {
                continue;
            }
            Map<String, Object> doc = new HashMap<>();
            doc.put("name", function.getName());
            doc.put("description", function.getEntity().getDescription());
            doc.put("returns", function.getEntity().getReturnType());
            doc.put("parameters", function.getParameters());
            docs.add(doc);
        }
        return docs;
    }

    /**
     * The dispatch: {@code fn.name(args)} lands here with the function's name and the arguments as the script
     * wrote them. A call whose name is no function is the usual missing-method failure of a Groovy object.
     */
    @Override
    public Object invokeMethod(String name, Object args) {
        CompiledFunction function = null == registry ? null : registry.get(name);
        if (null == function) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "script.function.not.found: " + name);
        }
        if (function.isBroken()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "script.function.broken: " + name + " (" + function.getBroken() + ")");
        }
        List<String> stack = CALL_STACK.get();
        if (null == stack) {
            stack = new ArrayList<>();
            CALL_STACK.set(stack);
        }
        // the depth bound is the cycle guard: a function calling itself, or two calling each other, is a
        // legitimate recursion until it runs past MAX_DEPTH — which is also where a cycle by mistake ends
        if (stack.size() >= MAX_DEPTH) {
            CALL_STACK.remove();
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "script.function.too.deep: " + String.join(" -> ", stack) + " -> " + name);
        }
        stack.add(name);
        try {
            Map<String, Object> binding = bind(function, args);
            Binding scriptBinding = new Binding();
            binding.forEach(scriptBinding::setProperty);
            // the caller's modules, the very instances: same transaction, same connection, same debug records
            callerModules.forEach(scriptBinding::setProperty);
            scriptBinding.setProperty(VAR_NAME, this);
            Class<?> scriptClass = function.getScriptClass();
            return InvokerHelper.createScript(scriptClass, scriptBinding).run();
        } finally {
            stack.remove(stack.size() - 1);
            if (stack.isEmpty()) {
                CALL_STACK.remove();
            }
        }
    }

    /**
     * The function's parameters as the body sees them: positional arguments fill the declaration in order (one
     * list argument counts as the whole positional list, the way Groovy passes varargs), a single map argument
     * binds by name. A name the declaration does not have, a required parameter without a value, or more
     * positional arguments than declared is an argument error naming the function.
     */
    Map<String, Object> bind(CompiledFunction function, Object args) {
        List<FunctionParameter> declared = function.getParameters();
        Object[] positional = unwrap(args);
        boolean byName = positional.length == 1 && positional[0] instanceof Map;
        Map<?, ?> named = byName ? (Map<?, ?>) positional[0] : null;
        if (!byName && positional.length > declared.size()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "script.function.too.many.args: " + function.getName() + " takes " + declared.size()
                            + ", got " + positional.length);
        }
        Map<String, Object> values = new HashMap<>();
        Set<String> declaredNames = new LinkedHashSet<>();
        for (int i = 0; i < declared.size(); i++) {
            FunctionParameter parameter = declared.get(i);
            declaredNames.add(parameter.getName());
            Object supplied = null;
            boolean present = false;
            if (byName) {
                present = named.containsKey(parameter.getName());
                supplied = named.get(parameter.getName());
            } else if (i < positional.length) {
                present = true;
                supplied = positional[i];
            }
            if (!present || null == supplied) {
                // a required parameter is required to carry a value: a null is a missing one, as for an API input
                if (parameter.isRequired()) {
                    throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                            "script.function.missing.arg: " + function.getName() + "." + parameter.getName());
                }
                if (null != parameter.getDefaultValue() && !parameter.getDefaultValue().isEmpty()) {
                    values.put(parameter.getName(), convert(parameter, parameter.getDefaultValue()));
                } else {
                    values.put(parameter.getName(), null);
                }
                continue;
            }
            values.put(parameter.getName(), supplied instanceof String ? convert(parameter, (String) supplied) : supplied);
        }
        if (byName) {
            for (Object key : named.keySet()) {
                if (!declaredNames.contains(String.valueOf(key))) {
                    throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                            "script.function.unknown.arg: " + function.getName() + "." + key);
                }
            }
        }
        return values;
    }

    /** Groovy hands the arguments over as an Object[] or a single argument; a map call may come as a one-element array. */
    private static Object[] unwrap(Object args) {
        if (null == args) {
            return new Object[0];
        }
        if (args instanceof Object[]) {
            return (Object[]) args;
        }
        return new Object[]{args};
    }

    /** A textual value through the declared type's converter, the one the API input parameters use. */
    private static Object convert(FunctionParameter parameter, String raw) {
        try {
            return parameter.type().getConverter().apply(raw);
        } catch (RuntimeException e) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "script.function.arg.invalid: " + parameter.getName() + " is not a " + parameter.type());
        }
    }

    /** The call stack of the current thread, for a test; empty outside a function call. */
    static List<String> callStack() {
        List<String> stack = CALL_STACK.get();
        return null == stack ? Arrays.asList() : new ArrayList<>(stack);
    }
}
