// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.util;

import java.io.IOException;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Cleanup for tests that pack a JDBC driver into a temp directory for {@link DataSourceUtils}: the
 * utility keeps one jar class loader per driver path for the life of the JVM, so a test that packs a
 * jar has to forget that loader again — and only once it is closed can the directory really go.
 */
public final class DriverJarTestSupport {

    private DriverJarTestSupport() {
    }

    /** Driver paths whose class loaders are registered in the JVM-wide map right now. */
    public static Set<String> registeredDriverPaths() throws Exception {
        return new HashSet<>(classLoaderMap().keySet());
    }

    /**
     * Closes and forgets every driver class loader registered since {@code before} was taken. Whether
     * that really restored the registry is for the caller to assert (see
     * {@link #registeredDriverPaths()}).
     */
    public static void forgetDriverLoadersRegisteredSince(Set<String> before) throws Exception {
        Map<String, ?> loaders = classLoaderMap();
        for (String path : new HashSet<>(loaders.keySet())) {
            if (!before.contains(path)) {
                Object loader = loaders.remove(path);
                if (loader instanceof URLClassLoader) {
                    ((URLClassLoader) loader).close();
                }
            }
        }
    }

    /** Deletes a directory tree, deepest entries first. */
    public static void deleteRecursively(Path root) throws IOException {
        try (Stream<Path> walk = Files.walk(root)) {
            Path[] paths = walk.sorted(Comparator.reverseOrder()).toArray(Path[]::new);
            for (Path path : paths) {
                Files.delete(path);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, ?> classLoaderMap() throws Exception {
        java.lang.reflect.Field field = DataSourceUtils.class.getDeclaredField("classLoaderMap");
        field.setAccessible(true);
        return (Map<String, ?>) field.get(null);
    }
}
