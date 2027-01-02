// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine.impl;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * The classes a script may name, for the editor's completion (C1, decision ⑥ A): the public classes of the
 * sandbox's allowed packages, enumerated once per package from the runtime image ({@code jrt:/}) or the
 * classpath, and the public members of one of them by reflection. Reads the same three lists the sandbox
 * checks against — {@link ScriptSandboxConfiguration#allowedPackages}, {@link ScriptSandboxConfiguration
 * #isTypeNameDenied}, {@link ScriptSandboxConfiguration#isMethodNameRefused} — so what the editor proposes is
 * exactly what compiles; nothing here executes a script, and the names of refused members are left out rather
 * shown struck through. A host adds classes of its own through {@code datapoly.script.completion.extra-classes}
 * (comma-separated, fully qualified): they are listed and their members shown, whether or not the sandbox
 * admits them — the host vouches for them.
 */
public final class ScriptClassCatalog {

    /** {@code datapoly.script.completion.extra-classes}: fully qualified names a host adds to the catalog. */
    static final String KEY_EXTRA_CLASSES = "datapoly.script.completion.extra-classes";

    /** One class the editor may propose: its simple name for the list, its full name to import. */
    public static final class ClassEntry {

        private final String name;
        private final String fullName;

        ClassEntry(String name, String fullName) {
            this.name = name;
            this.fullName = fullName;
        }

        public String getName() {
            return name;
        }

        public String getFullName() {
            return fullName;
        }
    }

    /** One member of a class: a constructor, a method or a field, as the editor shows it. */
    public static final class MemberEntry {

        private final String kind;
        private final String name;
        private final String signature;
        private final String returnType;
        private final boolean staticMember;

        MemberEntry(String kind, String name, String signature, String returnType, boolean staticMember) {
            this.kind = kind;
            this.name = name;
            this.signature = signature;
            this.returnType = returnType;
            this.staticMember = staticMember;
        }

        public String getKind() {
            return kind;
        }

        public String getName() {
            return name;
        }

        public String getSignature() {
            return signature;
        }

        public String getReturnType() {
            return returnType;
        }

        public boolean isStaticMember() {
            return staticMember;
        }
    }

    /** The classes of a class: its members and what it declares. */
    public static final class ClassDoc {

        private final String fullName;
        private final List<MemberEntry> constructors;
        private final List<MemberEntry> methods;
        private final List<MemberEntry> fields;

        ClassDoc(String fullName, List<MemberEntry> constructors, List<MemberEntry> methods, List<MemberEntry> fields) {
            this.fullName = fullName;
            this.constructors = constructors;
            this.methods = methods;
            this.fields = fields;
        }

        public String getFullName() {
            return fullName;
        }

        public List<MemberEntry> getConstructors() {
            return constructors;
        }

        public List<MemberEntry> getMethods() {
            return methods;
        }

        public List<MemberEntry> getFields() {
            return fields;
        }
    }

    /** The package listings, once per package; cleared by a test that changes the extra classes. */
    static final ConcurrentMap<String, List<ClassEntry>> PACKAGES = new ConcurrentHashMap<>();

    private ScriptClassCatalog() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * The public classes of an allowed package (simple names, sorted), without the denied ones and the
     * nested ones. A package the sandbox does not allow is an argument error: the editor only asks for the
     * ones it saw in an import.
     */
    public static List<ClassEntry> classesIn(String packageName) {
        Set<String> allowed = ScriptSandboxConfiguration.allowedPackages();
        String pkg = null == packageName ? "" : packageName.trim();
        if (!allowed.contains(pkg)) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "script.classes.package.not.allowed", pkg);
        }
        return PACKAGES.computeIfAbsent(pkg, ScriptClassCatalog::enumerate);
    }

    private static List<ClassEntry> enumerate(String pkg) {
        Set<String> names = new TreeSet<>();
        listPackage(pkg, names);
        List<ClassEntry> entries = new ArrayList<>();
        for (String simple : names) {
            String full = pkg.isEmpty() ? simple : pkg + "." + simple;
            if (!ScriptSandboxConfiguration.isTypeNameDenied(full)) {
                entries.add(new ClassEntry(simple, full));
            }
        }
        // the host's additions of this package (the host vouches for them: listed whatever the sandbox says)
        String prefix = pkg.isEmpty() ? "" : pkg + ".";
        for (String extra : extraClasses()) {
            if (extra.startsWith(prefix) && !extra.substring(prefix.length()).contains(".") && !names.contains(extra.substring(prefix.length()))) {
                entries.add(new ClassEntry(extra.substring(prefix.length()), extra));
            }
        }
        Collections.sort(entries, (a, b) -> a.getName().compareTo(b.getName()));
        return Collections.unmodifiableList(entries);
    }

    /** The top-level class names of the package: every module of the runtime image that has it, then the classpath. */
    private static void listPackage(String pkg, Set<String> names) {
        String dir = pkg.replace('.', '/');
        try {
            ClassLoader loader = ScriptClassCatalog.class.getClassLoader();
            java.nio.file.Path modules = java.nio.file.FileSystems.getFileSystem(java.net.URI.create("jrt:/")).getPath("/modules");
            try (java.util.stream.Stream<java.nio.file.Path> moduleRoots = java.nio.file.Files.list(modules)) {
                for (java.nio.file.Path moduleRoot : (Iterable<java.nio.file.Path>) moduleRoots::iterator) {
                    java.nio.file.Path inModule = moduleRoot.resolve(dir);
                    if (java.nio.file.Files.isDirectory(inModule)) {
                        listDirectory(inModule, names);
                    }
                }
            }
            java.net.URL url = loader.getResource(dir);
            if (null != url && "file".equals(url.getProtocol())) {
                listDirectory(java.nio.file.Paths.get(java.net.URI.create(url.toString())), names);
            } else if (null != url && "jar".equals(url.getProtocol())) {
                String spec = url.toString();
                int bang = spec.indexOf('!');
                try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(java.net.URI.create(spec.substring(4, bang)).getPath())) {
                    String prefix = dir + "/";
                    java.util.Enumeration<? extends java.util.zip.ZipEntry> entries = zip.entries();
                    while (entries.hasMoreElements()) {
                        String entry = entries.nextElement().getName();
                        if (entry.startsWith(prefix) && entry.endsWith(".class")) {
                            addName(names, entry.substring(prefix.length()));
                        }
                    }
                }
            }
        } catch (java.io.IOException | RuntimeException e) {
            // a package the loader cannot list: the extra classes alone
        }
    }

    private static void listDirectory(java.nio.file.Path directory, Set<String> names) throws java.io.IOException {
        try (java.util.stream.Stream<java.nio.file.Path> files = java.nio.file.Files.list(directory)) {
            files.filter(p -> p.toString().endsWith(".class")).forEach(p -> addName(names, p.getFileName().toString()));
        }
    }

    private static void addName(Set<String> names, String fileName) {
        String simple = fileName.substring(0, fileName.length() - ".class".length());
        // a nested class (Outer$Inner), an anonymous or a module-info: not proposed
        if (!simple.contains("$") && !"module-info".equals(simple) && !simple.isEmpty()) {
            names.add(simple);
        }
    }

    /** The host's additions: fully qualified names, in the order given. */
    static List<String> extraClasses() {
        String value = ScriptSandboxConfiguration.getProperty(KEY_EXTRA_CLASSES, "");
        List<String> extra = new ArrayList<>();
        for (String name : value.split(",")) {
            if (!name.trim().isEmpty()) {
                extra.add(name.trim());
            }
        }
        return extra;
    }

    /**
     * The public members of one class the script may name: by simple name when it is unique among the allowed
     * packages (the default imports), otherwise by full name. A class outside the allowed packages the host did
     * not add, or one the sandbox denies, is an argument error. The public constructors, methods (declared and
     * inherited, the refused names left out, {@code getClass} with them) and fields, each once.
     */
    public static ClassDoc membersOf(String name) {
        String wanted = null == name ? "" : name.trim();
        if (wanted.isEmpty() || wanted.contains("$")) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "script.class.name.required");
        }
        Class<?> clazz = resolve(wanted);
        if (null == clazz) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "script.class.not.found", wanted);
        }
        boolean denied = ScriptSandboxConfiguration.isTypeNameDenied(clazz.getName());
        if (denied && !extraClasses().contains(clazz.getName())) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "script.class.not.allowed", wanted);
        }
        List<MemberEntry> constructors = new ArrayList<>();
        for (Constructor<?> constructor : clazz.getConstructors()) {
            constructors.add(new MemberEntry("constructor", clazz.getSimpleName(), signature(clazz.getSimpleName(), constructor.getParameterTypes(), null),
                    null, false));
        }
        List<MemberEntry> methods = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Class<?> type = clazz; null != type && type != Object.class; type = type.getSuperclass()) {
            for (Method method : type.getDeclaredMethods()) {
                if (!Modifier.isPublic(method.getModifiers()) || method.isSynthetic() || method.isBridge()) {
                    continue;
                }
                String key = method.getName() + signature("", method.getParameterTypes(), null);
                if (!seen.add(key)) {
                    continue;
                }
                if (ScriptSandboxConfiguration.isMethodNameRefused(method.getName()) || "getClass".equals(method.getName())) {
                    continue;
                }
                methods.add(new MemberEntry(Modifier.isStatic(method.getModifiers()) ? "static method" : "method", method.getName(),
                        signature(method.getName(), method.getParameterTypes(), method.getReturnType()),
                        method.getReturnType().getTypeName(), Modifier.isStatic(method.getModifiers())));
            }
        }
        List<MemberEntry> fields = new ArrayList<>();
        for (Class<?> type = clazz; null != type && type != Object.class; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (!Modifier.isPublic(field.getModifiers()) || field.isSynthetic()) {
                    continue;
                }
                if (ScriptSandboxConfiguration.isMethodNameRefused(field.getName())) {
                    continue;
                }
                fields.add(new MemberEntry(Modifier.isStatic(field.getModifiers()) ? "static field" : "field", field.getName(),
                        signature(field.getName(), new Class<?>[0], field.getType()), field.getType().getTypeName(),
                        Modifier.isStatic(field.getModifiers())));
            }
        }
        return new ClassDoc(clazz.getName(), Collections.unmodifiableList(constructors), Collections.unmodifiableList(methods),
                Collections.unmodifiableList(fields));
    }

    private static Class<?> resolve(String name) {
        ClassLoader loader = ScriptClassCatalog.class.getClassLoader();
        if (name.contains(".")) {
            return load(loader, name);
        }
        // a simple name: the allowed packages in order, the host's extras last
        for (String pkg : ScriptSandboxConfiguration.allowedPackages()) {
            Class<?> found = load(loader, pkg + "." + name);
            if (null != found) {
                return found;
            }
        }
        for (String extra : extraClasses()) {
            if (extra.endsWith("." + name)) {
                return load(loader, extra);
            }
        }
        return null;
    }

    private static Class<?> load(ClassLoader loader, String fullName) {
        try {
            return Class.forName(fullName, false, loader);
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static String signature(String name, Class<?>[] parameters, Class<?> returnType) {
        StringBuilder text = new StringBuilder(name).append('(');
        for (int i = 0; i < parameters.length; i++) {
            text.append(i == 0 ? "" : ", ").append(simple(parameters[i]));
        }
        text.append(')');
        if (null != returnType) {
            text.append(" -> ").append(simple(returnType));
        }
        return text.toString();
    }
    /** The type as the editor shows it: simple when it is of an allowed package (the default imports' look), full otherwise. */
    private static String simple(Class<?> type) {
        String name = type.getTypeName();
        if (type.isArray() || type.isPrimitive()) {
            return name;
        }
        String pkg = type.getPackageName();
        return ScriptSandboxConfiguration.allowedPackages().contains(pkg) ? type.getSimpleName() : name;
    }

    /** Where a class came from, for a test that wants the runtime image rather than a jar. */
    static String codeSourceOf(Class<?> clazz) {
        CodeSource source = clazz.getProtectionDomain().getCodeSource();
        return null == source ? null : String.valueOf(source.getLocation());
    }
}
