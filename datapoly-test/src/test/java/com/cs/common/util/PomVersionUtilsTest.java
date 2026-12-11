// Use of this source code is governed by a BSD-style license
package com.cs.common.util;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import static org.junit.Assert.*;

/**
 * Covers the version probing paths with reflection into the private static helpers plus a
 * synthetic jar loaded through an isolated URLClassLoader (parent-less so the probe class
 * really comes from that jar). Only what does not depend on the classpath layout is asserted
 * here: which branch the live probe takes under surefire is not the test's to decide.
 */
public class PomVersionUtilsTest {

    /** Every synthetic jar and classes root lives under the rule's folder and is deleted with it. */
    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    /** A uniquely named directory under the rule's root. */
    private Path tempDirectory(String prefix) throws IOException {
        return Files.createTempDirectory(temporaryFolder.getRoot().toPath(), prefix);
    }

    /** Dummy class whose bytecode is copied into the synthetic jars as the probed class. */
    static class PomVersionProbe {
    }

    private static Object invokePrivate(String name, Class<?>[] types, Object... args) throws Exception {
        Method method = PomVersionUtils.class.getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(null, args);
    }

    private static byte[] ownClassBytes(String resource) throws IOException {
        try (InputStream in = PomVersionUtilsTest.class.getResourceAsStream(resource)) {
            assertNotNull("probe class resource missing: " + resource, in);
            return in.readAllBytes();
        }
    }

    private static Path writeJar(Path file, Manifest manifest, boolean withPomProperties,
                                 String versionLine) throws IOException {
        try (JarOutputStream jar = null == manifest
                ? new JarOutputStream(Files.newOutputStream(file))
                : new JarOutputStream(Files.newOutputStream(file), manifest)) {
            if (withPomProperties) {
                jar.putNextEntry(new JarEntry("META-INF/maven/com.cs/datapoly-common/pom.properties"));
                jar.write(versionLine.getBytes(StandardCharsets.UTF_8));
                jar.closeEntry();
            }
            jar.putNextEntry(new JarEntry("com/cs/common/util/PomVersionUtilsTest$PomVersionProbe.class"));
            jar.write(ownClassBytes("PomVersionUtilsTest$PomVersionProbe.class"));
            jar.closeEntry();
        }
        return file;
    }

    private static Class<?> classFromJar(Path jar) throws Exception {
        try (URLClassLoader loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, null)) {
            return loader.loadClass("com.cs.common.util.PomVersionUtilsTest$PomVersionProbe");
        }
    }

    /**
     * The probing path is environment dependent (under surefire the test-classes directory
     * shadows the jar package lookup and the file branch answers null), so the caching
     * contract is verified against a seeded cache entry instead of a live probe.
     */
    @Test
    @SuppressWarnings("unchecked")
    public void cachedProjectVersionServesTheSeededEntryWithoutRecomputing() throws Exception {
        java.lang.reflect.Field cacheField = PomVersionUtils.class.getDeclaredField("persistCache");
        cacheField.setAccessible(true);
        Map<String, String> cache = (Map<String, String>) cacheField.get(null);
        String original = cache.put("version=", "9.9.9-test");
        try {
            assertEquals("9.9.9-test", PomVersionUtils.getCachedProjectVersion());
            assertEquals("9.9.9-test", PomVersionUtils.getCachedProjectVersion());
        } finally {
            if (null == original) {
                cache.remove("version=");
            } else {
                cache.put("version=", original);
            }
        }
    }

    /**
     * The documented "1.0.0" fallback (probe yields null) cannot be driven deterministically:
     * which branch the live probe takes depends on the classpath layout, and a null probe
     * result never lands in the ConcurrentHashMap-backed cache. It stays untested here.
     */

    @Test
    public void mainPrintsProjectVersionWithoutBreaking() {
        PomVersionUtils.main(new String[0]);
    }

    @Test
    public void fileClassPathWithoutClassesMarkerReturnsNull() throws Exception {
        // A resource URL without "/classes/" (a test-classes directory shadowing the jar package lookup
        // under surefire) names no project root: nothing is looked up, where the substring call used to
        // throw a StringIndexOutOfBoundsException
        Object version = invokePrivate("getProjectVersionFromFile", new Class<?>[]{String.class},
                "file:/somewhere/else/com/cs/common/util/");
        assertNull(version);
    }

    @Test
    public void extractPomVersionReadsOnlyVersionPrefixedLines() throws Exception {
        assertEquals("2.3.4", invokePrivate("extractPomVersion", new Class<?>[]{InputStream.class},
                new ByteArrayInputStream("#generated\nversion=2.3.4\nother=x\n".getBytes(StandardCharsets.UTF_8))));
        assertNull(invokePrivate("extractPomVersion", new Class<?>[]{InputStream.class},
                new ByteArrayInputStream("no version line here".getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    public void extractPomVersionSwallowsReadFailure() throws Exception {
        InputStream broken = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("stream gone");
            }
        };
        assertNull(invokePrivate("extractPomVersion", new Class<?>[]{InputStream.class}, broken));
    }

    @Test
    public void fileClassPathReadsMavenArchiverProperties() throws Exception {
        Path classesRoot = tempDirectory("pomver-classes");
        Path archiver = classesRoot.resolve("maven-archiver");
        Files.createDirectories(archiver);
        Files.write(archiver.resolve("pom.properties"),
                "version=9.8.7\n".getBytes(StandardCharsets.UTF_8));

        String classPath = classesRoot + "/classes/com/cs/common/util/";
        Object version = invokePrivate("getProjectVersionFromFile", new Class<?>[]{String.class}, classPath);
        assertEquals("9.8.7", version);
    }

    @Test
    public void fileClassPathWithoutArchiverPropertiesReturnsNull() throws Exception {
        Path classesRoot = tempDirectory("pomver-empty");

        Object version = invokePrivate("getProjectVersionFromFile", new Class<?>[]{String.class},
                classesRoot + "/classes/com/cs/common/util/");
        assertNull(version);
    }

    @Test
    public void fileClassPathWithFileSchemePrefixStillResolvesProperties() throws Exception {
        // IDE-style resource URLs carry a "file:" prefix; normalization strips it, so the
        // maven-archiver properties are found even for that notation.
        Path classesRoot = tempDirectory("pomver-scheme");
        Files.createDirectories(classesRoot.resolve("maven-archiver"));
        Files.write(classesRoot.resolve("maven-archiver/pom.properties"),
                "version=6.6.6\n".getBytes(StandardCharsets.UTF_8));

        Object version = invokePrivate("getProjectVersionFromFile", new Class<?>[]{String.class},
                "file:" + classesRoot + "/classes/com/cs/common/util/");
        assertEquals("6.6.6", version);
    }

    @Test
    public void jarCodeSourcePrefersMavenPomProperties() throws Exception {
        Path jar = writeJar(temporaryFolder.newFile("probe-pom.jar").toPath(), null, true, "version=7.7.7\n");

        Object version = invokePrivate("getProjectVersionFromJar", new Class<?>[]{Class.class},
                classFromJar(jar));
        assertEquals("7.7.7", version);
    }

    @Test
    public void jarCodeSourceFallsBackToManifestImplementationVersion() throws Exception {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.IMPLEMENTATION_VERSION, "4.4.4");
        Path jar = writeJar(temporaryFolder.newFile("probe-manifest.jar").toPath(), manifest, false, null);

        Object version = invokePrivate("getProjectVersionFromJar", new Class<?>[]{Class.class},
                classFromJar(jar));
        assertEquals("4.4.4", version);
    }

    @Test
    public void jarUnderADirectoryWithSpacesAndNonAsciiCharactersIsStillRead() throws Exception {
        // The code source URL is percent-encoded; opening it by its raw path looked for "%20" on disk and
        // answered null, which is the "1.0.0" fallback in the application
        Path directory = tempDirectory("pom ver \u7248\u672c-");
        Path jar = writeJar(directory.resolve("probe space.jar"), null, true, "version=5.5.5\n");

        Class<?> probe = classFromJar(jar);
        URL location = probe.getProtectionDomain().getCodeSource().getLocation();
        assertTrue("this test only means something for an encoded URL: " + location,
                location.toString().contains("%20"));

        Object version = invokePrivate("getProjectVersionFromJar", new Class<?>[]{Class.class}, probe);
        assertEquals("5.5.5", version);
    }

    @Test
    public void jarCodeSourceOnDirectoryClassPathReturnsNull() throws Exception {
        // The test class itself is loaded from target/test-classes (a directory, not a jar):
        // opening it as a JarFile fails and the helper degrades to null.
        Object version = invokePrivate("getProjectVersionFromJar", new Class<?>[]{Class.class},
                PomVersionUtilsTest.class);
        assertNull(version);
    }
}
