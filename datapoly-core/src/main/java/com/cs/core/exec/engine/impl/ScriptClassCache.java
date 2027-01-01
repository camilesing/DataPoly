// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine.impl;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.util.concurrent.UncheckedExecutionException;
import org.codehaus.groovy.control.CompilationFailedException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.ExecutionException;

/**
 * Compiled script classes by text, so that a script is compiled once and served from here afterwards: until now
 * every execution compiled (GroovyShell.evaluate never fills Groovy's own source cache). Bounded LRU with one
 * class loader per entry — the entry is the class, the class keeps its loader reachable, and an evicted entry's
 * loader and class are collected together. A single long-lived loader would keep every version of every script
 * in metaspace for good. The key is the SHA-256 of the text with the sandbox flag, the sandbox being a compile-time
 * check: only a script that passed it gets an entry, a refused text never does, and the same text is another class
 * with the sandbox off. Rolling back to an older text is just another key, nothing to invalidate.
 *
 * <p>{@code datapoly.executor.script.cache-size} bounds the cache (256); 0 disables it, which is the way back to
 * compiling on every execution.
 */
final class ScriptClassCache {

    private static final String KEY_CACHE_SIZE = "datapoly.executor.script.cache-size";
    private static final long DEFAULT_CACHE_SIZE = 256L;

    private static volatile ScriptClassCache shared;

    private final long maximumSize;
    /** Null when disabled. */
    private final Cache<String, Class<?>> classes;

    ScriptClassCache(long maximumSize) {
        this.maximumSize = Math.max(0L, maximumSize);
        this.classes = maximumSize > 0 ? CacheBuilder.newBuilder().maximumSize(maximumSize).build() : null;
    }

    /** The cache the executing service uses, sized from the configuration on first use. */
    static ScriptClassCache shared() {
        if (null == shared) {
            synchronized (ScriptClassCache.class) {
                if (null == shared) {
                    shared = new ScriptClassCache(configuredSize());
                }
            }
        }
        return shared;
    }

    /** {@code datapoly.executor.script.cache-size}: the default when blank or not a number. */
    static long configuredSize() {
        String value = ScriptSandboxConfiguration.getProperty(KEY_CACHE_SIZE, String.valueOf(DEFAULT_CACHE_SIZE));
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return DEFAULT_CACHE_SIZE;
        }
    }

    long maximumSize() {
        return maximumSize;
    }

    /** The compiled class of the script: from the cache, or compiled now under the sandbox and kept. */
    Class<?> compile(String script) throws CompilationFailedException {
        if (null == classes) {
            return compileCounted(script);
        }
        try {
            // the loader runs on a miss only; a caller that waited for another's load is served, so counts as a hit
            boolean[] loaded = new boolean[1];
            Class<?> clazz = classes.get(key(script), () -> {
                loaded[0] = true;
                return compileCounted(script);
            });
            if (!loaded[0]) {
                ScriptMetrics.cacheHit();
            }
            return clazz;
        } catch (ExecutionException | UncheckedExecutionException e) {
            // Guava wraps a checked failure of the loader in the first and an unchecked one (every Groovy compile
            // failure is a RuntimeException) in the second: the failure is unwrapped either way
            Throwable cause = null == e.getCause() ? e : e.getCause();
            if (cause instanceof CompilationFailedException) {
                throw (CompilationFailedException) cause;
            }
            if (cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            }
            if (cause instanceof Error) {
                throw (Error) cause;
            }
            throw new IllegalStateException("script compilation failed", cause);
        }
    }

    /** Entries held right now; 0 while disabled. */
    long size() {
        return null == classes ? 0L : classes.size();
    }

    private static Class<?> compileCounted(String script) throws CompilationFailedException {
        try {
            Class<?> clazz = ScriptCompiler.compile(script);
            ScriptMetrics.compiled();
            return clazz;
        } catch (CompilationFailedException failure) {
            ScriptMetrics.compileRefused();
            throw failure;
        }
    }

    private static String key(String script) {
        return (ScriptSandboxConfiguration.isSandboxEnabled() ? "1:" : "0:") + sha256(script);
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 ships with every JDK", e);
        }
    }
}
