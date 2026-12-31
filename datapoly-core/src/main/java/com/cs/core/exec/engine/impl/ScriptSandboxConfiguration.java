// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine.impl;

import cn.hutool.extra.spring.SpringUtil;
import groovy.lang.*;
import groovy.transform.ThreadInterrupt;
import org.apache.commons.lang3.StringUtils;
import org.codehaus.groovy.ast.expr.*;
import org.codehaus.groovy.control.CompilerConfiguration;
import org.codehaus.groovy.control.customizers.*;
import org.springframework.core.env.Environment;

import java.util.*;

/**
 * Groovy script sandbox configuration: blacklist interception based on {@link SecureASTCustomizer} plus expression checkers,
 * forbidding scripts from reaching system commands, reflection, arbitrary file/network/classloading and other dangerous capabilities (S1).
 *
 * <p>Can be disabled entirely via {@code datapoly.executor.script.sandbox-enabled=false} (escape hatch).
 */
public final class ScriptSandboxConfiguration {

    private static final String KEY_SANDBOX_ENABLED = "datapoly.executor.script.sandbox-enabled";
    private static final String KEY_TIMEOUT_SECONDS = "datapoly.executor.script.timeout-seconds";
    private static final boolean DEFAULT_SANDBOX_ENABLED = true;
    private static final long DEFAULT_TIMEOUT_SECONDS = 60L;

    private static volatile Boolean sandboxEnabled;
    private static volatile Long timeoutSeconds;

    private static volatile boolean runtimeCommandGuardInstalled = false;

    /**
     * Runtime command-execution backstop (S1): at compile time {@code def l=['sh']; l.execute()} cannot be distinguished from the legitimate
     * {@code http.execute()} (both receivers have compile-time type Object), so execute/exec is disabled directly on the concrete classes of
     * command-execution receivers (Groovy dispatches by concrete class, not interface): String/GString/StringBuffer/StringBuilder and every
     * List implementation the JDK hands out. Module objects (e.g. http) are not in the list and are unaffected.
     *
     * <p>Residual surface, documented in AGENTS.md: a metaclass cannot be patched on an array class, so a {@code String[]} hidden behind
     * a {@code def}/{@code Object} receiver is only caught when it is statically typed; and List implementations coming from third-party
     * libraries or written by hand are not listed here.
     */
    private static final String RUNTIME_COMMAND_GUARD_SCRIPT =
            "['java.lang.String','groovy.lang.GString','java.lang.StringBuffer','java.lang.StringBuilder',\n"
                    + " 'java.util.ArrayList','java.util.ArrayList$SubList','java.util.LinkedList','java.util.Vector','java.util.Stack',\n"
                    + " 'java.util.Arrays$ArrayList','java.util.AbstractList$SubList',\n"
                    + " 'java.util.Collections$UnmodifiableList','java.util.Collections$UnmodifiableRandomAccessList',\n"
                    + " 'java.util.Collections$SingletonList','java.util.Collections$EmptyList','java.util.Collections$CopiesList',\n"
                    + " 'java.util.Collections$CheckedList','java.util.Collections$CheckedRandomAccessList',\n"
                    + " 'java.util.Collections$SynchronizedList','java.util.Collections$SynchronizedRandomAccessList',\n"
                    + " 'java.util.ImmutableCollections$List12','java.util.ImmutableCollections$ListN','java.util.ImmutableCollections$SubList',\n"
                    + " 'java.util.concurrent.CopyOnWriteArrayList','java.util.concurrent.CopyOnWriteArrayList$COWSubList'].each { className ->\n"
                    + "  def clazz = Class.forName(className)\n"
                    + "  def mc = new groovy.lang.ExpandoMetaClass(clazz, false, true)\n"
                    + "  // 按参数元数注册（Groovy 方法选择按元数匹配，需覆盖 DGM 的各档签名）\n"
                    + "  mc.registerInstanceMethod('execute') { ->\n"
                    + "    throw new SecurityException('Script command execution (execute) is not allowed')\n"
                    + "  }\n"
                    + "  mc.registerInstanceMethod('execute') { a ->\n"
                    + "    throw new SecurityException('Script command execution (execute) is not allowed')\n"
                    + "  }\n"
                    + "  mc.registerInstanceMethod('execute') { a, b ->\n"
                    + "    throw new SecurityException('Script command execution (execute) is not allowed')\n"
                    + "  }\n"
                    + "  mc.registerInstanceMethod('exec') { ->\n"
                    + "    throw new SecurityException('Script command execution (exec) is not allowed')\n"
                    + "  }\n"
                    + "  mc.initialize()\n"
                    + "  groovy.lang.GroovySystem.getMetaClassRegistry().setMetaClass(clazz, mc)\n"
                    + "}";

    /**
     * Runtime reflection backstop (S1): {@code receiversBlackList} cannot see through untyped (def) variables whose
     * compile-time type is Object, so reflection entry points are additionally disabled on the concrete metaclasses of
     * {@code java.lang.Class}/{@code java.lang.reflect.Method}/{@code java.lang.reflect.Constructor} at runtime.
     */
    private static final String RUNTIME_REFLECTION_GUARD_SCRIPT =
            "[[clazz:'java.lang.Class', methods:['getDeclaredMethod','getMethod','getMethods','getDeclaredMethods',\n"
                    + "   'getDeclaredField','getField','getFields','getDeclaredFields','getConstructor','getDeclaredConstructor',\n"
                    + "   'getConstructors','newInstance','getClassLoader','getResource','getResourceAsStream']],\n"
                    + " [clazz:'java.lang.reflect.Method', methods:['invoke']],\n"
                    + " [clazz:'java.lang.reflect.Constructor', methods:['newInstance']]].each { entry ->\n"
                    + "  def clazz = Class.forName(entry.clazz)\n"
                    + "  def mc = new groovy.lang.ExpandoMetaClass(clazz, false, true)\n"
                    + "  entry.methods.each { name ->\n"
                    + "    mc.registerInstanceMethod(name) { ->\n"
                    + "      throw new SecurityException(\"Script reflection (${name}) is not allowed\")\n"
                    + "    }\n"
                    + "    mc.registerInstanceMethod(name) { a ->\n"
                    + "      throw new SecurityException(\"Script reflection (${name}) is not allowed\")\n"
                    + "    }\n"
                    + "    mc.registerInstanceMethod(name) { a, b ->\n"
                    + "      throw new SecurityException(\"Script reflection (${name}) is not allowed\")\n"
                    + "    }\n"
                    + "    mc.registerInstanceMethod(name) { a, b, c ->\n"
                    + "      throw new SecurityException(\"Script reflection (${name}) is not allowed\")\n"
                    + "    }\n"
                    + "  }\n"
                    + "  mc.initialize()\n"
                    + "  groovy.lang.GroovySystem.getMetaClassRegistry().setMetaClass(clazz, mc)\n"
                    + "}";

    /**
     * Types scripts must not reference (matched by fully qualified name, covering imports, FQ references, constructors and method/property receivers).
     */
    private static final Set<String> DISALLOWED_CLASS_TYPES = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList(
                    // JVM dangerous entry points
                    "java.lang.System",
                    "java.lang.Runtime",
                    "java.lang.ProcessBuilder",
                    "java.lang.Class",
                    "java.lang.ClassLoader",
                    "java.lang.Compiler",
                    "java.lang.SecurityManager",
                    "java.lang.Thread",
                    "java.lang.ThreadGroup",
                    // Reflection
                    "java.lang.reflect.Method",
                    "java.lang.reflect.Field",
                    "java.lang.reflect.Constructor",
                    "java.lang.reflect.Array",
                    "java.lang.reflect.Proxy",
                    "java.lang.reflect.InvocationHandler",
                    "java.lang.invoke.MethodHandles",
                    // JNDI (external code loading via directory services)
                    "javax.naming.InitialContext",
                    "javax.naming.Context",
                    "javax.naming.directory.InitialDirContext",
                    // File and IO
                    "java.io.File",
                    "java.io.FileInputStream",
                    "java.io.FileOutputStream",
                    "java.io.FileReader",
                    "java.io.FileWriter",
                    "java.io.RandomAccessFile",
                    "java.nio.file.Files",
                    "java.nio.file.Paths",
                    "java.nio.file.FileSystems",
                    // Networking (outbound network access goes through the http module only)
                    "java.net.URL",
                    "java.net.URLConnection",
                    "java.net.HttpURLConnection",
                    "java.net.Socket",
                    "java.net.ServerSocket",
                    "java.net.DatagramSocket",
                    // Script engines / dynamic class loading (every entry point that can spawn unsandboxed nested scripts)
                    "javax.script.ScriptEngineManager",
                    "javax.script.ScriptEngine",
                    "groovy.lang.GroovyShell",
                    "groovy.lang.GroovyClassLoader",
                    "groovy.util.Eval",
                    "groovy.ui.Console",
                    "groovy.text.SimpleTemplateEngine",
                    "groovy.text.GStringTemplateEngine",
                    "groovy.text.StreamingTemplateEngine",
                    "groovy.text.XmlTemplateEngine",
                    "org.codehaus.groovy.runtime.InvokerHelper",
                    "sun.misc.Unsafe",
                    "groovy.grape.Grape")));

    /**
     * Packages whose wildcard import is forbidden.
     */
    private static final Set<String> DISALLOWED_STAR_IMPORTS = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList(
                    "java.lang.reflect",
                    "javax.script",
                    "javax.naming",
                    "javax.management",
                    "java.io",
                    "java.nio.file",
                    "java.net",
                    "sun.misc",
                    "groovy.ui",
                    "groovy.grape",
                    "groovy.text",
                    "org.codehaus.groovy.runtime")));

    /**
     * Reflection entry method names: forbidden regardless of receiver type — the only way a script can obtain
     * reflective handles when direct Class/ClassLoader receivers are already blacklisted is an untyped (def)
     * variable whose compile-time type is Object, and the name check does not depend on the receiver.
     */
    private static final Set<String> DISALLOWED_REFLECTION_METHODS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "forName", "loadClass",
                    "getMethod", "getDeclaredMethod",
                    "getConstructor", "getDeclaredConstructor",
                    "getField", "getDeclaredField",
                    "newInstance", "getClassLoader",
                    // These two collide with real same-signature methods on Class and can slip past the
                    // runtime metaclass guard, so they are banned at compile time instead
                    "getResource", "getResourceAsStream")));

    /**
     * Command-execution vectors: execute()/exec() offered by Groovy DGM on String/collection receivers.
     */
    private static final Set<String> DISALLOWED_COMMAND_METHODS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("execute", "exec")));

    private static final Set<String> DISALLOWED_COMMAND_RECEIVERS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "java.lang.String",
                    "java.lang.CharSequence",
                    "groovy.lang.GString",
                    "java.util.List",
                    "java.util.Collection",
                    "java.util.ArrayList",
                    "java.util.LinkedList",
                    "java.util.Arrays$ArrayList",
                    "[Ljava.lang.String;",
                    "[Ljava.lang.Object;")));

    private ScriptSandboxConfiguration() {
        throw new IllegalStateException("Utility class");
    }

    public static boolean isSandboxEnabled() {
        if (null == sandboxEnabled) {
            synchronized (ScriptSandboxConfiguration.class) {
                if (null == sandboxEnabled) {
                    sandboxEnabled = Boolean.parseBoolean(
                            getProperty(KEY_SANDBOX_ENABLED, String.valueOf(DEFAULT_SANDBOX_ENABLED)));
                }
            }
        }
        return sandboxEnabled;
    }

    public static long getScriptTimeoutSeconds() {
        if (null == timeoutSeconds) {
            synchronized (ScriptSandboxConfiguration.class) {
                if (null == timeoutSeconds) {
                    try {
                        timeoutSeconds = Long.parseLong(
                                getProperty(KEY_TIMEOUT_SECONDS, String.valueOf(DEFAULT_TIMEOUT_SECONDS)));
                    } catch (NumberFormatException e) {
                        timeoutSeconds = DEFAULT_TIMEOUT_SECONDS;
                    }
                }
            }
        }
        return timeoutSeconds;
    }

    public static GroovyShell createGroovyShell(Binding binding) {
        if (!isSandboxEnabled()) {
            return new GroovyShell(binding);
        }
        installRuntimeGuards();
        return new GroovyShell(binding, buildCompilerConfiguration());
    }

    private static void installRuntimeGuards() {
        if (runtimeCommandGuardInstalled) {
            return;
        }
        synchronized (ScriptSandboxConfiguration.class) {
            if (runtimeCommandGuardInstalled) {
                return;
            }
            new GroovyShell().evaluate(RUNTIME_COMMAND_GUARD_SCRIPT);
            new GroovyShell().evaluate(RUNTIME_REFLECTION_GUARD_SCRIPT);
            runtimeCommandGuardInstalled = true;
        }
    }

    private static CompilerConfiguration buildCompilerConfiguration() {
        SecureASTCustomizer secureCustomizer = new SecureASTCustomizer();
        secureCustomizer.setImportsBlacklist(new java.util.ArrayList<>(DISALLOWED_CLASS_TYPES));
        secureCustomizer.setStaticImportsBlacklist(new java.util.ArrayList<>(DISALLOWED_CLASS_TYPES));
        secureCustomizer.setStarImportsBlacklist(new java.util.ArrayList<>(DISALLOWED_STAR_IMPORTS));
        secureCustomizer.setReceiversBlackList(new java.util.ArrayList<>(DISALLOWED_CLASS_TYPES));
        secureCustomizer.setIndirectImportCheckEnabled(true);
        secureCustomizer.addExpressionCheckers(ScriptSandboxConfiguration::isExpressionAuthorized);

        CompilerConfiguration configuration = new CompilerConfiguration();
        configuration.addCompilationCustomizers(secureCustomizer);
        // Make loops/method bodies respond to thread interruption so Future.cancel(true) works on infinite-loop scripts
        configuration.addCompilationCustomizers(
                new ASTTransformationCustomizer(ThreadInterrupt.class));
        // Disable @Grab dynamic dependency fetching
        configuration.setDisabledGlobalASTTransformations(
                new HashSet<>(Arrays.asList("groovy.grape.GrabAnnotationTransformation")));
        return configuration;
    }

    private static boolean isExpressionAuthorized(Expression expression) {
        if (expression instanceof MethodPointerExpression) {
            return false;
        }
        if (expression instanceof ClassExpression) {
            return !DISALLOWED_CLASS_TYPES.contains(expression.getType().getName());
        }
        if (expression instanceof ConstructorCallExpression) {
            ConstructorCallExpression call = (ConstructorCallExpression) expression;
            return !DISALLOWED_CLASS_TYPES.contains(call.getType().getName());
        }
        if (expression instanceof MethodCallExpression) {
            MethodCallExpression call = (MethodCallExpression) expression;
            String methodName = call.getMethodAsString();
            if (null == methodName) {
                // Dynamic (GString) method names cannot be checked statically — fail closed
                return false;
            }
            if (DISALLOWED_REFLECTION_METHODS.contains(methodName)) {
                return false;
            }
            if (DISALLOWED_COMMAND_METHODS.contains(methodName)
                    && DISALLOWED_COMMAND_RECEIVERS.contains(
                    call.getObjectExpression().getType().getName())) {
                return false;
            }
        }
        return true;
    }

    private static String getProperty(String key, String defaultValue) {
        try {
            Environment environment = SpringUtil.getBean(Environment.class);
            String value = environment.getProperty(key);
            return StringUtils.isBlank(value) ? defaultValue : value;
        } catch (Exception e) {
            return defaultValue;
        }
    }

}
