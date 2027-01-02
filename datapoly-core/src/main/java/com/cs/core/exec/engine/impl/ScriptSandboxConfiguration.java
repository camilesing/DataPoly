// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine.impl;

import cn.hutool.extra.spring.SpringUtil;
import groovy.lang.*;
import groovy.transform.ThreadInterrupt;
import org.apache.commons.lang3.StringUtils;
import org.codehaus.groovy.ast.ASTNode;
import org.codehaus.groovy.ast.AnnotationNode;
import org.codehaus.groovy.ast.ClassNode;
import org.codehaus.groovy.ast.CodeVisitorSupport;
import org.codehaus.groovy.ast.ImportNode;
import org.codehaus.groovy.ast.FieldNode;
import org.codehaus.groovy.ast.MethodNode;
import org.codehaus.groovy.ast.ModuleNode;
import org.codehaus.groovy.ast.Parameter;
import org.codehaus.groovy.ast.stmt.ForStatement;
import org.codehaus.groovy.classgen.GeneratorContext;
import org.codehaus.groovy.control.CompilePhase;
import org.codehaus.groovy.control.CompilationFailedException;
import org.codehaus.groovy.control.CompilerConfiguration;
import org.codehaus.groovy.control.SourceUnit;
import org.codehaus.groovy.control.customizers.*;
import org.codehaus.groovy.ast.expr.*;
import org.springframework.core.env.Environment;

import java.util.*;

/**
 * Groovy script sandbox (S1), shared by manager and executor: an explicit allowlist of what a script may name plus
 * name checks on what it may call, enforced at compile time through {@link SecureASTCustomizer} (import allowlists,
 * receivers blacklist, the {@link #isExpressionAuthorized} checker and an annotation guard) and at runtime through
 * metaclass guards on command execution and reflection for the dynamic receivers a static check cannot type.
 * Anything the allowlists do not name is refused: OS commands, files, network, reflection, the Spring container, the
 * Groovy meta protocol and the JDK process/thread/module entry points are all out of reach of a script.
 *
 * <p>Can be disabled entirely via {@code datapoly.executor.script.sandbox-enabled=false} (escape hatch).
 *
 * <p>The compiler configuration is built once and shared by every shell and compiler loader; a compile-time refusal
 * is a {@link SandboxRejection} that carries the position of the refused node for {@link ScriptCompiler}.
 */
public final class ScriptSandboxConfiguration {

    /** The switch of the compile-time allowlist; public for the startup notice of the executor. */
    public static final String SANDBOX_ENABLED_KEY = "datapoly.executor.script.sandbox-enabled";
    private static final String KEY_TIMEOUT_SECONDS = "datapoly.executor.script.timeout-seconds";
    private static final boolean DEFAULT_SANDBOX_ENABLED = true;
    private static final long DEFAULT_TIMEOUT_SECONDS = 60L;

    private static volatile Boolean sandboxEnabled;
    private static volatile Long timeoutSeconds;

    /**
     * The sandbox's compiler configuration, built on first use and shared afterwards: nothing mutates it once built,
     * the compilation unit only reads it, and the customizers it carries ({@link SecureASTCustomizer}, the annotation
     * guard) keep no state between compilations.
     */
    private static volatile CompilerConfiguration compilerConfiguration;

    private static volatile boolean runtimeCommandGuardInstalled = false;

    /** The module under examination: the annotation visitor runs per source unit and resolves bare names through its imports. */
    private static final ThreadLocal<ModuleNode> currentModule = new ThreadLocal<>();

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
     * Packages a script may name explicitly (import, class literal, {@code new}, cast, static call owner, declared type).
     * Everything else — io/nio/net/sql/concurrent/logging, javax, spring, hutool, the Groovy runtime plumbing — is refused
     * by omission, so a new library on the classpath does not widen the sandbox. {@code groovy.lang} is in because range,
     * GString and closure literals are typed with it; its dangerous members are on {@link #DISALLOWED_CLASS_TYPES}.
     */
    private static final Set<String> ALLOWED_PACKAGES = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
            "java.lang",
            "java.util",
            "java.util.regex",
            "java.util.stream",
            "java.util.function",
            "java.math",
            "java.text",
            "java.time",
            "java.time.chrono",
            "java.time.format",
            "java.time.temporal",
            "java.time.zone",
            "groovy.lang",
            "groovy.transform")));

    /** Static members a script may import: {@code Math} and whatever lives in the data packages above. */
    private static final List<String> ALLOWED_STATIC_STAR_IMPORTS = Collections.unmodifiableList(Arrays.asList(
            "java.lang.Math", "java.util.", "java.math.", "java.text.", "java.time."));

    /** Primitive type names as Groovy's AST spells them: literals, casts and arrays produce them as receiver types. */
    private static final Set<String> PRIMITIVE_TYPES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "boolean", "byte", "short", "int", "long", "char", "float", "double", "void")));

    /**
     * Types scripts must not reference (matched by fully qualified name, inner classes included), on top of the package
     * allowlist: the entry points that stay dangerous even where the package is allowed, and the documented face of the
     * classes outside it (they also feed the receivers blacklist, a second layer under the expression checker).
     */
    private static final Set<String> DISALLOWED_CLASS_TYPES = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList(
                    // JVM dangerous entry points
                    "java.lang.System",
                    "java.lang.Runtime",
                    "java.lang.ProcessBuilder",
                    "java.lang.Process",
                    "java.lang.ProcessHandle",
                    "java.lang.Class",
                    "java.lang.ClassLoader",
                    "java.lang.ClassValue",
                    "java.lang.Compiler",
                    "java.lang.SecurityManager",
                    "java.lang.Thread",
                    "java.lang.ThreadGroup",
                    "java.lang.ThreadLocal",
                    "java.lang.Module",
                    "java.lang.ModuleLayer",
                    "java.lang.StackWalker",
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
                    // JDK helpers inside allowed packages that spawn threads, open files or walk the classpath
                    "java.util.ServiceLoader",
                    "java.util.Timer",
                    "java.util.TimerTask",
                    "java.util.Formatter",
                    // Script engines / dynamic class loading (every entry point that can spawn unsandboxed nested scripts)
                    "javax.script.ScriptEngineManager",
                    "javax.script.ScriptEngine",
                    "groovy.lang.GroovyShell",
                    "groovy.lang.GroovyClassLoader",
                    "groovy.lang.Script",
                    "groovy.lang.Binding",
                    "groovy.lang.GroovyCodeSource",
                    "groovy.lang.GroovyResourceLoader",
                    "groovy.util.Eval",
                    "groovy.ui.Console",
                    "groovy.text.SimpleTemplateEngine",
                    "groovy.text.GStringTemplateEngine",
                    "groovy.text.StreamingTemplateEngine",
                    "groovy.text.XmlTemplateEngine",
                    "org.codehaus.groovy.runtime.InvokerHelper",
                    "sun.misc.Unsafe",
                    "groovy.grape.Grape",
                    // Groovy meta protocol: a handle on the registry or a metaclass lets a script strip the runtime guards
                    "groovy.lang.GroovySystem",
                    "groovy.lang.MetaClassRegistry",
                    "groovy.lang.MetaClassRegistryImpl",
                    "groovy.lang.MetaClass",
                    "groovy.lang.MetaClassImpl",
                    "groovy.lang.ExpandoMetaClass",
                    "groovy.lang.MetaMethod",
                    "groovy.lang.MetaProperty",
                    "groovy.lang.MetaBeanProperty",
                    "groovy.lang.MetaFieldProperty",
                    "groovy.lang.Reference",
                    "groovy.lang.GroovyObjectSupport",
                    // Static plumbing of the Groovy runtime: execute/getText/pipeTo and the file/network helpers
                    "org.codehaus.groovy.runtime.ProcessGroovyMethods",
                    "org.codehaus.groovy.runtime.DefaultGroovyMethods",
                    "org.codehaus.groovy.runtime.StringGroovyMethods",
                    "org.codehaus.groovy.runtime.ResourceGroovyMethods",
                    "org.codehaus.groovy.runtime.IOGroovyMethods",
                    "org.codehaus.groovy.runtime.NioExtensions",
                    // Annotations whose transforms run code at compile time (ASTTest closures, type-checking extension scripts)
                    "groovy.transform.ASTTest",
                    "groovy.transform.TypeChecked",
                    "groovy.transform.CompileStatic",
                    // Hutool helpers: commands, files, the Spring container, reflection, class loading, raw HTTP
                    "cn.hutool.core.util.RuntimeUtil",
                    "cn.hutool.core.util.ProcessUtil",
                    "cn.hutool.core.util.ReflectUtil",
                    "cn.hutool.core.util.ClassLoaderUtil",
                    "cn.hutool.core.io.FileUtil",
                    "cn.hutool.core.io.IoUtil",
                    "cn.hutool.extra.spring.SpringUtil",
                    "cn.hutool.http.HttpUtil",
                    "cn.hutool.http.HttpRequest",
                    "cn.hutool.system.RuntimeUtil")));

    /**
     * Annotations a script may carry. Everything else is refused at CONVERSION, before any transform runs:
     * {@code @ASTTest} executes its closure while compiling, outside the reach of the expression checker.
     * The {@code @Log} family is deliberately absent: it adds a {@code log} field that shadows the log module.
     */
    private static final Set<String> ALLOWED_ANNOTATION_TYPES = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
            "java.lang.Deprecated", "java.lang.Override", "java.lang.SafeVarargs", "java.lang.SuppressWarnings",
            "java.lang.FunctionalInterface",
            "java.lang.annotation.Documented", "java.lang.annotation.Inherited", "java.lang.annotation.Repeatable",
            "java.lang.annotation.Retention", "java.lang.annotation.Target",
            "groovy.lang.Delegate", "groovy.lang.DelegatesTo", "groovy.lang.Lazy",
            "groovy.transform.Field", "groovy.transform.BaseScript",
            "groovy.transform.Canonical", "groovy.transform.EqualsAndHashCode", "groovy.transform.ToString",
            "groovy.transform.TupleConstructor", "groovy.transform.MapConstructor", "groovy.transform.InheritConstructors",
            "groovy.transform.Immutable", "groovy.transform.ImmutableOptions", "groovy.transform.PropertyOptions",
            "groovy.transform.Singleton", "groovy.transform.Lazy", "groovy.transform.Newify", "groovy.transform.Memoized",
            "groovy.transform.IndexedProperty", "groovy.transform.ListenerFor", "groovy.transform.PackageScope",
            "groovy.transform.VisibilityOptions", "groovy.transform.AutoClone", "groovy.transform.AutoExternalize",
            "groovy.transform.ExternalizeMethods", "groovy.transform.Synchronized",
            "groovy.transform.WithReadLock", "groovy.transform.WithWriteLock")));

    /**
     * Method names forbidden whatever the receiver: reflection entry points, the Groovy meta protocol (handles on the
     * metaclass let a script strip the runtime guards), nested unsandboxed scripts and the URL/process plumbing of
     * DefaultGroovyMethods. A def/Object receiver cannot be typed, so these are refused by name alone.
     */
    private static final Set<String> DISALLOWED_METHOD_NAMES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            // reflection
            "forName", "loadClass", "getClass", "getClassLoader", "getResource", "getResourceAsStream",
            "getMethod", "getDeclaredMethod", "getMethods", "getDeclaredMethods",
            "getConstructor", "getDeclaredConstructor", "getConstructors", "getDeclaredConstructors",
            "getField", "getDeclaredField", "getFields", "getDeclaredFields", "newInstance", "getProtectionDomain",
            // Groovy meta protocol
            "metaClass", "getMetaClass", "setMetaClass", "getMetaPropertyValues",
            "invokeMethod", "getProperty", "setProperty", "getProperties", "setProperties",
            "mixin", "dump", "inspect",
            "registerInstanceMethod", "registerStaticMethod", "registerBeanProperty", "registerStaticProperty",
            "registerConstructorMethod", "addMetaMethod", "addNewInstanceMethod", "addNewStaticMethod",
            "addMetaBeanProperty", "modifyMetaMethod", "define",
            // nested unsandboxed scripts, URL/URI handles
            "evaluate", "toURL", "toURI",
            // process plumbing of DefaultGroovyMethods/ProcessGroovyMethods
            "pipeTo", "consumeProcessOutput", "consumeProcessErrorStream", "waitForProcessOutput", "waitForOrKill",
            "closeStreams")));

    /**
     * Process-related methods that are only forbidden on the receivers DefaultGroovyMethods offers them on: {@code execute}
     * is also the http module's call, {@code getText} a common getter, so they cannot be refused by name alone.
     */
    private static final Set<String> DISALLOWED_PROCESS_METHODS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("execute", "exec", "getText")));

    /** Receivers of {@link #DISALLOWED_PROCESS_METHODS}; array receivers are unwrapped to their component type first. */
    private static final Set<String> DISALLOWED_COMMAND_RECEIVERS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "java.lang.String",
                    "java.lang.CharSequence",
                    "groovy.lang.GString",
                    "java.lang.StringBuffer",
                    "java.lang.StringBuilder",
                    "java.util.List",
                    "java.util.Collection",
                    "java.util.ArrayList",
                    "java.util.LinkedList",
                    "java.util.Vector",
                    "java.util.Stack",
                    "java.util.Arrays$ArrayList",
                    "java.util.concurrent.CopyOnWriteArrayList",
                    "java.lang.Process",
                    "java.lang.ProcessBuilder")));

    /**
     * Properties forbidden whatever the receiver: {@code class}/{@code metaClass} hand out a Class or metaclass handle that
     * bypasses the type checks (also refused as bare identifiers, which resolve against the delegate inside {@code with {}}).
     * A map key of the same name is still reachable as {@code map['class']}.
     */
    private static final Set<String> DISALLOWED_PROPERTY_NAMES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "class", "metaClass", "classLoader", "protectionDomain", "metaPropertyValues")));

    /**
     * Groovy's default imports: at CONVERSION the parser has resolved annotations reached through an explicit import but
     * leaves default-imported ones as bare names ({@code @Field}), so those are resolved against the classpath.
     */
    private static final List<String> DEFAULT_IMPORT_PACKAGES = Collections.unmodifiableList(Arrays.asList(
            "java.lang", "java.util", "java.io", "java.net", "groovy.lang", "groovy.util", "groovy.transform"));

    /** Walks statements and closures collecting the annotations the expression checker sees too late (CONVERSION vs CANONICALIZATION). */
    private static final CodeVisitorSupport ANNOTATION_VISITOR = new CodeVisitorSupport() {
        @Override
        public void visitDeclarationExpression(DeclarationExpression expression) {
            assertAnnotationsAllowed(expression.getAnnotations(), expression.getText(), currentModule.get(), expression);
            super.visitDeclarationExpression(expression);
        }

        @Override
        public void visitClosureExpression(ClosureExpression expression) {
            if (null != expression.getParameters()) {
                for (Parameter parameter : expression.getParameters()) {
                    assertAnnotationsAllowed(parameter.getAnnotations(), expression.getText(), currentModule.get(), expression);
                }
            }
            super.visitClosureExpression(expression);
        }

        @Override
        public void visitForLoop(ForStatement forLoop) {
            if (null != forLoop.getVariable()) {
                assertAnnotationsAllowed(forLoop.getVariable().getAnnotations(), forLoop.getText(), currentModule.get(), forLoop);
            }
            super.visitForLoop(forLoop);
        }
    };

    private ScriptSandboxConfiguration() {
        throw new IllegalStateException("Utility class");
    }

    public static boolean isSandboxEnabled() {
        if (null == sandboxEnabled) {
            synchronized (ScriptSandboxConfiguration.class) {
                if (null == sandboxEnabled) {
                    sandboxEnabled = Boolean.parseBoolean(
                            getProperty(SANDBOX_ENABLED_KEY, String.valueOf(DEFAULT_SANDBOX_ENABLED)));
                }
            }
        }
        return sandboxEnabled;
    }

    /**
     * The switch read from the given environment — for the startup notice a service logs before any script runs
     * ({@code ScriptSandboxNotice} of the executor), which must not depend on the context being reachable
     * through SpringUtil yet. The same key and default as {@link #isSandboxEnabled()}.
     */
    public static boolean isSandboxEnabled(Environment environment) {
        return environment.getProperty(SANDBOX_ENABLED_KEY, Boolean.class, DEFAULT_SANDBOX_ENABLED);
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
        return createGroovyShell(binding, false);
    }

    /**
     * Same, or a shell whose compilation instruments every statement with {@code __dp.step(line)} for a debug
     * run ({@link DebugStepTransformation}); the caller then has to bind a {@link DebugHook} under {@code __dp}.
     */
    public static GroovyShell createGroovyShell(Binding binding, boolean debug) {
        if (!isSandboxEnabled()) {
            return new GroovyShell(binding, debug ? debugCompilerConfiguration() : new CompilerConfiguration());
        }
        installRuntimeGuards();
        return new GroovyShell(binding, debug ? debugCompilerConfiguration() : compilerConfiguration());
    }

    /**
     * A class loader that compiles under the configuration and the parent {@link #createGroovyShell} builds its
     * shells on, for callers that only compile ({@link ScriptCompiler}). The runtime guards are not installed: no
     * script code runs at compile time, the annotation guard having refused the transforms that would at CONVERSION.
     */
    static GroovyClassLoader createGroovyClassLoader() {
        return createGroovyClassLoader(false);
    }

    /**
     * Same, or a loader whose compilation instruments every statement with {@code __dp.step(line)} — the debug
     * compilation of {@link ScriptCompiler#compile(String, boolean)}, kept in its own cache by the caller.
     */
    static GroovyClassLoader createGroovyClassLoader(boolean debug) {
        if (!isSandboxEnabled()) {
            return new GroovyClassLoader(GroovyShell.class.getClassLoader(),
                    debug ? debugCompilerConfiguration() : new CompilerConfiguration());
        }
        return new GroovyClassLoader(GroovyShell.class.getClassLoader(),
                debug ? debugCompilerConfiguration() : compilerConfiguration());
    }

    /** The shared configuration, built on first use behind the same double-checked lock as the flags above. */
    static CompilerConfiguration compilerConfiguration() {
        if (null == compilerConfiguration) {
            synchronized (ScriptSandboxConfiguration.class) {
                if (null == compilerConfiguration) {
                    compilerConfiguration = buildCompilerConfiguration();
                }
            }
        }
        return compilerConfiguration;
    }

    private static volatile CompilerConfiguration debugCompilerConfiguration;

    /**
     * The debug compilation's configuration: the production one with {@link DebugStepTransformation} between the
     * annotation guard and the sandbox checks — the guard first, so a transform with compile-time side effects
     * never runs; the sandbox's checks last, so they see the AST as the step calls leave it (a call on a receiver
     * of the unknown type {@code __dp}, which no rule refuses). Its own singleton, never the production one:
     * a configuration is immutable once built, and a production compile must carry no step call.
     */
    static CompilerConfiguration debugCompilerConfiguration() {
        if (null == debugCompilerConfiguration) {
            synchronized (ScriptSandboxConfiguration.class) {
                if (null == debugCompilerConfiguration) {
                    debugCompilerConfiguration = buildDebugCompilerConfiguration();
                }
            }
        }
        return debugCompilerConfiguration;
    }

    private static CompilerConfiguration buildDebugCompilerConfiguration() {
        return buildCompilerConfiguration(true);
    }

    /** The runtime metaclass guards an executing script runs under; the shells install them, so does a cached class. */
    static void installRuntimeGuards() {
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
        return buildCompilerConfiguration(false);
    }

    /**
     * @param debug whether {@link DebugStepTransformation} joins between the annotation guard and the sandbox
     *             checks — the debug compilation's configuration, never the production one
     */
    private static CompilerConfiguration buildCompilerConfiguration(boolean debug) {
        SecureASTCustomizer secureCustomizer = new SecureASTCustomizer();
        // imports are allowlisted: an import outside the allowed packages is refused at the import statement already
        secureCustomizer.setAllowedStarImports(new ArrayList<>(ALLOWED_PACKAGES));
        secureCustomizer.setAllowedStaticImports(new ArrayList<>());
        secureCustomizer.setAllowedStaticStarImports(new ArrayList<>(ALLOWED_STATIC_STAR_IMPORTS));
        // second layer under the expression checker for class-literal receivers and static call owners. InvokerHelper is
        // left out: the compiler's own main() calls InvokerHelper.runScript when the module declares more than the script
        // class, the expression checker lets exactly that generated call (no source position) through and refuses every
        // user-written reference to the type
        List<String> receiversBlacklist = new ArrayList<>(DISALLOWED_CLASS_TYPES);
        receiversBlacklist.remove("org.codehaus.groovy.runtime.InvokerHelper");
        secureCustomizer.setReceiversBlackList(receiversBlacklist);
        // the customizer's own indirect import check stays off: applied to every receiver it rejects primitives
        // (1.toString()) and generic type parameters, so the receiver rule lives in the expression checker instead
        secureCustomizer.addExpressionCheckers(ScriptSandboxConfiguration::isExpressionAuthorized);

        CompilerConfiguration configuration = new CompilerConfiguration();
        // the annotation guard runs first and at CONVERSION: @ASTTest executes code while compiling; the SecureASTCustomizer
        // checks run right after the semantic analysis through SandboxCustomizer, see there
        if (debug) {
            // after the guard (it has refused the transforms that run code while compiling), before the checks
            // (they see the AST as the step calls leave it)
            configuration.addCompilationCustomizers(new AnnotationGuard(), new DebugStepTransformation(),
                    new SandboxCustomizer(secureCustomizer));
        } else {
            configuration.addCompilationCustomizers(new AnnotationGuard(), new SandboxCustomizer(secureCustomizer));
        }
        // Make loops/method bodies respond to thread interruption so Future.cancel(true) works on infinite-loop scripts
        configuration.addCompilationCustomizers(
                new ASTTransformationCustomizer(ThreadInterrupt.class));
        // Disable @Grab dynamic dependency fetching
        configuration.setDisabledGlobalASTTransformations(
                new HashSet<>(Arrays.asList("groovy.grape.GrabAnnotationTransformation")));
        return configuration;
    }

    /**
     * Runs the {@link SecureASTCustomizer} checks at the end of the semantic analysis instead of at CANONICALIZATION, the
     * phase it registers for by default. Types and imports are resolved by then, which is all the checks need, while the
     * code the allowed AST transformations generate at CANONICALIZATION ({@code @ToString} & co. call Groovy runtime
     * helpers that are not on the allowlist) is not user code and must not meet the checker.
     */
    private static final class SandboxCustomizer extends CompilationCustomizer {

        private final SecureASTCustomizer delegate;

        private SandboxCustomizer(SecureASTCustomizer delegate) {
            super(CompilePhase.SEMANTIC_ANALYSIS);
            this.delegate = delegate;
        }

        @Override
        public void call(SourceUnit source, GeneratorContext context, ClassNode classNode) throws CompilationFailedException {
            delegate.call(source, context, classNode);
        }
    }

    /**
     * Refuses annotations outside {@link #ALLOWED_ANNOTATION_TYPES} on packages, classes, members, parameters and local
     * declarations at CONVERSION — the phase before any AST transformation runs, so a transform with compile-time side
     * effects never gets to run. The expression checker repeats the check on annotated expressions it visits.
     */
    private static final class AnnotationGuard extends CompilationCustomizer {

        private AnnotationGuard() {
            super(CompilePhase.CONVERSION);
        }

        @Override
        public void call(SourceUnit source, GeneratorContext context, ClassNode classNode) {
            ModuleNode module = source.getAST();
            currentModule.set(module);
            try {
                check(module, classNode);
            } finally {
                currentModule.remove();
            }
        }

        private void check(ModuleNode module, ClassNode classNode) {
            if (null != module.getPackage()) {
                assertAnnotationsAllowed(module.getPackage().getAnnotations(), "package " + module.getPackageName(), module,
                    module.getPackage());
            }
            // the customizer runs once per class of the module; which call carries the script class is not specified,
            // so the script body is walked on each call (idempotent) and the class members of the node at hand only
            module.getStatementBlock().visit(ANNOTATION_VISITOR);
            assertAnnotationsAllowed(classNode.getAnnotations(), classNode.getName(), module, classNode);
            // declared members only: inherited JDK methods carry @IntrinsicCandidate and friends from the runtime image
            for (MethodNode method : classNode.getMethods()) {
                if (method.getDeclaringClass() != classNode) {
                    continue;
                }
                String where = classNode.getName() + "." + method.getName();
                assertAnnotationsAllowed(method.getAnnotations(), where, module, method);
                for (Parameter parameter : method.getParameters()) {
                    assertAnnotationsAllowed(parameter.getAnnotations(), where, module, parameter);
                }
                if (null != method.getCode()) {
                    method.getCode().visit(ANNOTATION_VISITOR);
                }
            }
            for (FieldNode field : classNode.getFields()) {
                assertAnnotationsAllowed(field.getAnnotations(), classNode.getName() + "." + field.getName(), module, field);
            }
        }
    }

    /**
     * Entry point of the expression checker: {@link #checkExpression}, with a refusal placed at the refused
     * expression, which the compiler's error collector would not record.
     */
    static boolean isExpressionAuthorized(Expression expression) {
        try {
            return checkExpression(expression);
        } catch (SandboxRejection rejection) {
            throw rejection.at(expression);
        }
    }

    /**
     * The compile-time rule set, run for every expression of the script. Throws rather than returning false so the
     * compile error names what was refused. Order matters: AttributeExpression extends PropertyExpression.
     */
    private static boolean checkExpression(Expression expression) {
        if (expression instanceof MethodPointerExpression) {
            // also covers the :: method reference
            throw rejected("method pointer", expression.getText());
        }
        if (expression instanceof AttributeExpression) {
            // x.@field: behind the getters and the env allowlist (env.@environment)
            throw rejected("field access", expression.getText());
        }
        assertAnnotationsAllowed(expression.getAnnotations(), expression.getText(), null, expression);
        if (expression instanceof DeclarationExpression) {
            // left side is a TupleExpression for a multi-declaration; its variables are visited on their own
            if (((DeclarationExpression) expression).getLeftExpression() instanceof VariableExpression) {
                assertExplicitTypeAllowed("declared type", ((DeclarationExpression) expression).getVariableExpression().getType(),
                        expression.getText());
            }
        } else if (expression instanceof ClosureExpression) {
            if (null != ((ClosureExpression) expression).getParameters()) {
                for (Parameter parameter : ((ClosureExpression) expression).getParameters()) {
                    assertExplicitTypeAllowed("closure parameter type", parameter.getType(), expression.getText());
                }
            }
        } else if (expression instanceof ClassExpression
                || expression instanceof ConstructorCallExpression
                || expression instanceof CastExpression) {
            // class literals (Foo, Foo.class, instanceof/case types), new Foo(), (Foo) x / x as Foo
            assertExplicitTypeAllowed("type", expression.getType(), expression.getText());
        } else if (expression instanceof StaticMethodCallExpression) {
            StaticMethodCallExpression call = (StaticMethodCallExpression) expression;
            if (isCompilerGeneratedRunScript(call)) {
                // the entry point the compiler writes into main() when the module declares more than the script class:
                // it has no source position, a user-written call to the same method does
                return true;
            }
            assertExplicitTypeAllowed("type", call.getOwnerType(), expression.getText());
            assertMethodNameAllowed(call.getMethod(), call.getOwnerType(), expression.getText());
        } else if (expression instanceof VariableExpression) {
            VariableExpression variable = (VariableExpression) expression;
            // a bare metaClass/classLoader resolves against the delegate inside with { } and yields the handle the property rule refuses
            if (DISALLOWED_PROPERTY_NAMES.contains(variable.getName())) {
                throw rejected("identifier", variable.getName());
            }
            // catch parameters and references to declared variables carry their declared type
            assertReceiverTypeAllowed(variable.getType(), expression.getText());
        } else if (expression instanceof FieldExpression) {
            assertReceiverTypeAllowed(expression.getType(), expression.getText());
        } else if (expression instanceof MethodCallExpression) {
            MethodCallExpression call = (MethodCallExpression) expression;
            String methodName = call.getMethodAsString();
            if (null == methodName) {
                // Dynamic (GString) method names cannot be checked statically — fail closed
                throw rejected("dynamic method name", expression.getText());
            }
            ClassNode receiver = unwrapArray(call.getObjectExpression().getType());
            assertReceiverTypeAllowed(receiver, expression.getText());
            assertMethodNameAllowed(methodName, receiver, expression.getText());
        } else if (expression instanceof PropertyExpression) {
            PropertyExpression property = (PropertyExpression) expression;
            String propertyName = property.getPropertyAsString();
            if (null == propertyName) {
                // Dynamic (GString) property names cannot be checked statically — fail closed
                throw rejected("dynamic property name", expression.getText());
            }
            ClassNode receiver = unwrapArray(property.getObjectExpression().getType());
            assertReceiverTypeAllowed(receiver, expression.getText());
            if (DISALLOWED_PROPERTY_NAMES.contains(propertyName)) {
                throw rejected("property", expression.getText());
            }
        }
        return true;
    }

    /**
     * A type the script names explicitly must be primitive or come from an allowed package and not be on the deny list.
     * A default-package name is a class the script declares itself (helper classes) or a generic type parameter: the
     * semantic analysis already refused unresolvable names, and no library on the runtime classpath is unpackaged.
     */
    private static void assertExplicitTypeAllowed(String kind, ClassNode type, String text) {
        String name = unwrapArray(type).getName();
        if (PRIMITIVE_TYPES.contains(name) || name.indexOf('.') < 0) {
            return;
        }
        if (isDenyListed(name) || !ALLOWED_PACKAGES.contains(packageOf(name))) {
            throw rejected(kind, text);
        }
    }

    /**
     * The compile-time type of a value a member is called on. Object and primitives are the dynamic surface the name rules
     * cover; a default-package name is a script-declared class or a generic type parameter.
     */
    private static void assertReceiverTypeAllowed(ClassNode type, String text) {
        String name = unwrapArray(type).getName();
        if (PRIMITIVE_TYPES.contains(name) || "java.lang.Object".equals(name)) {
            return;
        }
        if (isDenyListed(name) || (name.indexOf('.') >= 0 && !ALLOWED_PACKAGES.contains(packageOf(name)))) {
            throw rejected("receiver type " + name, text);
        }
    }

    private static void assertMethodNameAllowed(String methodName, ClassNode receiver, String text) {
        if (DISALLOWED_METHOD_NAMES.contains(methodName)
                || (DISALLOWED_PROCESS_METHODS.contains(methodName)
                && DISALLOWED_COMMAND_RECEIVERS.contains(receiver.getName()))) {
            throw rejected("method", text);
        }
    }

    private static boolean isCompilerGeneratedRunScript(StaticMethodCallExpression call) {
        return call.getLineNumber() < 0
                && "runScript".equals(call.getMethod())
                && "org.codehaus.groovy.runtime.InvokerHelper".equals(call.getOwnerType().getName());
    }

    /**
     * @param fallback the node the annotation sits on, for the position of the refusal when the annotation node has none
     */
    private static void assertAnnotationsAllowed(List<AnnotationNode> annotations, String where, ModuleNode module,
                                                 ASTNode fallback) {
        if (null == annotations) {
            return;
        }
        for (AnnotationNode annotation : annotations) {
            String name = resolvedAnnotationName(annotation, module);
            if (!ALLOWED_ANNOTATION_TYPES.contains(name)) {
                throw rejected("annotation", name + " on " + where).at(annotation, fallback);
            }
        }
    }

    /**
     * The fully qualified annotation type: resolved names are taken as they are; a bare name goes through the module's
     * explicit imports and then the default-import packages. A name that resolves nowhere is reported by the semantic
     * analysis and fails the allowlist here all the same.
     */
    private static String resolvedAnnotationName(AnnotationNode annotation, ModuleNode module) {
        String name = annotation.getClassNode().getName();
        if (name.indexOf('.') >= 0) {
            return name;
        }
        if (null != module) {
            for (ImportNode importNode : module.getImports()) {
                if (name.equals(importNode.getAlias())) {
                    return importNode.getClassName();
                }
            }
        }
        for (String packageName : DEFAULT_IMPORT_PACKAGES) {
            String candidate = packageName + "." + name;
            if (isLoadable(candidate)) {
                return candidate;
            }
        }
        return name;
    }

    private static boolean isLoadable(String className) {
        try {
            Class.forName(className, false, ScriptSandboxConfiguration.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError notThere) {
            return false;
        }
    }

    /** The packages a script may name, for the editor's class completion (ScriptClassCatalog): the one list. */
    static Set<String> allowedPackages() {
        return ALLOWED_PACKAGES;
    }

    /** Whether a type is on the deny list (matched by name, inner classes included), for the completion's filter. */
    static boolean isTypeNameDenied(String className) {
        return isDenyListed(className);
    }

    /** Whether a method name is refused whatever the receiver, for the completion's member filter. */
    static boolean isMethodNameRefused(String methodName) {
        return DISALLOWED_METHOD_NAMES.contains(methodName);
    }

    private static boolean isDenyListed(String className) {
        for (String denied : DISALLOWED_CLASS_TYPES) {
            if (className.equals(denied) || className.startsWith(denied + "$")) {
                return true;
            }
        }
        return false;
    }

    /** Arrays are unwrapped like SecureASTCustomizer does: [Ljava.lang.String; is checked as java.lang.String, [I as int. */
    private static ClassNode unwrapArray(ClassNode type) {
        ClassNode component = type;
        while (null != component && component.isArray()) {
            component = component.getComponentType();
        }
        return null == component ? type : component;
    }

    private static String packageOf(String className) {
        int dot = className.lastIndexOf('.');
        return dot < 0 ? "" : className.substring(0, dot);
    }

    private static SandboxRejection rejected(String what, String text) {
        return new SandboxRejection("Script sandbox rejected " + what + " [" + text
                + "]: only the script modules and the allowed JDK/Groovy types are available to scripts");
    }

    /**
     * A compile-time refusal. A {@link SecurityException}, so the compiler takes it as a general error and the
     * published text stays what the tests and the docs read off the stack trace
     * ({@code java.lang.SecurityException: Script sandbox rejected ...}). The position of the refused node rides
     * along: the compiler's error collector keeps the exception but not where in the script it was thrown.
     */
    static final class SandboxRejection extends SecurityException {

        private final int line;
        private final int column;

        SandboxRejection(String message) {
            this(message, 0, 0);
        }

        private SandboxRejection(String message, int line, int column) {
            super(message);
            this.line = line;
            this.column = column;
        }

        /** 1-based; 0 when the refusing check had no node to place it at. */
        int line() {
            return line;
        }

        /** 1-based; 0 when the refusing check had no node to place it at. */
        int column() {
            return column;
        }

        /** This refusal placed at the first node that carries a source position; one already placed keeps it. */
        SandboxRejection at(ASTNode... nodes) {
            if (line > 0) {
                return this;
            }
            for (ASTNode node : nodes) {
                if (null != node && node.getLineNumber() > 0) {
                    return new SandboxRejection(getMessage(), node.getLineNumber(), node.getColumnNumber());
                }
            }
            return this;
        }

        /** Names {@code java.lang.SecurityException} whatever this class is called: the published text, see the class comment. */
        @Override
        public String toString() {
            return "java.lang.SecurityException: " + getLocalizedMessage();
        }
    }

    /** The property as an int: the default when blank or not a number. */
    static int intProperty(String key, int defaultValue) {
        String value = getProperty(key, String.valueOf(defaultValue));
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /** A configuration value of the Environment, or the default: the one reader the script engine's settings share (public for the registry of the script functions, outside this package). */
    public static String getProperty(String key, String defaultValue) {
        try {
            Environment environment = SpringUtil.getBean(Environment.class);
            String value = environment.getProperty(key);
            return StringUtils.isBlank(value) ? defaultValue : value;
        } catch (Exception e) {
            return defaultValue;
        }
    }

}
