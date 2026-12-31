// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.testing;

import com.cs.deploy.ConfigFiles;
import org.junit.Test;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.SimpleMetadataReaderFactory;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * The AIR rules as contracts over this module's own test sources, the way
 * ControllerPermissionContractTest is the contract over the manager endpoints: what a reviewer would
 * otherwise have to notice — a test that prints for a human instead of asserting, a pinned method
 * order, an unseeded random, a long fixed sleep, a switched-off test, a class surefire never picks
 * up — fails here, with the rule and the file in the message.
 *
 * <p>Every exception names its reason, and {@link #everyRecordedExceptionStillHasSomethingToExcept()}
 * keeps the exceptions honest: a deviation is a recorded decision, never an accident of the moment.
 * The sources are read with comments and string literals blanked (line numbers kept), so a rule may
 * be quoted in a message or a comment without tripping itself; the nested-class rule reads the
 * compiled classes of this run. Nothing here touches the network, the clock or a file outside the
 * checkout.</p>
 */
public class TestSuiteContractTest {

    private static final Path TEST_SOURCES = ConfigFiles.repoDirectory("datapoly-test/src/test/java");

    /** The file name shapes of surefire's default includes: a class named otherwise never runs. */
    private static final Pattern SUREFIRE_NAME = Pattern.compile("(Test\\w*|\\w*Test|\\w*Tests|\\w*TestCase)\\.java");

    private static final Pattern TEST_ANNOTATION = Pattern.compile("@Test\\b");

    private static final Pattern ASSERTION = Pattern.compile(
            "assert\\w*\\s*\\(|\\bfail\\s*\\(|expected\\s*=\\s*\\w|throw\\s+new\\s+AssertionError\\s*\\(");

    private static final Pattern PINNED_ORDER = Pattern.compile("@FixMethodOrder|@TestMethodOrder");

    /** Thread.sleep(n) or TimeUnit.UNIT.sleep(n) with a literal amount. */
    private static final Pattern SLEEP = Pattern.compile("(?:Thread\\.sleep|TimeUnit\\.([A-Z_]+)\\.sleep)\\(\\s*(\\d+)[Ll]?");

    /** Pinned method orders, each with the reason the JVM leaves no choice. */
    private static final Map<String, String> PINNED_ORDER_ALLOWED = Collections.singletonMap(
            "com/cs/common/util/InetUtilsTest.java",
            "the JDK installs its hosts-file resolver once per JVM, so the probe must run before any other"
                    + " method of the class touches InetAddress (the pom runs the class in a fork of its own)");

    /** Fixed sleeps of a second or more, each with the reason a bounded wait cannot replace it. */
    private static final Map<String, String> LONG_SLEEP_ALLOWED = Collections.singletonMap(
            "com/cs/persistence/MetaStoreContractTest.java",
            "update_time has second precision on both engines: the row must be rewritten in a later second"
                    + " than it was inserted");

    /** A JVM-wide setting and the rule of this package that must wrap every change of it. */
    private static final String[][] JVM_WIDE_SETTINGS = {
            {"System\\.(setProperty|clearProperty|setProperties)\\s*\\(", "RestoreSystemProperties"},
            {"System\\.(setOut|setErr|setIn)\\s*\\(", "RestoreStandardStreams"},
            {"Locale\\.setDefault\\s*\\(", "RestoreLocale"},
            {"TimeZone\\.setDefault\\s*\\(", "RestoreTimeZone"},
    };

    // ------------------------------------------------------------------ A: automatic

    /** Writing to the streams is the violation; swapping them to capture what code under test writes is a JVM-wide change (see below). */
    @Test
    public void nothingIsWrittenToTheConsoleForAHumanToRead() throws IOException {
        assertEquals("a test asserts, it does not print (System.out.print*, System.err.print*, printStackTrace)",
                Collections.emptyList(),
                occurrences(Pattern.compile("System\\.(out|err)\\s*\\.\\s*print|\\.printStackTrace\\s*\\("),
                        Collections.emptyMap()));
    }

    @Test
    public void everyClassWithTestsAsserts() throws IOException {
        List<String> silent = new ArrayList<>();
        for (Map.Entry<String, String> file : sources().entrySet()) {
            if (TEST_ANNOTATION.matcher(file.getValue()).find() && !ASSERTION.matcher(file.getValue()).find()) {
                silent.add(file.getKey());
            }
        }
        assertEquals("a class with @Test and nothing asserted anywhere in it", Collections.emptyList(), silent);
    }

    @Test
    public void noTestIsSwitchedOff() throws IOException {
        assertEquals("a failing test is fixed or deleted, never @Ignore'd: a switched-off test is a failure nobody sees",
                Collections.emptyList(), occurrences(Pattern.compile("@Ignore\\b|@Disabled\\b"), Collections.emptyMap()));
    }

    @Test
    public void jUnit4IsTheOnlyEngine() throws IOException {
        assertEquals("this module runs JUnit 4 without the vintage engine, so a Jupiter or TestNG test is skipped"
                        + " silently (see pom.xml)",
                Collections.emptyList(),
                occurrences(Pattern.compile("org\\.junit\\.jupiter|org\\.testng"), Collections.emptyMap()));
    }

    @Test
    public void everyClassWithTestsCarriesANameSurefireRuns() throws IOException {
        List<String> neverRun = new ArrayList<>();
        for (Map.Entry<String, String> file : sources().entrySet()) {
            String fileName = file.getKey().substring(file.getKey().lastIndexOf('/') + 1);
            if (TEST_ANNOTATION.matcher(file.getValue()).find() && !SUREFIRE_NAME.matcher(fileName).matches()) {
                neverRun.add(file.getKey());
            }
        }
        assertEquals("a class with @Test must be named Test*, *Test, *Tests or *TestCase: surefire runs nothing else",
                Collections.emptyList(), neverRun);
    }

    /** surefire skips every compiled nested class (an Outer$Inner file): a test inside one never runs. */
    @Test
    public void noNestedClassCarriesTests() throws Exception {
        Path classes = Paths.get(TestSuiteContractTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        SimpleMetadataReaderFactory readers = new SimpleMetadataReaderFactory();
        List<String> silent = new ArrayList<>();
        int examined = 0;
        try (Stream<Path> paths = Files.walk(classes)) {
            for (Path path : paths.filter(p -> p.getFileName().toString().contains("$")
                    && p.toString().endsWith(".class")).toList()) {
                examined++;
                String className = classes.relativize(path).toString();
                className = className.substring(0, className.length() - ".class".length()).replace(File.separatorChar, '.');
                MetadataReader reader = readers.getMetadataReader(className);
                boolean hasTests = reader.getAnnotationMetadata().getDeclaredMethods().stream()
                        .anyMatch(method -> method.isAnnotated("org.junit.Test"));
                if (hasTests) {
                    silent.add(className);
                }
            }
        }
        assertTrue("no nested class was examined: " + classes + " is not where this run compiled the tests",
                examined > 0);
        assertEquals("surefire never runs a nested class: move its @Test methods to the top level",
                Collections.emptyList(), silent);
    }

    // ------------------------------------------------------------------ I: independent

    @Test
    public void methodOrderIsPinnedOnlyWhereTheJvmLeavesNoChoice() throws IOException {
        assertEquals("a pinned method order makes one test's outcome depend on another's; the recorded exceptions,"
                + " with their reasons, are " + PINNED_ORDER_ALLOWED,
                Collections.emptyList(), occurrences(PINNED_ORDER, PINNED_ORDER_ALLOWED));
    }

    @Test
    public void jvmWideSettingsAreChangedUnderARestoringRule() throws IOException {
        Map<String, String> sources = sources();
        List<String> leaked = new ArrayList<>();
        for (String[] setting : JVM_WIDE_SETTINGS) {
            for (String hit : occurrences(Pattern.compile(setting[0]), Collections.emptyMap())) {
                String file = hit.substring(0, hit.indexOf(':'));
                if (!sources.get(file).contains(setting[1])) {
                    leaked.add(hit + "  <- changes a JVM-wide setting: it needs the " + setting[1]
                            + " rule of com.cs.testing (there is none yet: write it first)");
                }
            }
        }
        assertEquals("a JVM-wide setting changed without a rule that puts it back leaks into every test that runs later",
                Collections.emptyList(), leaked);
    }

    // ------------------------------------------------------------------ R: repeatable

    @Test
    public void randomnessIsNeverLeftToTheMachine() throws IOException {
        assertEquals("seed it (new Random(seed)) or take the value as a parameter: an unseeded random makes the"
                + " outcome depend on the run",
                Collections.emptyList(),
                occurrences(Pattern.compile("Math\\.random\\s*\\(|new\\s+Random\\s*\\(\\s*\\)|ThreadLocalRandom\\b"
                        + "|\\bRandomUtils\\.|RandomStringUtils\\."), Collections.emptyMap()));
    }

    @Test
    public void aSecondOrMoreOfSleepIsADecision() throws IOException {
        List<String> sleepy = new ArrayList<>();
        for (Map.Entry<String, String> file : sources().entrySet()) {
            if (LONG_SLEEP_ALLOWED.containsKey(file.getKey())) {
                continue;
            }
            Matcher matcher = SLEEP.matcher(file.getValue());
            while (matcher.find()) {
                if (millisOf(matcher) >= 1000L) {
                    sleepy.add(file.getKey() + ":" + lineOf(file.getValue(), matcher.start()) + ": " + matcher.group());
                }
            }
        }
        assertEquals("a fixed sleep of a second or more is a race under load: wait for the condition with a deadline"
                + " (the bounded polls of this suite), or record the file in LONG_SLEEP_ALLOWED with its reason",
                Collections.emptyList(), sleepy);
    }

    // ------------------------------------------------------------------ the exceptions are live

    /** An exception whose reason has gone is a stale entry: with it removed, the rule applies to the file again. */
    @Test
    public void everyRecordedExceptionStillHasSomethingToExcept() throws IOException {
        Map<String, String> sources = sources();
        List<String> stale = new ArrayList<>();
        for (String file : PINNED_ORDER_ALLOWED.keySet()) {
            String code = sources.get(file);
            if (null == code || !PINNED_ORDER.matcher(code).find()) {
                stale.add(file + " no longer pins a method order");
            }
        }
        for (String file : LONG_SLEEP_ALLOWED.keySet()) {
            String code = sources.get(file);
            boolean longSleep = false;
            if (null != code) {
                Matcher matcher = SLEEP.matcher(code);
                while (!longSleep && matcher.find()) {
                    longSleep = millisOf(matcher) >= 1000L;
                }
            }
            if (!longSleep) {
                stale.add(file + " no longer sleeps a second or more");
            }
        }
        assertEquals("remove the stale exception so the rule applies again", Collections.emptyList(), stale);
    }

    // ------------------------------------------------------------------ reading the sources

    /** Every source file under the test tree, by path relative to it, with only its code left. */
    private static Map<String, String> sources() throws IOException {
        Map<String, String> files = new TreeMap<>();
        try (Stream<Path> paths = Files.walk(TEST_SOURCES)) {
            for (Path path : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                String relative = TEST_SOURCES.relativize(path).toString().replace(File.separatorChar, '/');
                files.put(relative, codeOnly(new String(Files.readAllBytes(path), StandardCharsets.UTF_8)));
            }
        }
        return files;
    }

    /** Every match of the pattern outside the excepted files, as file:line: the code. */
    private static List<String> occurrences(Pattern pattern, Map<String, String> excepted) throws IOException {
        List<String> found = new ArrayList<>();
        for (Map.Entry<String, String> file : sources().entrySet()) {
            if (excepted.containsKey(file.getKey())) {
                continue;
            }
            Matcher matcher = pattern.matcher(file.getValue());
            while (matcher.find()) {
                found.add(file.getKey() + ":" + lineOf(file.getValue(), matcher.start()) + ": "
                        + lineAt(file.getValue(), matcher.start()));
            }
        }
        return found;
    }

    private static long millisOf(Matcher sleep) {
        long amount = Long.parseLong(sleep.group(2));
        return null == sleep.group(1) ? amount : TimeUnit.valueOf(sleep.group(1)).toMillis(amount);
    }

    private static int lineOf(String text, int offset) {
        int line = 1;
        for (int i = 0; i < offset; i++) {
            if ('\n' == text.charAt(i)) {
                line++;
            }
        }
        return line;
    }

    private static String lineAt(String text, int offset) {
        int start = text.lastIndexOf('\n', offset - 1) + 1;
        int end = text.indexOf('\n', offset);
        return text.substring(start, end < 0 ? text.length() : end).trim();
    }

    /**
     * The source with every comment and the inside of every string or character literal blanked out;
     * the length and the line numbers stay, so a hit is still reported at its line.
     */
    static String codeOnly(String source) {
        char[] out = source.toCharArray();
        int length = out.length;
        int index = 0;
        while (index < length) {
            char current = out[index];
            if ('/' == current && index + 1 < length && '/' == out[index + 1]) {
                int end = lineEnd(out, index);
                blank(out, index, end);
                index = end;
            } else if ('/' == current && index + 1 < length && '*' == out[index + 1]) {
                int end = source.indexOf("*/", index + 2);
                end = end < 0 ? length : end + 2;
                blank(out, index, end);
                index = end;
            } else if ('"' == current && source.startsWith("\"\"\"", index)) {
                int end = source.indexOf("\"\"\"", index + 3);
                end = end < 0 ? length : end;
                blank(out, index + 3, end); // the quotes stay: the literal is still a literal
                index = Math.min(end + 3, length);
            } else if ('"' == current || '\'' == current) {
                int end = index + 1;
                while (end < length && current != out[end]) {
                    end += ('\\' == out[end] && end + 1 < length) ? 2 : 1;
                }
                blank(out, index + 1, Math.min(end, length));
                index = Math.min(end + 1, length);
            } else {
                index++;
            }
        }
        return new String(out);
    }

    private static int lineEnd(char[] text, int from) {
        int end = from;
        while (end < text.length && '\n' != text[end]) {
            end++;
        }
        return end;
    }

    private static void blank(char[] text, int from, int to) {
        for (int i = from; i < to; i++) {
            if ('\n' != text[i] && '\r' != text[i]) {
                text[i] = ' ';
            }
        }
    }
}
